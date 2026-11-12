package jmri.jmrit.railops.state;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

import jmri.profile.NullProfile;
import jmri.util.JUnitUtil;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

public class SyncStateStoreTest {

    private File profileDir;

    @Test
    public void firstLoadCreatesFileWithInstallationId() throws IOException {
        SyncStateStore store = new SyncStateStore();

        SyncState state = store.getState();

        assertNotNull(UUID.fromString(state.getInstallationId()));
        assertNull(state.getCursor());
        assertEquals(SyncState.CURRENT_SCHEMA_VERSION, state.getSchemaVersion());
        assertTrue(Files.exists(store.getFilePath()));
        assertEquals(new File(profileDir, "railops" + File.separator + "sync-state.json").toPath(),
                store.getFilePath());
    }

    @Test
    public void installationIdSurvivesReload() throws IOException {
        String id = new SyncStateStore().getState().getInstallationId();

        assertEquals(id, new SyncStateStore().getState().getInstallationId());
    }

    @Test
    public void saveRoundTripsCursorAndLeavesNoTempFile() throws IOException {
        SyncStateStore store = new SyncStateStore();
        store.getState().setCursor(1234L);
        store.save();

        SyncState reloaded = new SyncStateStore().getState();

        assertEquals(1234L, reloaded.getCursor());
        assertFalse(Files.exists(store.getFilePath().resolveSibling("sync-state.json.tmp")));
    }

    @Test
    public void trackedItemsRoundTripWithAbsentAndUnknownFields() throws IOException {
        SyncStateStore store = new SyncStateStore();
        java.util.Map<String, String> shadow = new java.util.LinkedHashMap<>();
        shadow.put("color", "Red");
        shadow.put("built", null);
        store.getState().getCars().put("car-1", new TrackedItem("MVL1", shadow));
        store.getState().setReconcileSequence(7L);
        store.save();

        SyncState reloaded = new SyncStateStore().getState();

        TrackedItem t = reloaded.getTracked(jmri.jmrit.railops.api.model.EntityType.CAR).get("car-1");
        assertEquals("MVL1", t.getExternalId());
        assertEquals("Red", t.getShadow().get("color"));
        assertTrue(t.getShadow().containsKey("built"), "agreed absent is kept");
        assertNull(t.getShadow().get("built"));
        assertFalse(t.getShadow().containsKey("length"), "no baseline stays missing");
        assertEquals(7L, reloaded.getReconcileSequence());
        assertTrue(reloaded.getLocomotives().isEmpty());
    }

    @Test
    public void ignoresUnknownFields() throws IOException {
        Path path = new SyncStateStore().getFilePath();
        write(path, "{\"schemaVersion\":1,\"installationId\":\"" + UUID.randomUUID()
                + "\",\"futureField\":true}");

        assertNotNull(new SyncStateStore().getState().getInstallationId());
    }

    @Test
    public void refusesNewerSchema() throws IOException {
        Path path = new SyncStateStore().getFilePath();
        write(path, "{\"schemaVersion\":99,\"installationId\":\"" + UUID.randomUUID() + "\"}");

        assertThrows(IOException.class, () -> new SyncStateStore().getState());
    }

    @Test
    public void unreadableFileIsReportedNotReplaced() throws IOException {
        Path path = new SyncStateStore().getFilePath();
        write(path, "{not json");

        assertThrows(IOException.class, () -> new SyncStateStore().getState());
        assertEquals("{not json", Files.readString(path));
    }

    @Test
    public void missingInstallationIdIsReported() throws IOException {
        Path path = new SyncStateStore().getFilePath();
        write(path, "{\"schemaVersion\":1}");

        assertThrows(IOException.class, () -> new SyncStateStore().getState());
    }

    @Test
    public void profilesGetDifferentInstallationIds(@TempDir File other) throws IOException {
        String first = new SyncStateStore().getState().getInstallationId();

        JUnitUtil.resetProfileManager(new NullProfile(other));
        String second = new SyncStateStore().getState().getInstallationId();

        assertNotEquals(first, second);
    }

    private static void write(Path path, String json) throws IOException {
        Files.createDirectories(path.getParent());
        Files.write(path, json.getBytes(StandardCharsets.UTF_8));
    }

    @BeforeEach
    public void setUp(@TempDir File folder) throws IOException {
        JUnitUtil.setUp();
        profileDir = folder;
        JUnitUtil.resetProfileManager(new NullProfile(folder));
    }

    @AfterEach
    public void tearDown() {
        JUnitUtil.tearDown();
    }
}
