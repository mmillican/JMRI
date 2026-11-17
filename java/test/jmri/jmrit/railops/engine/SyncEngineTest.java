package jmri.jmrit.railops.engine;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import jmri.InstanceManager;
import jmri.jmrit.operations.OperationsTestCase;
import jmri.jmrit.operations.rollingstock.cars.Car;
import jmri.jmrit.operations.rollingstock.cars.CarManager;
import jmri.jmrit.operations.rollingstock.engines.Engine;
import jmri.jmrit.operations.rollingstock.engines.EngineManager;
import jmri.jmrit.railops.api.ApiException;
import jmri.jmrit.railops.api.ApiUnavailableException;
import jmri.jmrit.railops.api.CursorExpiredException;
import jmri.jmrit.railops.api.RailOpsClient;
import jmri.jmrit.railops.api.model.ChangeKind;
import jmri.jmrit.railops.api.model.EntityType;
import jmri.jmrit.railops.api.model.RosterModels;
import jmri.jmrit.railops.api.model.RowOutcome;
import jmri.jmrit.railops.api.model.SyncModels;
import jmri.jmrit.railops.api.model.SyncRequests;
import jmri.jmrit.railops.api.model.WinningSide;
import jmri.jmrit.railops.fields.Fingerprint;
import jmri.jmrit.railops.jmri.OperationsRoster;
import jmri.jmrit.railops.state.ConflictRecord;
import jmri.jmrit.railops.state.SyncState;
import jmri.jmrit.railops.state.SyncStateStore;
import jmri.jmrit.railops.state.TrackedItem;
import jmri.util.JUnitAppender;
import jmri.util.JUnitUtil;
import jmri.util.ThreadingUtil;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static jmri.jmrit.railops.engine.LookupFixtures.link;
import static org.junit.jupiter.api.Assertions.*;

public class SyncEngineTest extends OperationsTestCase {

    /** An in-memory RailOps account with a change feed. */
    private static final class FakeClient extends RailOpsClient {
        final List<RosterModels.Railroad> railroads = new ArrayList<>();
        final List<RosterModels.CarType> carTypes = new ArrayList<>();
        final List<RosterModels.LocomotiveModel> models = new ArrayList<>();
        final Map<String, RosterModels.Car> cars = new LinkedHashMap<>();
        final Map<String, RosterModels.Locomotive> locomotives = new LinkedHashMap<>();
        final List<SyncModels.Link> links = new ArrayList<>();
        final List<SyncModels.Change> feed = new ArrayList<>();
        final List<SyncRequests.CarUpsertRow> carRows = new ArrayList<>();
        final List<SyncRequests.LocomotiveUpsertRow> locoRows = new ArrayList<>();
        final List<SyncRequests.ConflictRecordItem> conflicts = new ArrayList<>();
        final List<String> fetched = new ArrayList<>();
        final List<String> deletedLinks = new ArrayList<>();
        final Map<String, String> failRows = new HashMap<>();
        int carBatches;
        long head = 100;
        long sequence = 100;
        boolean expired;
        boolean fetchFails;

        FakeClient() {
            super("http://localhost:1/", "key", Duration.ofSeconds(1), Duration.ofSeconds(1));
        }

        void change(EntityType type, String id, ChangeKind kind) {
            SyncModels.Change c = new SyncModels.Change();
            c.sequence = ++sequence;
            c.entityType = type;
            c.entityId = id;
            c.changeKind = kind;
            feed.add(c);
            head = sequence;
        }

        @Override
        public SyncModels.Handshake handshake() {
            SyncModels.Handshake h = new SyncModels.Handshake();
            h.compatible = true;
            h.protocolVersion = PROTOCOL_VERSION;
            h.headSequence = head;
            return h;
        }

        @Override
        public SyncModels.ChangesPage getChanges(long since, java.util.Collection<EntityType> types, int limit)
                throws ApiException {
            if (expired) {
                throw new CursorExpiredException("gone", null);
            }
            SyncModels.ChangesPage page = new SyncModels.ChangesPage();
            page.nextCursor = since;
            for (SyncModels.Change c : feed) {
                if (c.sequence > since && page.changes.size() < 2) { // small pages to exercise paging
                    page.changes.add(c);
                    page.nextCursor = c.sequence;
                }
            }
            page.hasMore = feed.stream().anyMatch(c -> c.sequence > page.nextCursor);
            page.headSequence = head;
            return page;
        }

        @Override
        public SyncModels.FetchResult<RosterModels.Car> fetchCars(List<String> ids) throws ApiException {
            if (fetchFails) {
                throw new ApiUnavailableException("down", 503, null, null);
            }
            fetched.addAll(ids);
            SyncModels.FetchResult<RosterModels.Car> r = new SyncModels.FetchResult<>();
            ids.forEach(id -> {
                if (cars.containsKey(id)) {
                    r.items.add(cars.get(id));
                } else {
                    r.missingIds.add(id);
                }
            });
            return r;
        }

        @Override
        public SyncModels.FetchResult<RosterModels.Locomotive> fetchLocomotives(List<String> ids) {
            fetched.addAll(ids);
            SyncModels.FetchResult<RosterModels.Locomotive> r = new SyncModels.FetchResult<>();
            ids.forEach(id -> {
                if (locomotives.containsKey(id)) {
                    r.items.add(locomotives.get(id));
                } else {
                    r.missingIds.add(id);
                }
            });
            return r;
        }

        @Override
        public SyncModels.UpsertResult<RosterModels.Car> upsertCars(String installationId,
                List<SyncRequests.CarUpsertRow> rows) {
            carRows.addAll(rows);
            carBatches++;
            SyncModels.UpsertResult<RosterModels.Car> result = new SyncModels.UpsertResult<>();
            // like SyncRowResolver: every row is checked against the state before the batch
            Map<String, String> holders = new HashMap<>();
            cars.values().forEach(c -> holders.put(c.railroad.id + "/" + c.roadNumber, c.id));
            Set<String> claimed = new HashSet<>();
            List<String> refused = new ArrayList<>();
            for (SyncRequests.CarUpsertRow row : rows) {
                String code = failRows.get(row.id);
                SyncModels.Link byExternal = carLink(row.externalId);
                String key = row.railroadId + "/" + row.roadNumber;
                String holder = holders.get(key);
                if (code == null && byExternal != null && !byExternal.entityId.equals(row.id)) {
                    code = "Sync.RowLinkMismatch";
                } else if (code == null && ((holder != null && !holder.equals(row.id)) || !claimed.add(key))) {
                    code = "Sync.RowRoadNumberInUse";
                }
                refused.add(code);
            }
            for (int i = 0; i < rows.size(); i++) {
                SyncRequests.CarUpsertRow row = rows.get(i);
                SyncModels.UpsertRowResult<RosterModels.Car> r = new SyncModels.UpsertRowResult<>();
                r.clientRowId = row.clientRowId;
                r.id = row.id;
                if (refused.get(i) != null) {
                    r.outcome = RowOutcome.FAILED;
                    r.error = new SyncModels.RowError();
                    r.error.code = refused.get(i);
                    r.error.name = "failed: " + r.error.code;
                    result.rows.add(r);
                    continue;
                }
                RosterModels.Car car = cars.get(row.id);
                car.railroad = railroads.stream().filter(x -> x.id.equals(row.railroadId)).findFirst().orElseThrow();
                car.roadNumber = row.roadNumber;
                SyncModels.Link own = links.stream().filter(l -> l.entityType == EntityType.CAR && l.entityId.equals(row.id))
                        .findFirst().orElse(null);
                if (own != null) {
                    own.externalId = row.externalId;
                } else {
                    links.add(link("car-link-" + row.id, EntityType.CAR, row.externalId, row.id, true));
                }
                if (row.carTypeId.isSet()) {
                    car.carType = carTypes.stream().filter(t -> t.id.equals(row.carTypeId.getValue())).findFirst().orElseThrow();
                }
                if (row.length.isSet()) {
                    car.length = row.length.getValue();
                }
                if (row.color.isSet()) {
                    car.color = row.color.getValue();
                }
                if (row.notes.isSet()) {
                    car.notes = row.notes.getValue();
                }
                change(EntityType.CAR, car.id, ChangeKind.UPDATED); // our own write comes back
                r.outcome = RowOutcome.UPDATED;
                r.item = car;
                result.rows.add(r);
            }
            return result;
        }

        @Override
        public SyncModels.UpsertResult<RosterModels.Locomotive> upsertLocomotives(String installationId,
                List<SyncRequests.LocomotiveUpsertRow> rows) {
            locoRows.addAll(rows);
            SyncModels.UpsertResult<RosterModels.Locomotive> result = new SyncModels.UpsertResult<>();
            for (SyncRequests.LocomotiveUpsertRow row : rows) {
                SyncModels.UpsertRowResult<RosterModels.Locomotive> r = new SyncModels.UpsertRowResult<>();
                r.clientRowId = row.clientRowId;
                r.id = row.id;
                RosterModels.Locomotive l = locomotives.get(row.id);
                if (row.horsePower.isSet()) {
                    l.horsePower = row.horsePower.getValue();
                }
                if (row.length.isSet()) {
                    l.length = row.length.getValue();
                }
                r.outcome = RowOutcome.UPDATED;
                r.item = l;
                result.rows.add(r);
            }
            return result;
        }

        SyncModels.Link carLink(String externalId) {
            return links.stream().filter(l -> l.entityType == EntityType.CAR && l.externalId.equals(externalId))
                    .findFirst().orElse(null);
        }

        @Override
        public List<RosterModels.Railroad> getAllRailroads() {
            return railroads;
        }

        @Override
        public List<RosterModels.CarType> getAllCarTypes() {
            return carTypes;
        }

        @Override
        public List<RosterModels.LocomotiveModel> getAllLocomotiveModels() {
            return models;
        }

        @Override
        public List<SyncModels.Link> getAllLinks(String installationId, EntityType entityType) {
            List<SyncModels.Link> out = new ArrayList<>();
            links.stream().filter(l -> entityType == null || l.entityType == entityType).forEach(out::add);
            return out;
        }

        @Override
        public List<SyncModels.Link> upsertLinks(String installationId, List<SyncRequests.LinkUpsertItem> items) {
            for (SyncRequests.LinkUpsertItem i : items) {
                links.add(link("new-link", i.entityType, i.externalId, i.entityId, true));
            }
            return List.of();
        }

        @Override
        public void deleteLink(String linkId) {
            deletedLinks.add(linkId);
            links.removeIf(l -> l.id.equals(linkId));
        }

        @Override
        public List<SyncModels.Conflict> recordConflicts(String installationId,
                List<SyncRequests.ConflictRecordItem> items) {
            conflicts.addAll(items);
            return List.of();
        }
    }

    private FakeClient api;
    private OperationsRoster roster;
    private SyncStateStore store;
    private RosterModels.Railroad mvl;
    private RosterModels.CarType boxcar;
    private RosterModels.CarType gondola;
    private RosterModels.LocomotiveModel mv1;
    private ChangeTracker tracker;

    // ---- pull and push ----

    @Test
    public void railOpsEditIsWrittenToJmri() throws Exception {
        Car c = linkedCar("car-1", "1", 40, "Red");
        api.cars.get("car-1").color = "Green";
        api.change(EntityType.CAR, "car-1", ChangeKind.UPDATED);
        api.change(EntityType.CAR, "car-2", ChangeKind.CREATED); // not linked

        SyncEngine.Result result = engine(false).run();

        assertEquals("Green", c.getColorName());
        assertEquals("Green", shadow("car-1").get("color"));
        assertEquals(1, api.carRows.size(), "sent only to refresh the link's fingerprint");
        SyncRequests.CarUpsertRow row = api.carRows.get(0);
        assertFalse(row.color.isSet(), "no field values");
        assertEquals(Fingerprint.of(roster.readCar(c)), row.externalFingerprint);
        assertEquals(row.externalFingerprint, tracked("car-1").getFingerprint());
        assertEquals(1, result.getUpdatedInJmri());
        assertEquals(1, result.getNotLinked());
        assertEquals(2, result.getChanges());
        assertEquals(102L, store.getState().getCursor());

        api.carRows.clear();
        engine(false).run();
        assertTrue(api.carRows.isEmpty(), "nothing more to send");
    }

    @Test
    public void jmriEditIsSentAndItsEchoChangesNothing() throws Exception {
        Car c = linkedCar("car-1", "1", 40, "Red");
        c.setLength("44");

        SyncEngine.Result result = engine(false).run();

        assertEquals(1, api.carRows.size());
        SyncRequests.CarUpsertRow row = api.carRows.get(0);
        assertEquals("car-1", row.id);
        assertEquals("MVL1", row.externalId);
        assertEquals("rr-1", row.railroadId);
        assertEquals("1", row.roadNumber);
        assertEquals(44, row.length.getValue());
        assertFalse(row.color.isSet(), "unchanged fields are not sent");
        assertFalse(row.carTypeId.isSet());
        assertNotNull(row.externalFingerprint);
        assertEquals(1, result.getUpdatedInRailOps());
        assertEquals("44", shadow("car-1").get("length"));

        // the upsert comes back through the feed
        result = engine(false).run();
        assertEquals(1, api.carRows.size(), "the echo is not sent again");
        assertEquals(0, result.getUpdatedInJmri());
        assertEquals("44", c.getLength());
    }

    @Test
    public void untouchedItemsAreNotFetched() throws Exception {
        linkedCar("car-1", "1", 40, "Red");
        engine(false).run();
        assertTrue(api.fetched.isEmpty());
    }

    @Test
    public void bothChangedRailOpsWinsAndTheConflictIsSent() throws Exception {
        Car c = linkedCar("car-1", "1", 40, "Red");
        c.setColorName("Blue");
        api.cars.get("car-1").color = "Green";
        api.change(EntityType.CAR, "car-1", ChangeKind.UPDATED);

        SyncEngine.Result result = engine(false).run();

        assertEquals("Green", c.getColorName());
        assertEquals(1, result.getConflicts());
        assertEquals(1, api.conflicts.size());
        SyncRequests.ConflictRecordItem sent = api.conflicts.get(0);
        assertEquals("color", sent.fieldName);
        assertEquals(WinningSide.RAILOPS, sent.winningSide);
        assertEquals("Green", sent.winningValue);
        assertEquals("Blue", sent.losingValue);
        assertEquals("car-1", sent.entityId);
        assertEquals(EntityType.CAR, sent.entityType);
        assertEquals("2026-11-12T10:00:00Z", sent.detectedUtc);
        assertEquals(sent.detectedUtc, sent.resolvedUtc);
        assertTrue(store.getState().getConflicts().get(0).isSent());

        engine(false).run();
        assertEquals(1, api.conflicts.size(), "a sent conflict is not sent again");
    }

    @Test
    public void lookupChangesMapBothWays() throws Exception {
        Car c = linkedCar("car-1", "1", 40, "Red");
        api.carTypes.add(gondola); // no JMRI value is linked to it yet
        api.cars.get("car-1").carType = gondola;
        api.change(EntityType.CAR, "car-1", ChangeKind.UPDATED);

        engine(false).run();

        assertEquals("Gondola", c.getTypeName(), "an unlinked RailOps type is registered under its own name");
        assertTrue(api.links.stream().anyMatch(l -> "Gondola".equals(l.externalId) && "ct-2".equals(l.entityId)));
        assertEquals("ct-2", shadow("car-1").get("type"));

        c.setTypeName("Boxcar");
        engine(false).run();
        assertEquals("ct-1", api.carRows.get(api.carRows.size() - 1).carTypeId.getValue());
    }

    @Test
    public void unmappedJmriValueHoldsTheField() throws Exception {
        Car c = linkedCar("car-1", "1", 40, "Red");
        c.setTypeName("Hopper - Sand");
        c.setLength("44");

        SyncEngine.Result result = engine(false).run();

        assertEquals(1, result.getHeld());
        SyncRequests.CarUpsertRow row = api.carRows.get(0);
        assertEquals(44, row.length.getValue(), "the rest of the item still syncs");
        assertFalse(row.carTypeId.isSet());
        assertEquals("ct-1", shadow("car-1").get("type"));
        assertTrue(tracked("car-1").getProblem().contains("Hopper - Sand"));
    }

    @Test
    public void renumberInRailOpsRenumbersJmriAndRepointsTheLink() throws Exception {
        linkedCar("car-1", "1", 40, "Red");
        api.cars.get("car-1").roadNumber = "11";
        api.change(EntityType.CAR, "car-1", ChangeKind.UPDATED);

        engine(false).run();

        assertNull(roster.findCarById("MVL1"));
        assertNotNull(roster.findCarById("MVL11"));
        assertEquals("MVL11", tracked("car-1").getExternalId());
        assertEquals(1, api.carRows.size(), "the new external ID is sent so the server repoints the link");
        assertEquals("MVL11", api.carRows.get(0).externalId);
        assertEquals("11", api.carRows.get(0).roadNumber);
        assertFalse(tracked("car-1").isLinkPending());
    }

    // ---- negotiated and undecided fields ----

    @Test
    public void commentChangedOnBothSidesWaitsForTheUser() throws Exception {
        Car c = linkedCar("car-1", "1", 40, "Red");
        shadow("car-1").put("comment", "old");
        c.setComment("from JMRI");
        api.cars.get("car-1").notes = "from RailOps";
        api.change(EntityType.CAR, "car-1", ChangeKind.UPDATED);

        SyncEngine.Result result = engine(true).run();

        assertEquals("from JMRI", c.getComment());
        assertEquals("from RailOps", api.cars.get("car-1").notes);
        assertEquals(1, result.getOpenConflicts());
        assertTrue(api.conflicts.isEmpty(), "open conflicts stay local");
        ConflictRecord open = store.getState().getConflicts().get(0);
        assertEquals(ConflictRecord.Kind.NEGOTIATED, open.getKind());
        assertTrue(open.isOpen());

        api.fetched.clear();
        result = engine(true).run();
        assertEquals(1, store.getState().getConflicts().size(), "not logged twice");
        assertTrue(api.fetched.isEmpty(), "nothing new to merge");

        engine(true).resolveConflict(open.getId(), WinningSide.EXTERNAL);
        engine(true).run();

        assertEquals("from JMRI", api.cars.get("car-1").notes);
        assertEquals("from JMRI", shadow("car-1").get("comment"));
        assertEquals(1, api.conflicts.size());
        assertEquals(WinningSide.EXTERNAL, api.conflicts.get(0).winningSide);
        assertEquals("from JMRI", api.conflicts.get(0).winningValue);
        assertEquals("from RailOps", api.conflicts.get(0).losingValue);
        assertNotNull(api.conflicts.get(0).resolvedUtc);
    }

    @Test
    public void noAgreedValueAsksUnlessTheSidesAgree() throws Exception {
        Car c = linkedCar("car-1", "1", 40, "Red");
        shadow("car-1").remove("color");
        shadow("car-1").remove("length");
        c.setColorName("Blue");

        engine(false).run();

        assertEquals("Blue", c.getColorName());
        assertEquals("Red", api.cars.get("car-1").color);
        assertEquals("40", shadow("car-1").get("length"), "equal values become agreed");
        assertFalse(shadow("car-1").containsKey("color"));
        ConflictRecord open = store.getState().getConflicts().get(0);
        assertEquals(ConflictRecord.Kind.UNDECIDED, open.getKind());

        engine(false).resolveConflict(open.getId(), WinningSide.RAILOPS);
        engine(false).run();
        assertEquals("Red", c.getColorName());
        assertEquals(WinningSide.RAILOPS, api.conflicts.get(0).winningSide);
    }

    @Test
    public void openConflictGoesAwayWhenTheSidesAgreeAgain() throws Exception {
        Car c = linkedCar("car-1", "1", 40, "Red");
        shadow("car-1").remove("color");
        c.setColorName("Blue");
        engine(false).run();
        assertEquals(1, store.getState().getConflicts().size());

        c.setColorName("Red");
        engine(false).run();

        assertTrue(store.getState().getConflicts().isEmpty());
        assertEquals("Red", shadow("car-1").get("color"));
        assertTrue(api.conflicts.isEmpty());
    }

    // ---- engine models ----

    @Test
    public void railOpsHpIsWrittenToTheModelOnlyWhenEveryEngineAgrees() throws Exception {
        Engine a = linkedEngine("loco-1", "10", 1500);
        Engine b = linkedEngine("loco-2", "11", 1500);
        api.locomotives.get("loco-1").horsePower = 1750;
        api.change(EntityType.LOCOMOTIVE, "loco-1", ChangeKind.UPDATED);

        SyncEngine.Result result = engine(false).run();

        assertEquals("1500", a.getHp(), "loco-2 still says 1500, so the shared model is left alone");
        assertEquals(1, result.getOpenConflicts());
        ConflictRecord open = store.getState().getConflicts().get(0);
        assertEquals(ConflictRecord.Kind.MODEL, open.getKind());
        assertEquals("loco-1", open.getEntityId());
        assertEquals("1500", shadow(EntityType.LOCOMOTIVE, "loco-1").get("hp"));
        assertTrue(api.locoRows.isEmpty(), "RailOps keeps its per-locomotive value");

        api.locomotives.get("loco-2").horsePower = 1750;
        api.change(EntityType.LOCOMOTIVE, "loco-2", ChangeKind.UPDATED);
        engine(false).run();

        assertEquals("1750", a.getHp());
        assertEquals("1750", b.getHp());
        assertEquals("1750", shadow(EntityType.LOCOMOTIVE, "loco-1").get("hp"));
        assertEquals("1750", shadow(EntityType.LOCOMOTIVE, "loco-2").get("hp"));
        assertTrue(store.getState().getConflicts().isEmpty(), "the open conflict is settled");
    }

    @Test
    public void jmriModelChangeReachesEveryLinkedEngine() throws Exception {
        Engine a = linkedEngine("loco-1", "10", 1500);
        linkedEngine("loco-2", "11", 1500);
        a.setHp("2000"); // changes the model, so both engines

        engine(false).run();

        assertEquals(2, api.locoRows.size());
        api.locoRows.forEach(r -> assertEquals(2000, r.horsePower.getValue()));
        assertEquals(2000, api.locomotives.get("loco-2").horsePower);
    }

    // ---- deletes, missing items and failures ----

    @Test
    public void railOpsDeleteWaitsForTheUser() throws Exception {
        linkedCar("car-1", "1", 40, "Red");
        linkedCar("car-2", "2", 40, "Red");
        api.cars.remove("car-1");
        api.cars.remove("car-2");
        api.change(EntityType.CAR, "car-1", ChangeKind.DELETED);
        api.change(EntityType.CAR, "car-2", ChangeKind.DELETED);
        api.links.add(link("L1", EntityType.CAR, "MVL1", "car-1", true));
        api.links.add(link("L2", EntityType.CAR, "MVL2", "car-2", true));

        SyncEngine.Result result = engine(false).run();

        assertEquals(2, result.getDeletedInRailOps());
        assertNotNull(roster.findCarById("MVL1"), "nothing is deleted without asking");
        assertTrue(tracked("car-1").isDeletedInRailOps());

        engine(false).settleDeleted(EntityType.CAR, "car-1", false);
        engine(false).settleDeleted(EntityType.CAR, "car-2", true);

        assertNotNull(roster.findCarById("MVL1"), "unlink keeps the JMRI car");
        assertNull(roster.findCarById("MVL2"));
        assertEquals(List.of("L1", "L2"), api.deletedLinks);
        assertTrue(store.getState().getCars().isEmpty());
    }

    @Test
    public void missingWithoutATombstoneIsNotADelete() throws Exception {
        linkedCar("car-1", "1", 40, "Red");
        api.cars.remove("car-1");
        api.change(EntityType.CAR, "car-1", ChangeKind.UPDATED);

        SyncEngine.Result result = engine(false).run();

        assertFalse(tracked("car-1").isDeletedInRailOps());
        assertNotNull(tracked("car-1").getProblem());
        assertEquals(1, result.getFailed());
    }

    @Test
    public void linkedJmriItemThatIsGoneIsReported() throws Exception {
        Car c = linkedCar("car-1", "1", 40, "Red");
        roster.deleteCar(c);

        SyncEngine.Result result = engine(false).run();

        assertEquals(1, result.getMissingInJmri());
        assertTrue(tracked("car-1").isMissingInJmri());
        assertNotNull(store.getState().getCars().get("car-1"), "still linked, for step 8's renumber check");
    }

    @Test
    public void failedRowIsSentAgainNextRun() throws Exception {
        Car c = linkedCar("car-1", "1", 40, "Red");
        c.setLength("44");
        api.failRows.put("car-1", "Sync.RowInvalidRailroad");

        SyncEngine.Result result = engine(false).run();

        assertEquals(1, result.getFailed());
        assertEquals("40", shadow("car-1").get("length"));
        assertTrue(tracked("car-1").getProblem().contains("Sync.RowInvalidRailroad"));

        api.failRows.clear();
        engine(false).run();
        assertEquals(2, api.carRows.size());
        assertEquals("44", shadow("car-1").get("length"));
        assertNull(tracked("car-1").getProblem());
    }

    @Test
    public void rowLinkedToADeletedItemBecomesADeletePrompt() throws Exception {
        Car c = linkedCar("car-1", "1", 40, "Red");
        c.setLength("44");
        api.failRows.put("car-1", "Sync.RowLinkedItemDeleted");

        engine(false).run();

        assertTrue(tracked("car-1").isDeletedInRailOps());
    }

    @Test
    public void cursorOnlyAdvancesAfterApplying() throws Exception {
        Car c = linkedCar("car-1", "1", 40, "Red");
        api.cars.get("car-1").color = "Green";
        api.change(EntityType.CAR, "car-1", ChangeKind.UPDATED);
        api.fetchFails = true;

        assertThrows(ApiUnavailableException.class, () -> engine(false).run());
        assertEquals(100L, store.getState().getCursor());
        assertEquals("Red", c.getColorName());

        api.fetchFails = false;
        engine(false).run();
        assertEquals("Green", c.getColorName());
        assertEquals(101L, store.getState().getCursor());
    }

    @Test
    public void expiredCursorMergesEveryLinkedItem() throws Exception {
        Car c = linkedCar("car-1", "1", 40, "Red");
        linkedCar("car-2", "2", 40, "Red");
        api.cars.get("car-1").color = "Green"; // missed: the feed was pruned
        api.expired = true;
        api.head = 250;

        SyncEngine.Result result = engine(false).run();

        assertTrue(result.isFullResync());
        JUnitAppender.assertWarnMessage("RailOps change feed cursor 100 has expired; merging every linked item");
        assertEquals("Green", c.getColorName());
        assertEquals(2, api.fetched.size());
        assertEquals(250L, store.getState().getCursor());
    }

    @Test
    public void needsTheFirstReconcile() throws Exception {
        store.getState().setCursor(null);
        assertThrows(java.io.IOException.class, () -> engine(false).run());
    }

    // ---- JMRI renumbers and deletes ----

    @Test
    public void jmriRenumberSeenLiveIsSentWithTheNewExternalId() throws Exception {
        Car c = linkedCar("car-1", "1", 40, "Red");
        api.links.add(link("L1", EntityType.CAR, "MVL1", "car-1", true));
        track();

        ThreadingUtil.runOnGUI(() -> c.setNumber("5"));

        assertEquals("MVL5", tracked("car-1").getExternalId(), "applied at once, no sync running");
        assertEquals("MVL1", tracked("car-1").getLinkedAs());

        engine(false).run();

        SyncRequests.CarUpsertRow row = api.carRows.get(0);
        assertEquals("MVL5", row.externalId);
        assertEquals("5", row.roadNumber);
        assertEquals("5", api.cars.get("car-1").roadNumber);
        assertEquals("MVL5", api.carLink("MVL5") == null ? null : api.carLink("MVL5").externalId);
        assertFalse(tracked("car-1").isLinkPending());
        assertEquals("5", shadow("car-1").get("number"));
    }

    @Test
    public void jmriDeleteUnlinksAndRailOpsKeepsTheItem() throws Exception {
        Car c = linkedCar("car-1", "1", 40, "Red");
        linkedCar("car-2", "2", 40, "Red");
        api.links.add(link("L1", EntityType.CAR, "MVL1", "car-1", true));
        api.links.add(link("L2", EntityType.CAR, "MVL2", "car-2", true));
        track();

        roster.deleteCar(c);
        JUnitUtil.waitFor(() -> tracked("car-1").isRemovedInJmri(), "the delete is seen");

        SyncEngine.Result result = engine(false).run();

        assertEquals(1, result.getUnlinked());
        assertNull(tracked("car-1"));
        assertEquals(List.of("L1"), api.deletedLinks);
        assertTrue(api.cars.containsKey("car-1"), "RailOps is never told to delete");
        assertNotNull(tracked("car-2"));
    }

    @Test
    public void swappedRoadNumbersGoThroughTemporaryNumbers() throws Exception {
        Car one = linkedCar("car-1", "1", 40, "Red");
        Car two = linkedCar("car-2", "2", 40, "Red");
        api.links.add(link("L1", EntityType.CAR, "MVL1", "car-1", true));
        api.links.add(link("L2", EntityType.CAR, "MVL2", "car-2", true));
        track();

        // JMRI needs a spare number to swap, too
        ThreadingUtil.runOnGUI(() -> {
            one.setNumber("99");
            two.setNumber("1");
            one.setNumber("2");
        });
        assertEquals("MVL2", tracked("car-1").getExternalId());
        assertEquals("MVL1", tracked("car-2").getExternalId());

        SyncEngine.Result result = engine(false).run();

        assertEquals("2", api.cars.get("car-1").roadNumber);
        assertEquals("1", api.cars.get("car-2").roadNumber);
        assertEquals("car-1", api.carLink("MVL2").entityId);
        assertEquals("car-2", api.carLink("MVL1").entityId);
        assertEquals(4, api.carBatches, "sent, sent again, parked, sent");
        assertTrue(api.carRows.stream().anyMatch(r -> r.roadNumber.startsWith(SyncEngine.PARKED_PREFIX)));
        for (String id : List.of("car-1", "car-2")) {
            assertFalse(tracked(id).isParked());
            assertFalse(tracked(id).isLinkPending());
            assertNull(tracked(id).getProblem());
        }
        assertEquals(0, result.getFailed());
        assertEquals("2", one.getNumber(), "JMRI is not renumbered back");
    }

    @Test
    public void chainOfRenumbersIsSentAgainWithoutParking() throws Exception {
        Car one = linkedCar("car-1", "1", 40, "Red");
        Car two = linkedCar("car-2", "2", 40, "Red");
        api.links.add(link("L1", EntityType.CAR, "MVL1", "car-1", true));
        api.links.add(link("L2", EntityType.CAR, "MVL2", "car-2", true));
        track();

        ThreadingUtil.runOnGUI(() -> {
            two.setNumber("3");
            one.setNumber("2");
        });
        engine(false).run();

        assertEquals("2", api.cars.get("car-1").roadNumber);
        assertEquals("3", api.cars.get("car-2").roadNumber);
        assertEquals(2, api.carBatches);
        assertTrue(api.carRows.stream().noneMatch(r -> r.roadNumber.startsWith(SyncEngine.PARKED_PREFIX)));
    }

    @Test
    public void numberHeldByAnUnlinkedItemIsAProblemNotASwap() throws Exception {
        Car c = linkedCar("car-1", "1", 40, "Red");
        RosterModels.Car other = new RosterModels.Car();
        other.id = "car-9";
        other.railroad = mvl;
        other.roadNumber = "5";
        api.cars.put("car-9", other);
        track();

        ThreadingUtil.runOnGUI(() -> c.setNumber("5"));
        SyncEngine.Result result = engine(false).run();

        assertEquals(1, result.getFailed());
        assertEquals("1", api.cars.get("car-1").roadNumber);
        assertTrue(tracked("car-1").isLinkPending());
        assertFalse(tracked("car-1").isParked());
        assertEquals("1", shadow("car-1").get("number"), "not agreed until RailOps takes it");
    }

    @Test
    public void parkedItemGetsItsRealNumberNextRun() throws Exception {
        Car c = linkedCar("car-1", "1", 40, "Red");
        TrackedItem t = tracked("car-1");
        // a swap that stopped after parking
        ThreadingUtil.runOnGUI(() -> c.setNumber("2"));
        t.renumbered("MVL2");
        t.setLinkedAs(SyncEngine.PARKED_PREFIX + "car-1");
        t.setParked(true);
        api.cars.get("car-1").roadNumber = SyncEngine.PARKED_PREFIX + "car-1";
        api.change(EntityType.CAR, "car-1", ChangeKind.UPDATED);

        engine(false).run();

        assertEquals("2", c.getNumber(), "the temporary number never reaches JMRI");
        assertEquals("2", api.cars.get("car-1").roadNumber);
        assertFalse(tracked("car-1").isParked());
        assertEquals("2", shadow("car-1").get("number"));
    }

    @Test
    public void renumberByTheEngineIsNotQueued() throws Exception {
        linkedCar("car-1", "1", 40, "Red");
        track();
        api.cars.get("car-1").roadNumber = "11";
        api.change(EntityType.CAR, "car-1", ChangeKind.UPDATED);

        engine(false).run();

        assertFalse(tracker.hasPending());
        assertEquals("MVL11", tracked("car-1").getExternalId());
        assertFalse(tracked("car-1").isLinkPending());
    }

    // ---- fixtures ----

    @BeforeEach
    @Override
    public void setUp() {
        super.setUp();
        roster = new OperationsRoster();
        store = new SyncStateStore();
        api = new FakeClient();
        mvl = new RosterModels.Railroad();
        mvl.id = "rr-1";
        mvl.reportingMark = "MVL";
        mvl.name = "Mill Valley Lines";
        api.railroads.add(mvl);
        boxcar = carType("ct-1", "Boxcar");
        gondola = carType("ct-2", "Gondola");
        api.carTypes.add(boxcar);
        mv1 = new RosterModels.LocomotiveModel();
        mv1.id = "lm-1";
        mv1.name = "MV-1";
        mv1.type = "Diesel";
        api.models.add(mv1);
        api.links.add(link("LR", EntityType.RAILROAD, "MVL", "rr-1", true));
        api.links.add(link("LT", EntityType.CAR_TYPE, "Boxcar", "ct-1", true));
        api.links.add(link("LM", EntityType.LOCOMOTIVE_MODEL, "MV-1", "lm-1", true));
        try {
            store.getState().setCursor(100L);
        } catch (java.io.IOException e) {
            throw new AssertionError(e);
        }
    }

    @AfterEach
    @Override
    public void tearDown() {
        if (tracker != null) {
            tracker.dispose();
        }
        super.tearDown();
    }

    private ChangeTracker track() {
        tracker = new ChangeTracker(InstanceManager.getDefault(CarManager.class),
                InstanceManager.getDefault(EngineManager.class), store);
        tracker.start();
        return tracker;
    }

    private SyncEngine engine(boolean commentSync) {
        return new SyncEngine(api, roster, store, commentSync, tracker,
                Clock.fixed(Instant.parse("2026-11-12T10:00:00Z"), ZoneOffset.UTC));
    }

    /** A car on both sides, linked, with every field agreed. */
    private Car linkedCar(String id, String number, int length, String color) throws Exception {
        Car c = roster.createCar("MVL", number);
        c.setTypeName("Boxcar");
        c.setLength(Integer.toString(length));
        c.setColorName(color);
        RosterModels.Car a = new RosterModels.Car();
        a.id = id;
        a.railroad = mvl;
        a.roadNumber = number;
        a.carType = boxcar;
        a.length = length;
        a.color = color;
        api.cars.put(id, a);
        Map<String, String> shadow = new LinkedHashMap<>();
        shadow.put("road", "rr-1");
        shadow.put("number", number);
        shadow.put("type", "ct-1");
        shadow.put("length", Integer.toString(length));
        shadow.put("color", color);
        shadow.put("built", null);
        TrackedItem t = new TrackedItem(c.getId(), shadow);
        t.setFingerprint(Fingerprint.of(roster.readCar(c)));
        store.getState().getCars().put(id, t);
        return c;
    }

    /** An engine of model MV-1 on both sides, linked, with every field agreed. */
    private Engine linkedEngine(String id, String number, int hp) throws Exception {
        Engine e = roster.createEngine("MVL", number);
        e.setModel("MV-1");
        e.setHp(Integer.toString(hp));
        e.setLength("56");
        RosterModels.Locomotive a = new RosterModels.Locomotive();
        a.id = id;
        a.railroad = mvl;
        a.roadNumber = number;
        a.model = mv1;
        a.horsePower = hp;
        a.length = 56;
        api.locomotives.put(id, a);
        Map<String, String> shadow = new LinkedHashMap<>();
        shadow.put("road", "rr-1");
        shadow.put("number", number);
        shadow.put("model", "lm-1");
        shadow.put("length", "56");
        shadow.put("hp", Integer.toString(hp));
        TrackedItem t = new TrackedItem(e.getId(), shadow);
        t.setFingerprint(Fingerprint.of(roster.readEngine(e)));
        store.getState().getLocomotives().put(id, t);
        return e;
    }

    private TrackedItem tracked(String id) throws Exception {
        return store.getState().getCars().get(id);
    }

    private Map<String, String> shadow(String id) throws Exception {
        return tracked(id).getShadow();
    }

    private Map<String, String> shadow(EntityType type, String id) throws Exception {
        SyncState state = store.getState();
        return state.getTracked(type).get(id).getShadow();
    }

    private static RosterModels.CarType carType(String id, String name) {
        RosterModels.CarType t = new RosterModels.CarType();
        t.id = id;
        t.name = name;
        return t;
    }
}
