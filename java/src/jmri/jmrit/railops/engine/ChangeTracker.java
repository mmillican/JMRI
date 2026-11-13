package jmri.jmrit.railops.engine;

import java.beans.PropertyChangeEvent;
import java.beans.PropertyChangeListener;
import java.beans.PropertyChangeSupport;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.locks.ReentrantLock;

import javax.swing.Timer;

import jmri.InstanceManager;
import jmri.jmrit.operations.rollingstock.RollingStock;
import jmri.jmrit.operations.rollingstock.RollingStockManager;
import jmri.jmrit.operations.rollingstock.cars.CarManager;
import jmri.jmrit.operations.rollingstock.engines.Engine;
import jmri.jmrit.operations.rollingstock.engines.EngineManager;
import jmri.jmrit.railops.api.model.EntityType;
import jmri.jmrit.railops.state.SyncState;
import jmri.jmrit.railops.state.SyncStateStore;
import jmri.jmrit.railops.state.TrackedItem;
import jmri.util.ThreadingUtil;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Watches JMRI's cars and engines while JMRI runs, so renumbers and deletes reach the sync
 * state as they happen.
 * <p>
 * A renumber keeps the same JMRI object, which fires {@code id} with the old and new IDs; the
 * tracked item follows it and RailOps' link is repointed by the next sync. A delete fires only
 * the manager's list length, so the tracker compares the objects it watches with the manager's
 * list; a linked item that is gone is marked for the next sync to unlink. Adds are watched but
 * otherwise left to the reconcile window.
 * <p>
 * Events are queued in order and applied under the store's run lock: straight away when no sync
 * is running, otherwise as soon as it finishes (a run also applies them itself). Renumbers that
 * the sync engine makes are not queued, because the engine records those itself.
 * <p>
 * After a change to a synced field, the tracker fires {@link #SETTLED} once JMRI has been quiet
 * for {@link #DEBOUNCE_MS}, so a scheduler can start a run.
 * <p>
 * Listeners and the watched set are used on the GUI thread only.
 */
public final class ChangeTracker {

    /** Fired on the GUI thread when synced fields changed and JMRI has since been quiet. */
    public static final String SETTLED = "settled"; // NOI18N

    static final int DEBOUNCE_MS = 30_000;
    static final int RETRY_MS = 1_000;

    /** JMRI property names that change a synced field. */
    static final Set<String> SYNCED_PROPERTIES = Set.of(
            "id", // NOI18N
            "rolling stock road", // NOI18N
            "rolling stock number", // NOI18N
            RollingStock.TYPE_CHANGED_PROPERTY,
            RollingStock.LENGTH_CHANGED_PROPERTY,
            "rolling stock color", // NOI18N
            "rolling stock built", // NOI18N
            RollingStock.COMMENT_CHANGED_PROPERTY,
            "engine model", // NOI18N
            Engine.HP_CHANGED_PROPERTY);

    private enum Kind {
        RENUMBERED,
        REMOVED
    }

    private static final class Event {
        final EntityType type;
        final Kind kind;
        final String oldId;
        final String newId;

        Event(EntityType type, Kind kind, String oldId, String newId) {
            this.type = type;
            this.kind = kind;
            this.oldId = oldId;
            this.newId = newId;
        }
    }

    private final CarManager _cars;
    private final EngineManager _engines;
    private final SyncStateStore _store;
    private final List<Event> _pending = new ArrayList<>(); // guarded by itself
    private final Map<RollingStock, EntityType> _watched = new IdentityHashMap<>();
    private final Set<RollingStock> _engineWrites = Collections.newSetFromMap(new IdentityHashMap<>());
    private final PropertyChangeSupport _pcs = new PropertyChangeSupport(this);
    private final PropertyChangeListener _managerListener = this::managerChanged;
    private final PropertyChangeListener _itemListener = this::itemChanged;
    private final Timer _debounce;
    private final Timer _retry;
    private boolean _rescanQueued;
    private boolean _started;

    /**
     * @param cars    JMRI's car manager
     * @param engines JMRI's engine manager
     * @param store   this profile's sync state
     */
    public ChangeTracker(CarManager cars, EngineManager engines, SyncStateStore store) {
        this(cars, engines, store, DEBOUNCE_MS);
    }

    ChangeTracker(CarManager cars, EngineManager engines, SyncStateStore store, int debounceMs) {
        _cars = cars;
        _engines = engines;
        _store = store;
        _debounce = new Timer(debounceMs, e -> _pcs.firePropertyChange(SETTLED, false, true));
        _debounce.setRepeats(false);
        _retry = new Timer(RETRY_MS, e -> tryApply());
        _retry.setRepeats(false);
    }

    /**
     * @return the profile's tracker, started on first use
     */
    public static ChangeTracker getDefault() {
        return InstanceManager.getOptionalDefault(ChangeTracker.class).orElseGet(() -> {
            ChangeTracker t = new ChangeTracker(InstanceManager.getDefault(CarManager.class),
                    InstanceManager.getDefault(EngineManager.class), SyncStateStore.getDefault());
            InstanceManager.store(t, ChangeTracker.class);
            t.start();
            return t;
        });
    }

    /** Start watching. Safe to call from any thread, and more than once. */
    public void start() {
        ThreadingUtil.runOnGUI(() -> {
            if (_started) {
                return;
            }
            _started = true;
            _cars.addPropertyChangeListener(_managerListener);
            _engines.addPropertyChangeListener(_managerListener);
            rescan();
        });
    }

    /** Stop watching. Queued events stay queued. */
    public void dispose() {
        ThreadingUtil.runOnGUI(() -> {
            _started = false;
            _cars.removePropertyChangeListener(_managerListener);
            _engines.removePropertyChangeListener(_managerListener);
            _watched.keySet().forEach(rs -> rs.removePropertyChangeListener(_itemListener));
            _watched.clear();
            _debounce.stop();
            _retry.stop();
        });
    }

    public void addPropertyChangeListener(PropertyChangeListener l) {
        _pcs.addPropertyChangeListener(l);
    }

    public void removePropertyChangeListener(PropertyChangeListener l) {
        _pcs.removePropertyChangeListener(l);
    }

    /**
     * Run a write the sync engine makes to a JMRI item, without queueing the renumber it may
     * cause; the engine records that one itself.
     *
     * @param <X>   the write's exception
     * @param item  the item written
     * @param write the write
     * @throws X if the write fails
     */
    public <X extends Exception> void engineWrite(RollingStock item, Write<X> write) throws X {
        synchronized (_engineWrites) {
            _engineWrites.add(item);
        }
        try {
            write.run();
        } finally {
            synchronized (_engineWrites) {
                _engineWrites.remove(item);
            }
        }
    }

    /**
     * A write to JMRI.
     *
     * @param <X> what it throws
     */
    public interface Write<X extends Exception> {
        void run() throws X;
    }

    /**
     * Apply queued renumbers and deletes to the state. The caller holds the run lock and saves.
     *
     * @param state the sync state
     * @return true when the state changed
     */
    public boolean applyPending(SyncState state) {
        List<Event> events;
        synchronized (_pending) {
            events = new ArrayList<>(_pending);
            _pending.clear();
        }
        boolean changed = false;
        for (Event e : events) {
            TrackedItem t = find(state.getTracked(e.type), e.oldId);
            if (t == null) {
                continue; // not linked
            }
            if (e.kind == Kind.RENUMBERED) {
                t.renumbered(e.newId);
                t.setMissingInJmri(false);
            } else {
                t.setRemovedInJmri(true);
            }
            changed = true;
        }
        return changed;
    }

    /** @return true when the tracker listens to the item */
    boolean isWatching(RollingStock item) {
        return ThreadingUtil.runOnGUIwithReturn(() -> _watched.containsKey(item));
    }

    /** @return true when events are waiting for the run lock */
    boolean hasPending() {
        synchronized (_pending) {
            return !_pending.isEmpty();
        }
    }

    private static TrackedItem find(Map<String, TrackedItem> tracked, String externalId) {
        for (TrackedItem t : tracked.values()) {
            if (externalId.equals(t.getExternalId()) && !t.isRemovedInJmri()) {
                return t;
            }
        }
        return null;
    }

    private void managerChanged(PropertyChangeEvent e) {
        if (RollingStockManager.LISTLENGTH_CHANGED_PROPERTY.equals(e.getPropertyName()) && !_rescanQueued) {
            // a load or a bulk delete fires once per item; look once they are done
            _rescanQueued = true;
            ThreadingUtil.runOnGUIEventually(() -> {
                _rescanQueued = false;
                if (_started) {
                    rescan();
                }
            });
        }
    }

    /** Watch new items and queue the linked ones that are gone. */
    void rescan() {
        boolean removed = rescan(_cars, EntityType.CAR) | rescan(_engines, EntityType.LOCOMOTIVE);
        if (removed) {
            tryApply();
            _debounce.restart();
        }
    }

    private <T extends RollingStock> boolean rescan(RollingStockManager<T> manager, EntityType type) {
        Set<RollingStock> current = Collections.newSetFromMap(new IdentityHashMap<>());
        current.addAll(manager.getList());
        boolean removed = false;
        for (RollingStock rs : new ArrayList<>(_watched.keySet())) {
            if (_watched.get(rs) == type && !current.contains(rs)) {
                rs.removePropertyChangeListener(_itemListener);
                _watched.remove(rs);
                queue(new Event(type, Kind.REMOVED, rs.getId(), null));
                removed = true;
            }
        }
        for (RollingStock rs : current) {
            if (!_watched.containsKey(rs)) {
                rs.addPropertyChangeListener(_itemListener);
                _watched.put(rs, type);
            }
        }
        return removed;
    }

    private void itemChanged(PropertyChangeEvent e) {
        if (!SYNCED_PROPERTIES.contains(e.getPropertyName())) {
            return;
        }
        boolean byEngine;
        synchronized (_engineWrites) {
            byEngine = _engineWrites.contains(e.getSource());
        }
        if (byEngine) {
            return;
        }
        if ("id".equals(e.getPropertyName())) { // NOI18N
            EntityType type = _watched.get((RollingStock) e.getSource());
            if (type != null && e.getOldValue() != null && e.getNewValue() != null) {
                queue(new Event(type, Kind.RENUMBERED, e.getOldValue().toString(), e.getNewValue().toString()));
                tryApply();
            }
        }
        _debounce.restart();
    }

    private void queue(Event e) {
        synchronized (_pending) {
            _pending.add(e);
        }
    }

    /** Apply now if no run holds the lock, otherwise try again shortly. */
    private void tryApply() {
        if (!hasPending()) {
            return;
        }
        ReentrantLock lock = _store.getRunLock();
        if (!lock.tryLock()) {
            _retry.restart();
            return;
        }
        try {
            SyncState state = _store.getState();
            if (applyPending(state)) {
                _store.save();
            }
        } catch (IOException ex) {
            log.warn("Could not record a JMRI renumber or delete in the RailOps sync state", ex);
        } finally {
            lock.unlock();
        }
    }

    private static final Logger log = LoggerFactory.getLogger(ChangeTracker.class);
}
