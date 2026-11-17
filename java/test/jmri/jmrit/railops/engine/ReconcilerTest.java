package jmri.jmrit.railops.engine;

import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

import jmri.InstanceManager;
import jmri.jmrit.operations.OperationsTestCase;
import jmri.jmrit.operations.rollingstock.cars.Car;
import jmri.jmrit.operations.rollingstock.cars.CarTypes;
import jmri.jmrit.operations.rollingstock.engines.Engine;
import jmri.jmrit.operations.rollingstock.engines.EngineModels;
import jmri.jmrit.operations.setup.Setup;
import jmri.jmrit.railops.api.RailOpsClient;
import jmri.jmrit.railops.api.model.EntityType;
import jmri.jmrit.railops.api.model.RosterModels;
import jmri.jmrit.railops.api.model.RowOutcome;
import jmri.jmrit.railops.api.model.SyncModels;
import jmri.jmrit.railops.api.model.SyncRequests;
import jmri.jmrit.railops.fields.CarFields;
import jmri.jmrit.railops.fields.EngineFields;
import jmri.jmrit.railops.fields.Fingerprint;
import jmri.jmrit.railops.jmri.OperationsRoster;
import jmri.jmrit.railops.state.SyncState;
import jmri.jmrit.railops.state.SyncStateStore;
import jmri.jmrit.railops.state.TrackedItem;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static jmri.jmrit.railops.engine.LookupFixtures.link;
import static org.junit.jupiter.api.Assertions.*;

public class ReconcilerTest extends OperationsTestCase {

    /** An in-memory RailOps account. */
    private static final class FakeClient extends RailOpsClient {
        final List<RosterModels.Railroad> railroads = new ArrayList<>();
        final List<RosterModels.CarType> carTypes = new ArrayList<>();
        final List<RosterModels.LocomotiveModel> models = new ArrayList<>();
        final List<RosterModels.Car> cars = new ArrayList<>();
        final List<RosterModels.Locomotive> locomotives = new ArrayList<>();
        final List<SyncModels.Link> links = new ArrayList<>();
        final List<List<SyncRequests.CarUpsertRow>> carBatches = new ArrayList<>();
        final List<SyncRequests.LinkUpsertItem> linkUpserts = new ArrayList<>();
        long head = 42;
        int nextId = 1;

        FakeClient() {
            super("http://localhost:1/", "key", Duration.ofSeconds(1), Duration.ofSeconds(1));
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
        public List<RosterModels.Car> getAllCars() {
            return cars;
        }

        @Override
        public List<RosterModels.Locomotive> getAllLocomotives() {
            return locomotives;
        }

        @Override
        public List<SyncModels.Link> getAllLinks(String installationId, EntityType entityType) {
            List<SyncModels.Link> out = new ArrayList<>();
            links.stream().filter(l -> entityType == null || l.entityType == entityType).forEach(out::add);
            return out;
        }

        @Override
        public List<SyncModels.Link> upsertLinks(String installationId, List<SyncRequests.LinkUpsertItem> items) {
            linkUpserts.addAll(items);
            for (SyncRequests.LinkUpsertItem i : items) {
                links.add(link("new-link", i.entityType, i.externalId, i.entityId, true));
            }
            return List.of();
        }

        @Override
        public SyncModels.UpsertResult<RosterModels.Car> upsertCars(String installationId,
                List<SyncRequests.CarUpsertRow> rows) {
            carBatches.add(rows);
            SyncModels.UpsertResult<RosterModels.Car> result = new SyncModels.UpsertResult<>();
            for (SyncRequests.CarUpsertRow row : rows) {
                SyncModels.UpsertRowResult<RosterModels.Car> r = new SyncModels.UpsertRowResult<>();
                r.clientRowId = row.clientRowId;
                RosterModels.Car car = row.id == null ? null
                        : cars.stream().filter(c -> c.id.equals(row.id)).findFirst().orElse(null);
                if (car == null) {
                    car = new RosterModels.Car();
                    car.id = "car-new-" + nextId++;
                    car.railroad = railroads.stream().filter(x -> x.id.equals(row.railroadId)).findFirst().orElseThrow();
                    car.roadNumber = row.roadNumber;
                    cars.add(car);
                    r.outcome = RowOutcome.CREATED;
                } else {
                    r.outcome = RowOutcome.UPDATED;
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
                r.id = car.id;
                r.item = car;
                result.rows.add(r);
            }
            return result;
        }
    }

    private FakeClient api;
    private OperationsRoster roster;
    private SyncStateStore store;
    private Reconciler reconciler;
    private RosterModels.Railroad mvl;
    private RosterModels.CarType boxcar;

    @Test
    public void classifiesBothRosters() throws Exception {
        roster.createCar("MVL", "1").setTypeName("Boxcar");        // pairs with car-1
        roster.createCar("MVL", "2").setTypeName("Boxcar");        // only in JMRI
        roster.createCar("MVL", "3").setTypeName("Hopper - Sand"); // unmapped type
        roster.createCar("XYZ", "4").setTypeName("Boxcar");        // unmapped road
        roster.createCar("MVL", "5");                              // no type
        api.cars.add(car("car-1", "1", 40, "Red"));
        api.cars.add(car("car-9", "9", 50, null));                 // only in RailOps

        Reconciler.Plan plan = reconciler.load();

        Map<String, ReconcileItem<Car, RosterModels.Car, SyncRequests.CarUpsertRow>> byLabel = byLabel(plan.getCars());
        assertEquals(ReconcileItem.Status.MATCH, byLabel.get("MVL1").getStatus());
        assertEquals(ReconcileItem.Action.MATCH, byLabel.get("MVL1").getAction());
        assertEquals(ReconcileItem.Status.JMRI_ONLY, byLabel.get("MVL2").getStatus());
        assertEquals(ReconcileItem.Action.SKIP, byLabel.get("MVL2").getAction(), "nothing is created by default");
        assertEquals(ReconcileItem.Status.HELD, byLabel.get("MVL3").getStatus());
        assertTrue(byLabel.get("MVL3").getHoldReasons().get(0).contains("Hopper - Sand"));
        assertEquals(ReconcileItem.Status.HELD, byLabel.get("XYZ4").getStatus());
        assertEquals(ReconcileItem.Status.HELD, byLabel.get("MVL5").getStatus(), "RailOps needs a car type");
        assertEquals(ReconcileItem.Status.RAILOPS_ONLY, byLabel.get("MVL 9").getStatus());
        assertEquals(6, plan.getCars().size());
        assertEquals(42L, store.getState().getReconcileSequence(), "head recorded before reading");
    }

    @Test
    public void matchedPairsFillGapsAndRailOpsWins() throws Exception {
        Car c = roster.createCar("MVL", "1");
        c.setTypeName("Boxcar");
        c.setLength("40");
        c.setColorName("Blue");
        api.cars.add(car("car-1", "1", null, "Red"));

        Reconciler.Plan plan = reconciler.load();
        ReconcileItem<Car, RosterModels.Car, SyncRequests.CarUpsertRow> item = plan.getCars().get(0);

        assertEquals(ReconcileItem.Resolution.SAME, diff(item, "type").getResolution());
        assertEquals(ReconcileItem.Resolution.TO_RAILOPS, diff(item, "length").getResolution());
        assertEquals(ReconcileItem.Resolution.TO_JMRI, diff(item, "color").getResolution());
        assertEquals(ReconcileItem.Resolution.SAME, diff(item, "built").getResolution());

        Reconciler.Result result = reconciler.apply(plan, progress(false));

        assertTrue(result.isComplete());
        assertEquals(1, result.getLinked());
        SyncRequests.CarUpsertRow row = api.carBatches.get(0).get(0);
        assertEquals("car-1", row.id, "the approved pair, not a natural-key lookup");
        assertEquals("MVL1", row.externalId);
        assertEquals(40, row.length.getValue());
        assertFalse(row.color.isSet(), "RailOps owns color");
        assertEquals("Red", c.getColorName());
        assertEquals(jmri.jmrit.railops.fields.Fingerprint.of(roster.readCar(c)), row.externalFingerprint,
                "the fingerprint the car has after the match, so a renumber can be paired later");
        TrackedItem t = store.getState().getCars().get("car-1");
        assertEquals("MVL1", t.getExternalId());
        assertEquals(row.externalFingerprint, t.getFingerprint(), "kept, so a later sync knows when it changes");
        assertEquals("40", t.getShadow().get("length"));
        assertEquals("Red", t.getShadow().get("color"));
        assertTrue(t.getShadow().containsKey("built"));
        assertNull(t.getShadow().get("built"));
        assertFalse(t.getShadow().containsKey("comment"), "comment sync is off");
        assertEquals(42L, store.getState().getCursor());
        assertNull(store.getState().getReconcileSequence());
    }

    @Test
    public void createsOnBothSidesOnlyWhenChosen() throws Exception {
        Car c = roster.createCar("MVL", "2");
        c.setTypeName("Boxcar");
        c.setLength("50");
        c.setColorName(""); // JMRI defaults new cars to Black
        RosterModels.CarType gondola = carType("ct-2", "Gondola");
        api.carTypes.add(gondola);
        RosterModels.Car only = car("car-9", "9", 36, "Black");
        only.carType = gondola;
        api.cars.add(only);
        api.cars.add(car("car-8", "8", 36, null));

        Reconciler.Plan plan = reconciler.load();
        Map<String, ReconcileItem<Car, RosterModels.Car, SyncRequests.CarUpsertRow>> byLabel = byLabel(plan.getCars());
        byLabel.get("MVL2").setAction(ReconcileItem.Action.CREATE_IN_RAILOPS);
        byLabel.get("MVL 9").setAction(ReconcileItem.Action.CREATE_IN_JMRI);

        Reconciler.Result result = reconciler.apply(plan, progress(false));

        assertEquals(1, result.getCreatedInRailOps());
        assertEquals(1, result.getCreatedInJmri());
        assertTrue(result.getFailures().isEmpty());

        Car created = roster.findCar("MVL", "9");
        assertNotNull(created);
        assertEquals("Gondola", created.getTypeName(), "unlinked RailOps type registered by name");
        assertTrue(InstanceManager.getDefault(CarTypes.class).containsName("Gondola"));
        assertEquals("36", created.getLength());
        assertEquals("Black", created.getColorName());
        assertEquals(1, api.linkUpserts.size());
        assertEquals("Gondola", api.linkUpserts.get(0).externalId);
        assertEquals("ct-2", api.linkUpserts.get(0).entityId);
        assertNull(api.linkUpserts.get(0).isPrimary, "server makes the first link primary");
        assertNull(roster.findCar("MVL", "8"), "skipped");

        List<SyncRequests.CarUpsertRow> rows = api.carBatches.get(0);
        assertEquals(2, rows.size());
        SyncRequests.CarUpsertRow newRow = rows.stream().filter(r -> r.id == null).findFirst().orElseThrow();
        assertEquals("MVL2", newRow.externalId);
        assertEquals("ct-1", newRow.carTypeId.getValue());
        assertEquals(50, newRow.length.getValue());
        assertFalse(newRow.color.isSet(), "empty values are not sent on create");
        SyncRequests.CarUpsertRow linkRow = rows.stream().filter(r -> "car-9".equals(r.id)).findFirst().orElseThrow();
        assertEquals("MVL9", linkRow.externalId);
        assertFalse(linkRow.length.isSet(), "link only");

        SyncState state = store.getState();
        assertEquals(2, state.getCars().size());
        assertEquals("MVL9", state.getCars().get("car-9").getExternalId());
        assertEquals("ct-2", state.getCars().get("car-9").getShadow().get("type"));
    }

    @Test
    public void linkedItemsAreNotListedButSeedShadows() throws Exception {
        Car c = roster.createCar("MVL", "1");
        c.setTypeName("Boxcar");
        c.setColorName("Blue");
        api.cars.add(car("car-1", "1", null, "Red"));
        api.links.add(link("L1", EntityType.CAR, "MVL1", "car-1", true));

        Reconciler.Plan plan = reconciler.load();
        assertEquals(ReconcileItem.Status.LINKED, plan.getCars().get(0).getStatus());
        reconciler.apply(plan, progress(false));

        assertTrue(api.carBatches.isEmpty());
        Map<String, String> shadow = store.getState().getCars().get("car-1").getShadow();
        assertEquals("ct-1", shadow.get("type"));
        assertFalse(shadow.containsKey("color"), "differs: no baseline yet");
        assertEquals("Blue", c.getColorName(), "linked items are left to the incremental sync");
    }

    @Test
    public void naturalKeyLinkedElsewhereIsHeldOnBothSides() throws Exception {
        roster.createCar("MVL", "1").setTypeName("Boxcar");
        api.cars.add(car("car-1", "1", null, null));
        api.links.add(link("L1", EntityType.CAR, "OLD1", "car-1", true));

        Reconciler.Plan plan = reconciler.load();

        Map<String, ReconcileItem<Car, RosterModels.Car, SyncRequests.CarUpsertRow>> byLabel = byLabel(plan.getCars());
        ReconcileItem<Car, RosterModels.Car, SyncRequests.CarUpsertRow> jmri = byLabel.get("MVL1");
        assertEquals(ReconcileItem.Status.HELD, jmri.getStatus());
        assertTrue(jmri.getHoldReasons().get(0).contains("OLD1"), jmri.getHoldReasons().toString());
        ReconcileItem<Car, RosterModels.Car, SyncRequests.CarUpsertRow> railOps = byLabel.get("MVL 1");
        assertEquals(ReconcileItem.Status.HELD, railOps.getStatus(), "cannot be created over the JMRI car");
        assertTrue(railOps.getNotes().get(0).contains("OLD1"));
        assertEquals(List.of(ReconcileItem.Action.SKIP), railOps.getAllowedActions());
        assertThrows(IllegalArgumentException.class, () -> railOps.setAction(ReconcileItem.Action.CREATE_IN_JMRI));
    }

    @Test
    public void renumberWhileNotRunningIsOfferedAsAMatch() throws Exception {
        Car c = roster.createCar("MVL", "7");
        c.setTypeName("Boxcar");
        c.setLength("40");
        c.setColorName("Red");
        api.cars.add(car("car-1", "1", 40, "Red"));
        SyncModels.Link old = link("L1", EntityType.CAR, "MVL1", "car-1", true);
        old.externalFingerprint = Fingerprint.of(roster.readCar(c));
        api.links.add(old);
        store.getState().getCars().put("car-1", new TrackedItem("MVL1", Map.of("number", "1")));

        Reconciler.Plan plan = reconciler.load();

        assertEquals(1, plan.getCars().size(), "one pair, not a JMRI-only and a RailOps-only item");
        ReconcileItem<Car, RosterModels.Car, SyncRequests.CarUpsertRow> item = plan.getCars().get(0);
        assertEquals(ReconcileItem.Status.MATCH, item.getStatus());
        assertEquals(ReconcileItem.Action.MATCH, item.getAction());
        assertTrue(item.getNotes().get(0).contains("MVL1"), item.getNotes().toString());

        reconciler.apply(plan, progress(false));

        SyncRequests.CarUpsertRow row = api.carBatches.get(0).get(0);
        assertEquals("car-1", row.id);
        assertEquals("MVL7", row.externalId);
        assertEquals("7", row.roadNumber, "RailOps takes JMRI's new number");
        assertEquals("MVL7", store.getState().getCars().get("car-1").getExternalId());
        assertEquals("7", c.getNumber());
    }

    @Test
    public void identicalCarsAreNotGuessed() throws Exception {
        for (String n : List.of("7", "8")) {
            Car c = roster.createCar("MVL", n);
            c.setTypeName("Boxcar");
            c.setLength("40");
        }
        api.cars.add(car("car-1", "1", 40, null));
        SyncModels.Link old = link("L1", EntityType.CAR, "MVL1", "car-1", true);
        old.externalFingerprint = Fingerprint.of(roster.readCar(roster.findCar("MVL", "7")));
        api.links.add(old);

        Reconciler.Plan plan = reconciler.load();

        assertEquals(3, plan.getCars().size());
        assertTrue(plan.getCars().stream().noneMatch(i -> i.getStatus() == ReconcileItem.Status.MATCH));
    }

    @Test
    public void cancelKeepsTheRecordedSequence() throws Exception {
        roster.createCar("MVL", "1").setTypeName("Boxcar");
        api.cars.add(car("car-1", "1", null, null));
        Reconciler.Plan plan = reconciler.load();
        api.head = 99;

        Reconciler.Result result = reconciler.apply(plan, progress(true));

        assertFalse(result.isComplete());
        assertNull(store.getState().getCursor());
        assertTrue(api.carBatches.isEmpty());
        reconciler.load();
        assertEquals(42L, store.getState().getReconcileSequence(), "the earlier head is kept");
    }

    @Test
    public void engineModelValuesAreLeftAlone() throws Exception {
        Engine e = roster.createEngine("MVL", "3001");
        e.setModel("SD40-2");
        e.setHp("3000");
        RosterModels.LocomotiveModel sd40 = new RosterModels.LocomotiveModel();
        sd40.id = "m-1";
        sd40.name = "SD40-2";
        RosterModels.Locomotive l = new RosterModels.Locomotive();
        l.id = "loco-1";
        l.railroad = mvl;
        l.roadNumber = "3001";
        l.model = sd40;
        l.horsePower = 3200;
        Map<EntityType, List<LookupMapper.Lookup>> lookups = new EnumMap<>(EntityType.class);
        lookups.put(EntityType.RAILROAD, List.of(LookupMapper.Lookup.of(mvl)));
        lookups.put(EntityType.LOCOMOTIVE_MODEL, List.of(LookupMapper.Lookup.of(sd40)));
        LookupMapper mapper = new LookupMapper(lookups, List.of(
                link("R", EntityType.RAILROAD, "MVL", mvl.id, true),
                link("M", EntityType.LOCOMOTIVE_MODEL, "SD40-2", "m-1", true)), Map.of());

        List<ReconcileItem<Engine, RosterModels.Locomotive, SyncRequests.LocomotiveUpsertRow>> items =
                Reconciler.classify(RosterKind.LOCOMOTIVES,
                        List.of(new Reconciler.JmriItem<>(e, e.getId(), roster.readEngine(e))), List.of(l), List.of(),
                        mapper, false, false);

        ReconcileItem<Engine, RosterModels.Locomotive, SyncRequests.LocomotiveUpsertRow> item = items.get(0);
        assertEquals(ReconcileItem.Status.MATCH, item.getStatus());
        assertEquals(ReconcileItem.Resolution.KEEP_BOTH, item.getDiffs().stream()
                .filter(d -> d.getField() == EngineFields.HP).findFirst().orElseThrow().getResolution(),
                "hp is on the JMRI model, shared by other engines");
        assertEquals("3000", InstanceManager.getDefault(EngineModels.class).getModelHorsepower("SD40-2"));
    }

    @Test
    public void resolutionRules() {
        assertEquals(ReconcileItem.Resolution.SAME, Reconciler.resolve(CarFields.COLOR, null, null));
        assertEquals(ReconcileItem.Resolution.TO_RAILOPS, Reconciler.resolve(CarFields.COLOR, "Red", null));
        assertEquals(ReconcileItem.Resolution.TO_JMRI, Reconciler.resolve(CarFields.COLOR, null, "Red"));
        assertEquals(ReconcileItem.Resolution.TO_JMRI, Reconciler.resolve(CarFields.COLOR, "Blue", "Red"));
        assertEquals(ReconcileItem.Resolution.KEEP_BOTH, Reconciler.resolve(CarFields.COMMENT, "a", "b"));
        assertEquals(ReconcileItem.Resolution.TO_JMRI, Reconciler.resolve(CarFields.COMMENT, null, "b"));
        assertEquals(ReconcileItem.Resolution.TO_RAILOPS, Reconciler.resolve(EngineFields.HP, "3000", null));
        assertEquals(ReconcileItem.Resolution.KEEP_BOTH, Reconciler.resolve(EngineFields.HP, null, "3000"));
    }

    @Test
    public void metricLengths() throws Exception {
        Setup.setLengthUnit(Setup.METER);
        Car c = roster.createCar("MVL", "1");
        c.setTypeName("Boxcar");
        api.cars.add(car("car-1", "1", 40, null));

        Reconciler.Plan plan = reconciler.load();
        reconciler.apply(plan, progress(false));

        assertEquals("12", c.getLength(), "40 scale feet in meters");
        assertEquals("40", store.getState().getCars().get("car-1").getShadow().get("length"));
    }

    // ---- helpers ----

    private RosterModels.Car car(String id, String number, Integer length, String color) {
        RosterModels.Car c = new RosterModels.Car();
        c.id = id;
        c.railroad = mvl;
        c.roadNumber = number;
        c.carType = boxcar;
        c.length = length;
        c.color = color;
        return c;
    }

    private static RosterModels.CarType carType(String id, String name) {
        RosterModels.CarType t = new RosterModels.CarType();
        t.id = id;
        t.name = name;
        return t;
    }

    private static ReconcileItem.FieldDiff<Car, RosterModels.Car, SyncRequests.CarUpsertRow> diff(
            ReconcileItem<Car, RosterModels.Car, SyncRequests.CarUpsertRow> item, String field) {
        return item.getDiffs().stream().filter(d -> d.getField().getName().equals(field)).findFirst()
                .orElseThrow(() -> new AssertionError("no diff for " + field));
    }

    private static <J extends jmri.jmrit.operations.rollingstock.RollingStock, A, U extends SyncRequests.UpsertRow>
            Map<String, ReconcileItem<J, A, U>> byLabel(List<ReconcileItem<J, A, U>> items) {
        Map<String, ReconcileItem<J, A, U>> m = new java.util.HashMap<>();
        items.forEach(i -> m.put(i.getLabel(), i));
        return m;
    }

    private static Reconciler.Progress progress(boolean cancel) {
        return new Reconciler.Progress() {
            @Override
            public void progress(EntityType type, int done, int total) {
            }

            @Override
            public boolean isCancelled() {
                return cancel;
            }
        };
    }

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
        api.carTypes.add(boxcar);
        api.links.add(link("LR", EntityType.RAILROAD, "MVL", "rr-1", true));
        api.links.add(link("LT", EntityType.CAR_TYPE, "Boxcar", "ct-1", true));
        reconciler = new Reconciler(api, roster, store, false);
    }
}
