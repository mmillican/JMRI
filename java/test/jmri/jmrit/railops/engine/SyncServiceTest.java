package jmri.jmrit.railops.engine;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

import jmri.jmrit.operations.OperationsTestCase;
import jmri.jmrit.operations.rollingstock.cars.Car;
import jmri.jmrit.railops.api.ApiUnavailableException;
import jmri.jmrit.railops.api.RailOpsClient;
import jmri.jmrit.railops.api.model.EntityType;
import jmri.jmrit.railops.api.model.SyncModels;
import jmri.jmrit.railops.api.model.WinningSide;
import jmri.jmrit.railops.jmri.OperationsRoster;
import jmri.jmrit.railops.state.ConflictRecord;
import jmri.jmrit.railops.state.SyncState;
import jmri.jmrit.railops.state.SyncStateStore;
import jmri.jmrit.railops.state.TrackedItem;
import jmri.util.JUnitUtil;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

public class SyncServiceTest extends OperationsTestCase {

    /** A server that is down. */
    private static final class DownClient extends RailOpsClient {
        DownClient() {
            super("http://localhost:1/", "key", Duration.ofSeconds(1), Duration.ofSeconds(1));
        }

        @Override
        public SyncModels.Handshake handshake() throws ApiUnavailableException {
            throw new ApiUnavailableException("down", 503, null, null);
        }

        @Override
        public List<SyncModels.Link> getAllLinks(String installationId, EntityType entityType) {
            return List.of();
        }
    }

    private OperationsRoster roster;
    private SyncStateStore store;
    private SyncService service;

    @Test
    public void statusListsWhatNeedsTheUserWithJmriNames() throws Exception {
        roster.createCar("MVL", "1");
        SyncState state = store.getState();
        state.setCursor(5L);
        TrackedItem deleted = new TrackedItem("MVL1", Map.of());
        deleted.setDeletedInRailOps(true);
        state.getCars().put("car-1", deleted);
        TrackedItem missing = new TrackedItem("MVL2", Map.of());
        missing.setMissingInJmri(true);
        state.getCars().put("car-2", missing);
        TrackedItem held = new TrackedItem("MVL3", Map.of());
        held.setProblem("Car type Hopper is not mapped.");
        state.getCars().put("car-3", held);
        state.getConflicts().add(conflict("c1", "car-1", "MVL1", null, "2026-11-12T10:00:00Z"));
        state.getConflicts().add(conflict("c2", "car-1", "MVL1", WinningSide.RAILOPS, "2026-11-12T09:00:00Z"));
        state.getConflicts().add(conflict("c3", "car-1", "MVL1", WinningSide.EXTERNAL, "2026-11-12T11:00:00Z"));

        SyncStatus status = service.status().get(10, TimeUnit.SECONDS);

        assertTrue(status.isReconciled());
        assertEquals(3, status.getLinkedCars());
        List<SyncStatus.Attention> attention = status.getAttention();
        assertEquals(List.of(SyncStatus.Issue.CONFLICT, SyncStatus.Issue.DELETED_IN_RAILOPS,
                SyncStatus.Issue.MISSING_IN_JMRI, SyncStatus.Issue.PROBLEM),
                attention.stream().map(SyncStatus.Attention::getIssue).collect(java.util.stream.Collectors.toList()));
        assertEquals("MVL 1", attention.get(0).getLabel(), "road and number as JMRI shows them");
        assertEquals("c1", attention.get(0).getConflictId());
        assertTrue(attention.get(0).getDetail().contains("Blue") && attention.get(0).getDetail().contains("Red"),
                attention.get(0).getDetail());
        assertEquals("MVL2", attention.get(2).getLabel(), "no JMRI item: the ID");
        assertEquals("Car type Hopper is not mapped.", attention.get(3).getDetail());
        assertEquals(List.of("2026-11-12T11:00:00Z", "2026-11-12T09:00:00Z"), status.getRecent().stream()
                .map(SyncStatus.Recent::getResolvedUtc).collect(java.util.stream.Collectors.toList()), "newest first");
        assertEquals("Blue", status.getRecent().get(0).getKept());
    }

    @Test
    public void resolveRecordsTheChoice() throws Exception {
        store.getState().getCars().put("car-1", new TrackedItem("MVL1", Map.of()));
        store.getState().getConflicts().add(conflict("c1", "car-1", "MVL1", null, "2026-11-12T10:00:00Z"));

        service.resolveConflict("c1", WinningSide.EXTERNAL).get(10, TimeUnit.SECONDS);

        ConflictRecord c = store.getState().getConflicts().get(0);
        assertEquals(WinningSide.EXTERNAL, c.getWinningSide());
        assertTrue(store.getState().getCars().get("car-1").isRecheck());
    }

    @Test
    public void failedSyncReportsAndClearsRunning() throws Exception {
        store.getState().setCursor(5L);
        List<Object> running = new CopyOnWriteArrayList<>();
        service.addPropertyChangeListener(e -> running.add(e.getNewValue()));

        ExecutionException e = assertThrows(ExecutionException.class,
                () -> service.syncNow().get(10, TimeUnit.SECONDS));

        assertTrue(e.getCause() instanceof ApiUnavailableException);
        JUnitUtil.waitFor(() -> running.size() == 2, "started and finished");
        assertEquals(List.of(true, false), running);
        assertFalse(service.isRunning());
    }

    @Test
    public void workRunsInOrder() throws Exception {
        Car c = roster.createCar("MVL", "1");
        store.getState().getCars().put("car-1", new TrackedItem("MVL1", Map.of()));
        TrackedItem t = store.getState().getCars().get("car-1");
        t.setDeletedInRailOps(true);

        var settle = service.settleDeleted(EntityType.CAR, "car-1", false);
        var status = service.status();

        assertNull(status.get(10, TimeUnit.SECONDS).getAttention().stream().findFirst().orElse(null),
                "read after the settle that was queued first");
        assertTrue(settle.isDone());
        assertNotNull(roster.findCarById(c.getId()), "unlinked, kept in JMRI");
    }

    // ---- fixtures ----

    private static ConflictRecord conflict(String id, String entityId, String externalId, WinningSide side,
            String utc) {
        ConflictRecord c = new ConflictRecord();
        c.setId(id);
        c.setEntityType(EntityType.CAR);
        c.setEntityId(entityId);
        c.setExternalId(externalId);
        c.setFieldName("color");
        c.setKind(side == null ? ConflictRecord.Kind.UNDECIDED : ConflictRecord.Kind.OWNER);
        c.setJmriValue("Blue");
        c.setRailOpsValue("Red");
        c.setJmriDisplay("Blue");
        c.setRailOpsDisplay("Red");
        c.setDetectedUtc(utc);
        if (side != null) {
            c.setWinningSide(side);
            c.setResolvedUtc(utc);
        }
        return c;
    }

    @BeforeEach
    @Override
    public void setUp() {
        super.setUp();
        roster = new OperationsRoster();
        store = new SyncStateStore();
        DownClient client = new DownClient();
        service = new SyncService(store, roster, () -> new SyncEngine(client, roster, store, false, null));
    }

    @AfterEach
    @Override
    public void tearDown() {
        service.shutdown();
        super.tearDown();
    }
}
