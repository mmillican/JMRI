package jmri.jmrit.railops.state;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import jmri.InstanceManager;
import jmri.InstanceManagerAutoDefault;
import jmri.jmrit.railops.config.RailOpsXml;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.UUID;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Loads and saves {@link SyncState} at {@code <profile>/railops/sync-state.json}.
 * <p>
 * Saves are atomic (write a temp file, then rename), so a crash never leaves a
 * half-written file. The installation ID is generated the first time a profile
 * has no state file, and never again: links and cursors on the server are keyed
 * by it. An unreadable file is reported, not replaced, for the same reason.
 */
public class SyncStateStore implements InstanceManagerAutoDefault {
    static final String FILE_NAME = "sync-state.json"; // NOI18N

    private final ObjectMapper _mapper = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);
    private SyncState _state;
    private final ReentrantLock _runLock = new ReentrantLock();

    public static SyncStateStore getDefault() {
        return InstanceManager.getDefault(SyncStateStore.class);
    }

    /**
     * Get the state for the active profile, loading or creating it on first use.
     *
     * @return the current state
     * @throws IOException if the file exists but cannot be read or is from a newer add-on
     */
    public synchronized SyncState getState() throws IOException {
        if (_state == null) {
            _state = load();
        }
        return _state;
    }

    /**
     * Write the current state to disk.
     *
     * @throws IOException if the file cannot be written
     */
    public synchronized void save() throws IOException {
        write(getState());
    }

    /**
     * Held by whatever changes linked items: a sync run, the reconcile window's apply, and the
     * change tracker. Anything that reads or writes tracked items from more than one step takes
     * it, so they never interleave.
     *
     * @return this profile's lock
     */
    public ReentrantLock getRunLock() {
        return _runLock;
    }

    public Path getFilePath() {
        return new File(RailOpsXml.getProfileDirectory(), FILE_NAME).toPath();
    }

    private SyncState load() throws IOException {
        Path path = getFilePath();
        if (!Files.exists(path)) {
            SyncState state = new SyncState();
            state.setInstallationId(UUID.randomUUID().toString());
            write(state);
            log.info("Created RailOps sync state with installation ID {}", state.getInstallationId());
            return state;
        }

        SyncState state = _mapper.readValue(path.toFile(), SyncState.class);
        if (state.getSchemaVersion() > SyncState.CURRENT_SCHEMA_VERSION) {
            throw new IOException(String.format(
                    "%s was written by a newer RailOps Sync (schema %d, this version reads %d)",
                    path, state.getSchemaVersion(), SyncState.CURRENT_SCHEMA_VERSION));
        }
        if (state.getInstallationId() == null || state.getInstallationId().isEmpty()) {
            throw new IOException(path + " has no installation ID");
        }
        return state;
    }

    private void write(SyncState state) throws IOException {
        Path path = getFilePath();
        Files.createDirectories(path.getParent());
        Path temp = path.resolveSibling(FILE_NAME + ".tmp");
        _mapper.writeValue(temp.toFile(), state);
        try {
            Files.move(temp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(temp, path, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static final Logger log = LoggerFactory.getLogger(SyncStateStore.class);
}
