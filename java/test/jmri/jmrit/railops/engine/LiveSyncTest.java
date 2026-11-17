package jmri.jmrit.railops.engine;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Collectors;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import jmri.InstanceManager;
import jmri.jmrit.operations.OperationsTestCase;
import jmri.jmrit.operations.rollingstock.RollingStock;
import jmri.jmrit.operations.rollingstock.cars.Car;
import jmri.jmrit.operations.rollingstock.cars.CarManager;
import jmri.jmrit.operations.rollingstock.engines.Engine;
import jmri.jmrit.operations.rollingstock.engines.EngineManager;
import jmri.jmrit.operations.rollingstock.engines.EngineModels;
import jmri.jmrit.railops.api.ApiAuthException;
import jmri.jmrit.railops.api.ApiException;
import jmri.jmrit.railops.api.ApiUnavailableException;
import jmri.jmrit.railops.api.RailOpsClient;
import jmri.jmrit.railops.api.model.EntityType;
import jmri.jmrit.railops.api.model.RosterModels;
import jmri.jmrit.railops.api.model.RowOutcome;
import jmri.jmrit.railops.api.model.SyncModels;
import jmri.jmrit.railops.api.model.SyncRequests;
import jmri.jmrit.railops.jmri.OperationsRoster;
import jmri.jmrit.railops.state.SyncStateStore;
import jmri.jmrit.railops.state.TrackedItem;
import jmri.util.JUnitUtil;
import jmri.util.ThreadingUtil;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The rewrite plan's live verification (items 1 to 8 and 10) against a real RailOps API.
 * <p>
 * Skipped unless {@code RAILOPS_LIVE_KEY_FILE} names a file holding an API key. Use a throwaway
 * account: the test creates, edits and deletes cars and locomotives there. Each run uses a new
 * installation and road numbers with a per-run prefix, and deletes what it created at the end
 * (set {@code RAILOPS_LIVE_KEEP=true} to keep them). Conflicts it records stay in the account,
 * since the API has no way to delete them.
 * <p>
 * Item 10 also runs when {@code RAILOPS_LIVE_KEY_FILE_2} names a key for a second account. It only
 * touches cars it creates there; that account's existing roster is left alone.
 * <p>
 * {@code RAILOPS_LIVE_URL} sets the API root; the default is the local Aspire stack.
 * Environment variables or system properties of the same name in lower case with dots
 * ({@code railops.live.key.file}) both work.
 */
public class LiveSyncTest extends OperationsTestCase {

    private static final String DEFAULT_URL = "http://localhost:5000/"; // NOI18N
    private static final int CARS = 50;
    private static final int ENGINES = 10;
    private static final int MATCHED_CARS = 20;
    private static final int MATCHED_ENGINES = 5;
    private static final String UNMAPPED_TYPE = "LiveTest Snowplow"; // NOI18N
    private static final String LATER_UNMAPPED_TYPE = "LiveTest Slug"; // NOI18N
    private static final String MODEL = "EMD SD40-2"; // NOI18N
    private static final String[] TYPES = {"Boxcar", "Tank Car", "Covered Hopper", "Stock Car"}; // NOI18N

    private final ObjectMapper _json = new ObjectMapper();
    private final HttpClient _http = HttpClient.newHttpClient();
    private final List<String> _passed = new ArrayList<>();
    private String _url;
    private String _key;
    private String _prefix;
    private OperationsRoster roster;
    private SyncStateStore store;
    private RailOpsClient client;
    private ChangeTracker tracker;
    private final Map<String, String> lookupIds = new HashMap<>();
    private final Map<RollingStock, String> jmriOnlyFields = new IdentityHashMap<>();
    private final List<Car> cars = new ArrayList<>();
    private final List<Engine> engines = new ArrayList<>();

    @Test
    public void planVerification() throws Exception {
        try {
            seed();
            item2FirstRunReconcile();
            item1ConnectionAndProtocol();
            item3UnmappedType();
            item4FieldChanges();
            item5Renumbers();
            item6Deletes();
            item7LostResponse();
            item8JmriOnlyFieldsUntouched();
            item10TwoProfiles();
        } finally {
            log.info("RailOps live verification, run {}: passed {}", _prefix, _passed);
            cleanUp();
        }
    }

    // ---- items ----

    private void item1ConnectionAndProtocol() throws Exception {
        SyncModels.Handshake h = client.handshake();
        assertTrue(h.compatible);
        assertNotNull(h.accountName, "Test Connection shows the account name");
        assertFalse(h.accountName.isBlank());

        RailOpsClient badKey = new RailOpsClient(_url, "not-a-key", Duration.ofSeconds(10), Duration.ofSeconds(30));
        assertThrows(ApiAuthException.class, badKey::handshake, "a bad key is rejected");

        JsonNode future = get("api/sync/handshake?protocolVersion=999");
        assertFalse(future.path("compatible").asBoolean(true), "the server reports a version it does not speak");

        // a pending JMRI change must not be sent when the protocol is incompatible
        Car c = cars.get(12);
        String id = railOpsId(c);
        int before = getCar(id).path("length").asInt();
        ThreadingUtil.runOnGUI(() -> c.setLength(Integer.toString(before + 3)));
        RailOpsClient incompatible = new LiveClient() {
            @Override
            public SyncModels.Handshake handshake() throws ApiException, InterruptedException {
                SyncModels.Handshake x = super.handshake();
                x.compatible = false;
                return x;
            }
        };
        assertThrows(IOException.class, () -> engine(incompatible).run(), "sync stops");
        assertEquals(before, getCar(id).path("length").asInt(), "nothing was sent");
        engine(client).run();
        assertEquals(before + 3, getCar(id).path("length").asInt(), "sent once compatible");
        pass(1);
    }

    private void item2FirstRunReconcile() throws Exception {
        mapLookups();
        int railOpsCarsBefore = railOpsCars().size();
        int railOpsLocosBefore = railOpsLocomotives().size();

        Reconciler reconciler = new Reconciler(client, roster, store, false);
        Reconciler.Plan plan = reconciler.load();

        assertEquals(railOpsCarsBefore, railOpsCars().size(), "load writes nothing to RailOps");
        assertTrue(client.getAllLinks(installationId(), EntityType.CAR).isEmpty(), "no links before approval");
        assertNull(store.getState().getCursor(), "not reconciled before approval");
        Map<ReconcileItem.Status, Long> carStatus = plan.getCars().stream()
                .collect(Collectors.groupingBy(ReconcileItem::getStatus, Collectors.counting()));
        assertEquals(MATCHED_CARS, carStatus.getOrDefault(ReconcileItem.Status.MATCH, 0L).intValue(), carStatus::toString);
        assertEquals(5, carStatus.getOrDefault(ReconcileItem.Status.RAILOPS_ONLY, 0L).intValue(), carStatus::toString);
        assertEquals(1, carStatus.getOrDefault(ReconcileItem.Status.HELD, 0L).intValue(),
                "the car with an unmapped type is held: " + carStatus);
        Map<ReconcileItem.Status, Long> locoStatus = plan.getLocomotives().stream()
                .collect(Collectors.groupingBy(ReconcileItem::getStatus, Collectors.counting()));
        assertEquals(MATCHED_ENGINES, locoStatus.getOrDefault(ReconcileItem.Status.MATCH, 0L).intValue(),
                locoStatus::toString);

        createEverything(plan.getCars());
        createEverything(plan.getLocomotives());
        Reconciler.Result result = reconciler.apply(plan, quiet());
        assertTrue(result.isComplete(), () -> "failures: " + describe(result.getFailures()));
        assertTrue(result.getFailures().isEmpty(), () -> describe(result.getFailures()));

        int expectedCars = CARS - 1 + 5; // all JMRI cars but the held one, plus the RailOps-only ones
        assertEquals(expectedCars, railOpsCars().size(), "RailOps has each car once");
        assertNoDuplicates(railOpsCars().stream().map(c -> c.railroad.id + "/" + c.roadNumber));
        assertNoDuplicates(railOpsLocomotives().stream().map(l -> l.railroad.id + "/" + l.roadNumber));
        assertEquals(CARS + 5, ownCars().size(), "JMRI gained the RailOps-only cars");
        assertNoDuplicates(ownCars().stream().map(Car::getId));
        assertEquals(ENGINES + 2, ownEngines().size(), "JMRI gained the RailOps-only locomotives");
        assertEquals(expectedCars, client.getAllLinks(installationId(), EntityType.CAR).size());
        assertEquals(ENGINES + 2, client.getAllLinks(installationId(), EntityType.LOCOMOTIVE).size());
        assertEquals(railOpsLocosBefore + ENGINES - MATCHED_ENGINES, railOpsLocomotives().size());

        SyncEngine.Result first = engine(client).run();
        assertEquals(0, first.getFailed(), first::summary);
        pass(2);
    }

    private void item3UnmappedType() throws Exception {
        // a linked car whose JMRI type has no RailOps match is held; the rest still sync
        Car held = cars.get(0);
        Car other = cars.get(1);
        ThreadingUtil.runOnGUI(() -> {
            held.setTypeName(LATER_UNMAPPED_TYPE);
            other.setLength("57");
        });
        SyncEngine.Result r = engine(client).run();
        assertEquals(1, r.getHeld(), r::summary);
        assertEquals(57, getCar(railOpsId(other)).path("length").asInt(), "the rest sync");
        assertNotNull(tracked(held).getProblem(), "the reason is shown");

        map(EntityType.CAR_TYPE, LATER_UNMAPPED_TYPE, "Boxcar");
        r = engine(client).run();
        assertEquals(0, r.getHeld(), r::summary);
        assertEquals(lookupIds.get("Boxcar"), getCar(railOpsId(held)).path("carType").path("id").asText(),
                "released on the next run");

        // the car held at reconcile is offered again once its type is mapped
        map(EntityType.CAR_TYPE, UNMAPPED_TYPE, "Maintenance of Way");
        Reconciler reconciler = new Reconciler(client, roster, store, false);
        Reconciler.Plan plan = reconciler.load();
        createEverything(plan.getCars());
        Reconciler.Result result = reconciler.apply(plan, quiet());
        assertTrue(result.getFailures().isEmpty(), () -> describe(result.getFailures()));
        assertEquals(1, result.getCreatedInRailOps());
        assertNotNull(railOpsId(cars.get(CARS - 1)));
        pass(3);
    }

    private void item4FieldChanges() throws Exception {
        Car colored = cars.get(2);
        Car lengthened = cars.get(3);
        Car typed = cars.get(4);
        String coloredId = railOpsId(colored);
        String typedId = railOpsId(typed);

        updateCar(coloredId, b -> b.put("color", "Green"));
        ThreadingUtil.runOnGUI(() -> lengthened.setLength("61"));
        ThreadingUtil.runOnGUI(() -> typed.setTypeName("Covered Hopper"));
        updateCar(typedId, b -> b.put("carTypeId", lookupIds.get("Stock Car")));
        SyncEngine.Result r = engine(client).run();

        assertEquals("Green", colored.getColorName(), "RailOps edit reaches JMRI in one run");
        assertEquals(61, getCar(railOpsId(lengthened)).path("length").asInt(), "JMRI edit reaches RailOps");
        assertEquals("Stock Car", typed.getTypeName(), "RailOps wins the type");
        assertEquals(lookupIds.get("Stock Car"), getCar(typedId).path("carType").path("id").asText());
        assertTrue(r.getConflicts() >= 1, r::summary);
        assertTrue(store.getState().getConflicts().stream().anyMatch(c -> typedId.equals(c.getEntityId())
                && "type".equals(c.getFieldName())), "the conflict is in the Sync window's list");
        List<SyncModels.Conflict> server = new ArrayList<>();
        for (int page = 1;; page++) {
            var p = client.getConflicts(null, page, RailOpsClient.MAX_PAGE_SIZE);
            server.addAll(p.getItems());
            if (!p.hasNext(page, RailOpsClient.MAX_PAGE_SIZE)) {
                break;
            }
        }
        assertTrue(server.stream().anyMatch(c -> installationId().equals(c.installationId)
                && typedId.equals(c.entityId)), "the conflict is in GET /api/sync/conflicts");
        pass(4);
    }

    private void item5Renumbers() throws Exception {
        // while running: the tracker follows the renumber
        Car running = cars.get(5);
        String runningId = railOpsId(running);
        String newNumber = running.getNumber() + "x";
        ThreadingUtil.runOnGUI(() -> running.setNumber(newNumber));
        JUnitUtil.waitFor(() -> running.getId().equals(trackedOrNull(runningId).getExternalId()), "tracker follows");
        int before = railOpsCars().size();
        SyncEngine.Result r = engine(client).run();
        assertEquals(0, r.getFailed(), r::summary);
        assertEquals(newNumber, getCar(runningId).path("roadNumber").asText(), "same RailOps car, new number");
        assertEquals(before, railOpsCars().size(), "no new car");
        assertEquals(running.getId(), link(EntityType.CAR, runningId).externalId, "link repointed");

        // while closed: seen at the next start, paired by fingerprint in the reconcile window. This
        // car took RailOps values at the match and again in item 4, so its link's fingerprint must
        // have followed both.
        Car closed = cars.get(2);
        String closedId = railOpsId(closed);
        String closedNumber = closed.getNumber() + "y";
        tracker.dispose();
        ThreadingUtil.runOnGUI(() -> closed.setNumber(closedNumber));
        tracker = newTracker();
        r = engine(client).run();
        assertEquals(1, r.getMissingInJmri(), r::summary);
        Reconciler reconciler = new Reconciler(client, roster, store, false);
        Reconciler.Plan plan = reconciler.load();
        ReconcileItem<Car, RosterModels.Car, SyncRequests.CarUpsertRow> offered = plan.getCars().stream()
                .filter(i -> i.getJmri() == closed).findFirst().orElseThrow();
        assertEquals(ReconcileItem.Status.MATCH, offered.getStatus());
        assertFalse(offered.getNotes().isEmpty(), "noted as a renumber");
        assertEquals(closedId, offered.getApi().id, "paired with the car it was");
        Reconciler.Result result = reconciler.apply(plan, quiet());
        assertTrue(result.getFailures().isEmpty(), () -> describe(result.getFailures()));
        r = engine(client).run();
        assertEquals(closedNumber, getCar(closedId).path("roadNumber").asText());
        assertEquals(before, railOpsCars().size(), "no new car");
        pass(5);
    }

    private void item6Deletes() throws Exception {
        Car goneInRailOps = cars.get(7);
        String goneId = railOpsId(goneInRailOps);
        delete("api/cars/" + goneId);
        SyncEngine.Result r = engine(client).run();
        assertEquals(1, r.getDeletedInRailOps(), r::summary);
        assertTrue(trackedOrNull(goneId).isDeletedInRailOps(), "JMRI asks");
        assertNotNull(roster.findCarById(goneInRailOps.getId()), "nothing deleted before the user chooses");
        engine(client).settleDeleted(EntityType.CAR, goneId, false);
        assertNotNull(roster.findCarById(goneInRailOps.getId()), "Unlink keeps the JMRI car");
        assertNull(trackedOrNull(goneId));
        assertNull(linkOrNull(EntityType.CAR, goneId));

        Car goneInJmri = cars.get(8);
        String keptId = railOpsId(goneInJmri);
        roster.deleteCar(goneInJmri);
        JUnitUtil.waitFor(() -> trackedOrNull(keptId).isRemovedInJmri(), "the delete is seen");
        r = engine(client).run();
        assertEquals(1, r.getUnlinked(), r::summary);
        assertEquals(keptId, getCar(keptId).path("id").asText(), "RailOps still has the car");
        assertNull(linkOrNull(EntityType.CAR, keptId), "the link is gone");
        cars.remove(goneInJmri);
        pass(6);
    }

    private void item7LostResponse() throws Exception {
        List<Car> edited = List.of(cars.get(9), cars.get(10), cars.get(11));
        ThreadingUtil.runOnGUI(() -> edited.forEach(c -> c.setLength("66")));
        int before = railOpsCars().size();

        RailOpsClient dropping = new LiveClient() {
            @Override
            public SyncModels.UpsertResult<RosterModels.Car> upsertCars(String installationId,
                    List<SyncRequests.CarUpsertRow> rows) throws ApiException, InterruptedException {
                super.upsertCars(installationId, rows);
                throw new ApiUnavailableException("connection lost after the server applied the rows", 0, null, null);
            }
        };
        assertThrows(ApiUnavailableException.class, () -> engine(dropping).run());

        List<SyncModels.UpsertRowResult<RosterModels.Car>> resent = new CopyOnWriteArrayList<>();
        RailOpsClient recording = new LiveClient() {
            @Override
            public SyncModels.UpsertResult<RosterModels.Car> upsertCars(String installationId,
                    List<SyncRequests.CarUpsertRow> rows) throws ApiException, InterruptedException {
                SyncModels.UpsertResult<RosterModels.Car> result = super.upsertCars(installationId, rows);
                resent.addAll(result.rows);
                return result;
            }
        };
        SyncEngine.Result r = engine(recording).run();
        assertEquals(0, r.getFailed(), r::summary);
        Set<String> ids = new HashSet<>();
        for (Car c : edited) {
            ids.add(railOpsId(c));
        }
        List<RowOutcome> outcomes = resent.stream().filter(x -> ids.contains(x.id)).map(x -> x.outcome)
                .collect(Collectors.toList());
        assertEquals(3, outcomes.size(), "the three rows are retried");
        assertTrue(outcomes.stream().allMatch(o -> o == RowOutcome.UNCHANGED), outcomes::toString);
        assertEquals(before, railOpsCars().size(), "no duplicates");
        pass(7);
    }

    private void item8JmriOnlyFieldsUntouched() {
        List<String> changed = new ArrayList<>();
        jmriOnlyFields.forEach((rs, was) -> {
            if (!was.equals(jmriOnly(rs))) {
                changed.add(rs.getId() + ": " + was + " -> " + jmriOnly(rs));
            }
        });
        assertTrue(changed.isEmpty(), changed::toString);
        pass(8);
    }

    /**
     * A second profile with its own state file, roster and key for another account. Uses only
     * cars it creates (road numbers starting with {@code B} and this run's prefix); the other
     * account's existing roster is skipped at reconcile and never written.
     */
    private void item10TwoProfiles() throws Exception {
        String keyFile = setting("RAILOPS_LIVE_KEY_FILE_2");
        if (keyFile == null || keyFile.isBlank()) {
            log.info("RailOps live verification item 10 skipped: no RAILOPS_LIVE_KEY_FILE_2");
            return;
        }
        String keyB = Files.readString(Path.of(keyFile), StandardCharsets.UTF_8).trim();
        assertNotEquals(_key, keyB, "item 10 needs a key for a different account");
        Path dirB = Files.createTempDirectory("railops-live-b");
        SyncStateStore storeB = new SyncStateStore() {
            @Override
            public Path getFilePath() {
                return dirB.resolve("sync-state.json");
            }
        };
        OperationsRoster rosterB = new OperationsRoster(new CarManager(), new EngineManager());
        RailOpsClient clientB = new RailOpsClient(_url, keyB, Duration.ofSeconds(10), Duration.ofSeconds(60));
        String prefixB = "B" + _prefix;
        String installB = storeB.getState().getInstallationId();
        try {
            assertNotEquals(installationId(), installB, "each profile has its own installation ID");
            assertNotEquals(client.handshake().accountName, clientB.handshake().accountName, "two accounts");
            String aStateBefore = Files.readString(store.getFilePath(), StandardCharsets.UTF_8);

            List<Car> carsB = new ArrayList<>();
            for (int i = 1; i <= 3; i++) {
                Car c = rosterB.createCar("ATSF", prefixB + "-" + i);
                c.setTypeName("Boxcar");
                c.setLength("40");
                c.setColorName("Red");
                carsB.add(c);
            }
            Map<String, String> idsB = new HashMap<>();
            for (RosterModels.Railroad r : clientB.getAllRailroads()) {
                idsB.put(r.reportingMark, r.id);
            }
            for (RosterModels.CarType t : clientB.getAllCarTypes()) {
                idsB.put(t.name, t.id);
            }
            Assumptions.assumeTrue(idsB.containsKey("ATSF") && idsB.containsKey("Boxcar"),
                    "the second account needs ATSF and Boxcar");
            LookupMapper mapper = LookupMapper.fetch(clientB, installB, rosterB.lookupUsage());
            List<LookupMappingService.Change> changes = new ArrayList<>();
            changes.add(LookupMappingService.Change.map(row(mapper, EntityType.RAILROAD, "ATSF"), idsB.get("ATSF")));
            changes.add(LookupMappingService.Change.map(row(mapper, EntityType.CAR_TYPE, "Boxcar"),
                    idsB.get("Boxcar")));
            assertTrue(new LookupMappingService(LookupMappingService.Api.of(clientB), modelInfo(rosterB))
                    .apply(installB, changes).isEmpty());

            Reconciler reconcilerB = new Reconciler(clientB, rosterB, storeB, false);
            Reconciler.Plan plan = reconcilerB.load();
            for (ReconcileItem<Car, RosterModels.Car, SyncRequests.CarUpsertRow> item : plan.getCars()) {
                if (item.getStatus() == ReconcileItem.Status.JMRI_ONLY) {
                    item.setAction(ReconcileItem.Action.CREATE_IN_RAILOPS);
                } else if (item.getStatus() == ReconcileItem.Status.MATCH) {
                    item.setAction(ReconcileItem.Action.SKIP); // never link the account's own roster
                }
            }
            Reconciler.Result created = reconcilerB.apply(plan, quiet());
            assertEquals(3, created.getCreatedInRailOps(), () -> describe(created.getFailures()));
            assertEquals(0, created.getLinked());
            assertEquals(0, created.getCreatedInJmri());
            assertEquals(3, rosterB.getCars().size(), "profile B's roster is only its own cars");

            assertEquals(3, clientB.getAllCars().stream().filter(c -> c.roadNumber.startsWith(prefixB)).count());
            assertEquals(0, client.getAllCars().stream().filter(c -> c.roadNumber.startsWith(prefixB)).count(),
                    "nothing reached the first account");
            assertTrue(client.getAllLinks(installB, null).isEmpty(), "the first account sees none of B's links");
            assertTrue(client.getAllLinks(installationId(), null).stream()
                    .noneMatch(l -> l.externalId != null && l.externalId.contains(prefixB)));
            assertEquals(aStateBefore, Files.readString(store.getFilePath(), StandardCharsets.UTF_8),
                    "profile A's state is untouched");

            // an edit in the second account reaches profile B only
            String railOpsB = storeB.getState().getCars().entrySet().stream()
                    .filter(e -> carsB.get(0).getId().equals(e.getValue().getExternalId()))
                    .map(Map.Entry::getKey).findFirst().orElseThrow();
            JsonNode car = send(keyB, "GET", "api/cars/" + railOpsB, null);
            ObjectNode body = _json.createObjectNode();
            body.put("carTypeId", car.path("carType").path("id").asText());
            body.put("length", car.path("length").asInt());
            body.put("color", "Purple");
            send(keyB, "PUT", "api/cars/" + railOpsB, body);

            SyncEngine.Result a = engine(client).run();
            assertEquals(0, a.getChanges(), a::summary);
            assertTrue(ownCars().stream().noneMatch(c -> "Purple".equals(c.getColorName())));
            SyncEngine.Result b = new SyncEngine(clientB, rosterB, storeB, false, null).run();
            assertEquals(1, b.getUpdatedInJmri(), b::summary);
            assertEquals("Purple", carsB.get(0).getColorName());
            pass(10);
        } finally {
            try {
                for (RosterModels.Car c : clientB.getAllCars()) {
                    if (c.roadNumber.startsWith(prefixB)) {
                        send(keyB, "DELETE", "api/cars/" + c.id, null);
                    }
                }
                for (SyncModels.Link l : clientB.getAllLinks(installB, null)) {
                    clientB.deleteLink(l.id);
                }
            } catch (Exception | AssertionError e) {
                log.error("Could not clean up live run {} in the second account: {}", prefixB, e.getMessage());
            }
            Files.deleteIfExists(storeB.getFilePath());
            Files.deleteIfExists(dirB);
        }
    }

    private static LookupMapper.Row row(LookupMapper mapper, EntityType type, String jmriValue) {
        return mapper.getRows(type).stream().filter(x -> jmriValue.equals(x.getJmriValue())).findFirst()
                .orElseThrow();
    }

    // ---- seeding ----

    private void seed() throws Exception {
        for (RosterModels.Railroad r : client.getAllRailroads()) {
            lookupIds.put(r.reportingMark, r.id);
        }
        for (RosterModels.CarType t : client.getAllCarTypes()) {
            lookupIds.put(t.name, t.id);
        }
        for (RosterModels.LocomotiveModel m : client.getAllLocomotiveModels()) {
            lookupIds.put(m.name, m.id);
        }
        for (String needed : List.of("ATSF", "UP", "Boxcar", "Tank Car", "Covered Hopper", "Stock Car",
                "Maintenance of Way", MODEL)) {
            Assumptions.assumeTrue(lookupIds.containsKey(needed), "the account needs the lookup " + needed);
        }

        EngineModels models = InstanceManager.getDefault(EngineModels.class);
        models.addName(MODEL);
        models.setModelHorsepower(MODEL, "3000");
        models.setModelLength(MODEL, "68");
        models.setModelType(MODEL, "Diesel");

        for (int i = 1; i <= CARS; i++) {
            Car c = roster.createCar(road(i), number("C", i));
            c.setTypeName(i == CARS ? UNMAPPED_TYPE : TYPES[i % TYPES.length]);
            c.setLength(Integer.toString(40 + i % 10));
            c.setColorName("Red");
            c.setOwnerName("Live Owner " + i % 3);
            c.setWeight("1." + i % 10);
            c.setWeightTons(Integer.toString(20 + i));
            c.setFred(i % 5 == 0);
            c.setCarHazardous(i % 7 == 0);
            c.setUtility(i % 11 == 0);
            c.setPassenger(i % 13 == 0);
            cars.add(c);
        }
        for (int i = 1; i <= ENGINES; i++) {
            Engine e = roster.createEngine("UP", number("E", i));
            e.setModel(MODEL);
            e.setOwnerName("Live Owner " + i % 2);
            e.setWeightTons("120"); // JMRI keeps it on the model, shared by every engine here
            engines.add(e);
        }

        cars.forEach(c -> jmriOnlyFields.put(c, jmriOnly(c)));
        engines.forEach(e -> jmriOnlyFields.put(e, jmriOnly(e)));

        for (int i = 1; i <= MATCHED_CARS; i++) {
            createRailOpsCar(road(i), number("C", i), TYPES[i % TYPES.length], i % 4 == 0 ? "Blue" : "Red");
        }
        for (int i = 1; i <= 5; i++) {
            createRailOpsCar("ATSF", number("RC", i), "Boxcar", "Yellow");
        }
        for (int i = 1; i <= MATCHED_ENGINES; i++) {
            createRailOpsLocomotive(number("E", i));
        }
        for (int i = 1; i <= 2; i++) {
            createRailOpsLocomotive(number("RE", i));
        }
        tracker = newTracker();
    }

    private void mapLookups() throws Exception {
        LookupMapper mapper = LookupMapper.fetch(client, installationId(), roster.lookupUsage());
        List<LookupMappingService.Change> changes = new ArrayList<>();
        for (EntityType type : LookupMapper.TYPES) {
            for (LookupMapper.Row row : mapper.getRows(type)) {
                if (row.getMapped() == null && row.getProposed() != null) {
                    changes.add(LookupMappingService.Change.map(row, row.getProposed().getId()));
                }
            }
        }
        applyMapping(changes);
        LookupMapper after = LookupMapper.fetch(client, installationId(), roster.lookupUsage());
        assertEquals(1, after.countUnmapped(EntityType.CAR_TYPE), "only the test type is left unmapped");
        assertEquals(0, after.countUnmapped(EntityType.RAILROAD));
        assertEquals(0, after.countUnmapped(EntityType.LOCOMOTIVE_MODEL));
    }

    private void map(EntityType type, String jmriValue, String railOpsName) throws Exception {
        LookupMapper mapper = LookupMapper.fetch(client, installationId(), roster.lookupUsage());
        LookupMapper.Row row = mapper.getRows(type).stream().filter(x -> jmriValue.equals(x.getJmriValue()))
                .findFirst().orElseThrow();
        applyMapping(List.of(LookupMappingService.Change.map(row, lookupIds.get(railOpsName))));
    }

    private void applyMapping(List<LookupMappingService.Change> changes) throws Exception {
        LookupMappingService service = new LookupMappingService(LookupMappingService.Api.of(client),
                modelInfo(roster));
        List<LookupMappingService.Failure> failures = service.apply(installationId(), changes);
        assertTrue(failures.isEmpty(), () -> failures.stream().map(LookupMappingService.Failure::getMessage)
                .collect(Collectors.joining("; ")));
    }

    private static LookupMappingService.ModelInfo modelInfo(OperationsRoster r) {
        return new LookupMappingService.ModelInfo() {
            @Override
            public String type(String model) {
                return r.getModelType(model);
            }

            @Override
            public String horsepower(String model) {
                return r.getModelHorsepower(model);
            }
        };
    }

    private static <J extends RollingStock, A, U extends SyncRequests.UpsertRow> void createEverything(
            List<ReconcileItem<J, A, U>> items) {
        for (ReconcileItem<J, A, U> item : items) {
            if (item.getStatus() == ReconcileItem.Status.JMRI_ONLY) {
                item.setAction(ReconcileItem.Action.CREATE_IN_RAILOPS);
            } else if (item.getStatus() == ReconcileItem.Status.RAILOPS_ONLY) {
                item.setAction(ReconcileItem.Action.CREATE_IN_JMRI);
            }
        }
    }

    private String road(int i) {
        return i % 2 == 0 ? "UP" : "ATSF";
    }

    private String number(String kind, int i) {
        return kind + _prefix + "-" + i;
    }

    private static String jmriOnly(RollingStock rs) {
        StringBuilder sb = new StringBuilder(rs.getOwnerName()).append('|').append(rs.getWeightTons());
        if (rs instanceof Car) {
            Car c = (Car) rs;
            sb.append('|').append(c.getWeight()).append('|').append(c.hasFred()).append(c.isCarHazardous())
                    .append(c.isUtility()).append(c.isPassenger()).append(c.isCaboose());
        }
        return sb.toString();
    }

    // ---- RailOps ----

    private void createRailOpsCar(String mark, String roadNumber, String type, String color) throws Exception {
        ObjectNode b = _json.createObjectNode();
        b.put("railroadId", lookupIds.get(mark));
        b.put("roadNumber", roadNumber);
        b.put("carTypeId", lookupIds.get(type));
        b.put("length", 40);
        b.put("color", color);
        send("POST", "api/cars", b);
    }

    private void createRailOpsLocomotive(String roadNumber) throws Exception {
        ObjectNode b = _json.createObjectNode();
        b.put("railroadId", lookupIds.get("UP"));
        b.put("roadNumber", roadNumber);
        b.put("modelId", lookupIds.get(MODEL));
        send("POST", "api/locomotives", b);
    }

    private interface Edit {
        void apply(ObjectNode body);
    }

    private void updateCar(String id, Edit edit) throws Exception {
        JsonNode car = getCar(id);
        ObjectNode b = _json.createObjectNode();
        b.put("carTypeId", car.path("carType").path("id").asText(null));
        b.put("manufacturerId", car.path("manufacturer").path("id").asText(null));
        for (String f : List.of("capacity", "length", "emptyWeight", "loadedWeight", "color", "buildDate",
                "rebuildDate", "acquiredOn", "purchasePrice", "notes")) {
            b.set(f, car.get(f));
        }
        edit.apply(b);
        send("PUT", "api/cars/" + id, b);
    }

    private JsonNode getCar(String id) throws Exception {
        return get("api/cars/" + id);
    }

    private List<RosterModels.Car> railOpsCars() throws Exception {
        return client.getAllCars().stream().filter(c -> c.roadNumber.contains(_prefix)).collect(Collectors.toList());
    }

    private List<RosterModels.Locomotive> railOpsLocomotives() throws Exception {
        return client.getAllLocomotives().stream().filter(l -> l.roadNumber.contains(_prefix))
                .collect(Collectors.toList());
    }

    private SyncModels.Link link(EntityType type, String entityId) throws Exception {
        SyncModels.Link l = linkOrNull(type, entityId);
        assertNotNull(l, "link for " + entityId);
        return l;
    }

    private SyncModels.Link linkOrNull(EntityType type, String entityId) throws Exception {
        return client.getAllLinks(installationId(), type).stream().filter(l -> entityId.equals(l.entityId))
                .findFirst().orElse(null);
    }

    private JsonNode get(String path) throws Exception {
        return send("GET", path, null);
    }

    private void delete(String path) throws Exception {
        send("DELETE", path, null);
    }

    private JsonNode send(String method, String path, Object body) throws Exception {
        return send(_key, method, path, body);
    }

    private JsonNode send(String key, String method, String path, Object body) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(_url + path))
                .timeout(Duration.ofSeconds(30))
                .header("X-Api-Key", key)
                .header("Accept", "application/json");
        if (body == null) {
            b.method(method, HttpRequest.BodyPublishers.noBody());
        } else {
            b.header("Content-Type", "application/json")
                    .method(method, HttpRequest.BodyPublishers.ofString(_json.writeValueAsString(body)));
        }
        HttpResponse<String> r = _http.send(b.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        assertTrue(r.statusCode() / 100 == 2, () -> method + " " + path + " returned " + r.statusCode() + ": " + r.body());
        return r.body().isBlank() ? _json.createObjectNode() : _json.readTree(r.body());
    }

    // ---- JMRI and state ----

    private SyncEngine engine(RailOpsClient c) {
        return new SyncEngine(c, roster, store, false, tracker);
    }

    private ChangeTracker newTracker() {
        ChangeTracker t = new ChangeTracker(InstanceManager.getDefault(CarManager.class),
                InstanceManager.getDefault(EngineManager.class), store);
        t.start();
        return t;
    }

    private String installationId() {
        try {
            return store.getState().getInstallationId();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private String railOpsId(Car c) throws IOException {
        for (Map.Entry<String, TrackedItem> e : store.getState().getCars().entrySet()) {
            if (c.getId().equals(e.getValue().getExternalId())) {
                return e.getKey();
            }
        }
        fail("not linked: " + c.getId());
        return null;
    }

    private TrackedItem tracked(Car c) throws IOException {
        return store.getState().getCars().get(railOpsId(c));
    }

    private TrackedItem trackedOrNull(String railOpsId) {
        try {
            return store.getState().getCars().get(railOpsId);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private List<Car> ownCars() {
        return roster.getCars().stream().filter(c -> c.getNumber().contains(_prefix)).collect(Collectors.toList());
    }

    private List<Engine> ownEngines() {
        return roster.getEngines().stream().filter(e -> e.getNumber().contains(_prefix)).collect(Collectors.toList());
    }

    private static void assertNoDuplicates(java.util.stream.Stream<String> keys) {
        Set<String> seen = new HashSet<>();
        List<String> dupes = keys.filter(k -> !seen.add(k)).collect(Collectors.toList());
        assertTrue(dupes.isEmpty(), () -> "duplicates: " + dupes);
    }

    private static String describe(List<Reconciler.Failure> failures) {
        return failures.stream().map(f -> f.getLabel() + ": " + f.getMessage()).collect(Collectors.joining("; "));
    }

    private static Reconciler.Progress quiet() {
        return new Reconciler.Progress() {
            @Override
            public void progress(EntityType type, int done, int total) {
            }

            @Override
            public boolean isCancelled() {
                return false;
            }
        };
    }

    private void pass(int item) {
        _passed.add("item " + item);
        log.info("RailOps live verification item {} passed", item);
    }

    private void cleanUp() {
        if (_key == null || Boolean.parseBoolean(setting("RAILOPS_LIVE_KEEP"))) {
            return;
        }
        try {
            if (tracker != null) {
                tracker.dispose();
            }
            for (RosterModels.Car c : railOpsCars()) {
                delete("api/cars/" + c.id);
            }
            for (RosterModels.Locomotive l : railOpsLocomotives()) {
                delete("api/locomotives/" + l.id);
            }
            for (SyncModels.Link l : client.getAllLinks(installationId(), null)) {
                client.deleteLink(l.id);
            }
        } catch (Exception | AssertionError e) {
            log.error("Could not clean up live run {}: {}", _prefix, e.getMessage());
        }
    }

    // ---- setup ----

    /** A client for the live API, for overriding single calls. */
    private class LiveClient extends RailOpsClient {
        LiveClient() {
            super(_url, _key, Duration.ofSeconds(10), Duration.ofSeconds(60));
        }
    }

    private static String setting(String env) {
        String v = System.getProperty(env.toLowerCase(java.util.Locale.ROOT).replace('_', '.'));
        return v != null ? v : System.getenv(env);
    }

    @BeforeEach
    @Override
    public void setUp() {
        super.setUp();
        String keyFile = setting("RAILOPS_LIVE_KEY_FILE");
        Assumptions.assumeTrue(keyFile != null && !keyFile.isBlank(), "no RAILOPS_LIVE_KEY_FILE; live test skipped");
        try {
            _key = Files.readString(Path.of(keyFile), StandardCharsets.UTF_8).trim();
        } catch (IOException e) {
            throw new IllegalStateException("Cannot read RAILOPS_LIVE_KEY_FILE", e);
        }
        String url = setting("RAILOPS_LIVE_URL");
        _url = url == null || url.isBlank() ? DEFAULT_URL : url.endsWith("/") ? url : url + "/";
        _prefix = Long.toString(System.currentTimeMillis() / 1000 % 1_000_000);
        roster = new OperationsRoster();
        store = new SyncStateStore();
        client = new LiveClient();
    }

    @AfterEach
    @Override
    public void tearDown() {
        if (tracker != null) {
            tracker.dispose();
        }
        super.tearDown();
    }

    private static final Logger log = LoggerFactory.getLogger(LiveSyncTest.class);
}
