package jmri.jmrit.railops.engine;

import java.beans.PropertyChangeListener;
import java.beans.PropertyChangeSupport;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

import jmri.InstanceManager;
import jmri.ShutDownManager;
import jmri.jmrit.operations.rollingstock.RollingStock;
import jmri.jmrit.railops.api.RailOpsClient;
import jmri.jmrit.railops.api.model.EntityType;
import jmri.jmrit.railops.api.model.WinningSide;
import jmri.jmrit.railops.config.SyncSettings;
import jmri.jmrit.railops.jmri.OperationsRoster;
import jmri.jmrit.railops.state.SyncStateStore;
import jmri.util.ThreadingUtil;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Runs Sync Now, conflict choices and delete choices one at a time on one background thread,
 * so they never overlap and none of them blocks the EDT.
 * <p>
 * Syncs run only when asked; nothing here runs on a timer (automatic syncs are deferred, see
 * {@code docs/plans/2026-11-12-railops-sync-addon-rewrite.md}). On JMRI shutdown a running
 * sync gets {@link #SHUTDOWN_WAIT_SECONDS} to finish before it is interrupted; state is saved
 * after every batch and the cursor only moves at the end, so an interrupted run is redone next
 * time.
 */
public final class SyncService {

    /** Fired on the GUI thread when a sync starts ({@code true}) and ends ({@code false}). */
    public static final String RUNNING = "running"; // NOI18N

    static final int SHUTDOWN_WAIT_SECONDS = 30;

    /** Work that may throw. */
    @FunctionalInterface
    interface Task<T> {
        T call() throws Exception;
    }

    private final ExecutorService _executor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "RailOps Sync"); // NOI18N
        t.setDaemon(true);
        return t;
    });
    private final SyncStateStore _store;
    private final OperationsRoster _roster;
    private final Supplier<SyncEngine> _engine;
    private final PropertyChangeSupport _pcs = new PropertyChangeSupport(this);
    private volatile boolean _running;

    /**
     * @param store  this profile's sync state
     * @param roster the JMRI roster, for item names
     * @param engine makes an engine with the current settings for each call
     */
    public SyncService(SyncStateStore store, OperationsRoster roster, Supplier<SyncEngine> engine) {
        _store = store;
        _roster = roster;
        _engine = engine;
    }

    /**
     * @return the profile's service, created on first use with a shutdown task
     */
    public static synchronized SyncService getDefault() {
        return InstanceManager.getOptionalDefault(SyncService.class).orElseGet(() -> {
            SyncStateStore store = SyncStateStore.getDefault();
            OperationsRoster roster = new OperationsRoster();
            SyncService s = new SyncService(store, roster, () -> new SyncEngine(RailOpsClient.fromSettings(), roster,
                    store, SyncSettings.getDefault().isCommentSync(), ChangeTracker.getDefault()));
            InstanceManager.store(s, SyncService.class);
            InstanceManager.getDefault(ShutDownManager.class).register((Runnable) s::shutdown);
            return s;
        });
    }

    public void addPropertyChangeListener(PropertyChangeListener l) {
        _pcs.addPropertyChangeListener(l);
    }

    public void removePropertyChangeListener(PropertyChangeListener l) {
        _pcs.removePropertyChangeListener(l);
    }

    /** @return true while a sync is running */
    public boolean isRunning() {
        return _running;
    }

    /**
     * @return the run's result, completed off the EDT
     */
    public CompletableFuture<SyncEngine.Result> syncNow() {
        return submit(() -> {
            setRunning(true);
            try {
                return _engine.get().run();
            } finally {
                setRunning(false);
            }
        });
    }

    /**
     * Keep one side of an open conflict. The next sync copies it across.
     *
     * @param conflictId the conflict
     * @param side       the side to keep
     * @return done when recorded
     */
    public CompletableFuture<Void> resolveConflict(String conflictId, WinningSide side) {
        return submit(() -> {
            _engine.get().resolveConflict(conflictId, side);
            return null;
        });
    }

    /**
     * Settle an item RailOps deleted.
     *
     * @param type         car or locomotive
     * @param railOpsId    the item
     * @param deleteInJmri true to delete the JMRI item too, false to keep it unlinked
     * @return done when settled
     */
    public CompletableFuture<Void> settleDeleted(EntityType type, String railOpsId, boolean deleteInJmri) {
        return submit(() -> {
            _engine.get().settleDeleted(type, railOpsId, deleteInJmri);
            return null;
        });
    }

    /**
     * @return what the Sync window shows, read after any queued work
     */
    public CompletableFuture<SyncStatus> status() {
        return submit(() -> {
            ReentrantLock lock = _store.getRunLock();
            lock.lockInterruptibly();
            try {
                return SyncStatus.of(_store.getState(), this::label);
            } finally {
                lock.unlock();
            }
        });
    }

    private String label(EntityType type, String externalId) {
        RollingStock rs = type == EntityType.CAR ? _roster.findCarById(externalId) : _roster.findEngineById(externalId);
        return rs == null ? externalId : rs.getRoadName() + " " + rs.getNumber();
    }

    <T> CompletableFuture<T> submit(Task<T> task) {
        CompletableFuture<T> f = new CompletableFuture<>();
        _executor.execute(() -> {
            try {
                f.complete(task.call());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                f.completeExceptionally(e);
            } catch (Exception e) {
                f.completeExceptionally(e);
            }
        });
        return f;
    }

    private void setRunning(boolean running) {
        _running = running;
        ThreadingUtil.runOnGUIEventually(() -> _pcs.firePropertyChange(RUNNING, !running, running));
    }

    /** Let queued work finish, then stop; interrupt it if it takes too long. */
    public void shutdown() {
        _executor.shutdown();
        try {
            if (!_executor.awaitTermination(SHUTDOWN_WAIT_SECONDS, TimeUnit.SECONDS)) {
                log.warn("RailOps sync did not finish within {} seconds of shutdown; stopping it", SHUTDOWN_WAIT_SECONDS);
                _executor.shutdownNow();
            }
        } catch (InterruptedException e) {
            _executor.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }

    private static final Logger log = LoggerFactory.getLogger(SyncService.class);
}
