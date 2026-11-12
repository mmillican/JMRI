package jmri.jmrit.railops.api;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import jmri.jmrit.railops.api.model.ChangeKind;
import jmri.jmrit.railops.api.model.EntityType;
import jmri.jmrit.railops.api.model.RosterModels;
import jmri.jmrit.railops.api.model.RowOutcome;
import jmri.jmrit.railops.api.model.SyncModels;
import jmri.jmrit.railops.api.model.SyncRequests;
import jmri.util.JUnitUtil;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

public class RailOpsClientTest {

    /** A canned response, optionally delayed. */
    private static final class Canned {
        final int status;
        final String body;
        final Map<String, String> headers;
        final long delayMillis;

        Canned(int status, String body, Map<String, String> headers, long delayMillis) {
            this.status = status;
            this.body = body;
            this.headers = headers;
            this.delayMillis = delayMillis;
        }
    }

    /** What the server saw. */
    private static final class Seen {
        final String method;
        final String pathAndQuery;
        final String apiKey;
        final String userAgent;
        final String accountId;
        final String body;

        Seen(HttpExchange ex, String body) {
            method = ex.getRequestMethod();
            pathAndQuery = ex.getRequestURI().toString();
            apiKey = ex.getRequestHeaders().getFirst("X-Api-Key");
            userAgent = ex.getRequestHeaders().getFirst("User-Agent");
            accountId = ex.getRequestHeaders().getFirst("X-Account-Id");
            this.body = body;
        }
    }

    private HttpServer server;
    private final Deque<Canned> responses = new ArrayDeque<>();
    private final List<Seen> seen = new CopyOnWriteArrayList<>();
    private RailOpsClient client;

    private void respond(int status, String body) {
        responses.add(new Canned(status, body, Map.of(), 0));
    }

    private void respond(int status, String body, Map<String, String> headers) {
        responses.add(new Canned(status, body, headers, 0));
    }

    @Test
    public void handshakeSendsKeyAndParses() throws Exception {
        respond(200, "{\"protocolVersion\":1,\"minSupportedProtocolVersion\":1,\"compatible\":true,"
                + "\"enabledScopes\":[\"roster\"],\"accountName\":\"Mill Valley\",\"headSequence\":42,\"newField\":1}");

        SyncModels.Handshake h = client.handshake();

        assertTrue(h.compatible);
        assertEquals("Mill Valley", h.accountName);
        assertEquals(42L, h.headSequence);
        assertEquals(List.of("roster"), h.enabledScopes);
        Seen s = seen.get(0);
        assertEquals("GET", s.method);
        assertEquals("/api/sync/handshake?protocolVersion=1", s.pathAndQuery);
        assertEquals("test-key", s.apiKey);
        assertNull(s.accountId, "the key carries the account");
        assertTrue(s.userAgent.startsWith("RailOps-Sync-JMRI/"), s.userAgent);
    }

    @Test
    public void unauthorizedAndForbiddenAreAuthFailures() {
        respond(401, "");
        respond(403, "");

        ApiAuthException e1 = assertThrows(ApiAuthException.class, () -> client.handshake());
        ApiAuthException e2 = assertThrows(ApiAuthException.class, () -> client.handshake());

        assertEquals(401, e1.getStatus());
        assertEquals(403, e2.getStatus());
        assertFalse(e1.isRetryable());
    }

    @Test
    public void goneIsCursorExpired() {
        respond(410, "{\"title\":\"Cursor expired\",\"detail\":\"Full resync required\",\"status\":410}");

        CursorExpiredException e = assertThrows(CursorExpiredException.class,
                () -> client.getChanges(5, EnumSet.noneOf(EntityType.class), 500));

        assertTrue(e.getMessage().contains("Cursor expired: Full resync required"), e.getMessage());
    }

    @Test
    public void changesQueryAndParse() throws Exception {
        respond(200, "{\"changes\":[{\"sequence\":7,\"entityType\":\"Car\",\"entityId\":\"c1\","
                + "\"changeKind\":\"Deleted\",\"occurredUtc\":\"2026-11-12T00:00:00Z\"},"
                + "{\"sequence\":8,\"entityType\":\"Track\",\"entityId\":\"t1\",\"changeKind\":\"Moved\"}],"
                + "\"nextCursor\":8,\"hasMore\":true,\"headSequence\":20}");

        SyncModels.ChangesPage page = client.getChanges(6,
                EnumSet.of(EntityType.CAR, EntityType.CAR_TYPE), 5000);

        assertEquals("/api/sync/changes?since=6&types=Car%2CCarType&limit=1000", seen.get(0).pathAndQuery);
        assertEquals(ChangeKind.DELETED, page.changes.get(0).changeKind);
        assertEquals(EntityType.CAR, page.changes.get(0).entityType);
        assertEquals(EntityType.UNKNOWN, page.changes.get(1).entityType, "unknown values do not break parsing");
        assertEquals(ChangeKind.UNKNOWN, page.changes.get(1).changeKind);
        assertTrue(page.hasMore);
        assertEquals(8L, page.nextCursor);
    }

    @Test
    public void conflictIsRetriedOnceThenSucceeds() throws Exception {
        respond(409, "{\"title\":\"Conflict\"}");
        respond(200, "{\"rows\":[{\"clientRowId\":\"r1\",\"outcome\":\"Unchanged\",\"id\":\"c1\","
                + "\"item\":{\"id\":\"c1\",\"roadNumber\":\"1234\",\"railroad\":{\"id\":\"rr\",\"reportingMark\":\"MVL\"}}}]}");

        SyncModels.UpsertResult<RosterModels.Car> result = client.upsertCars("inst", List.of(carRow()));

        assertEquals(2, seen.size());
        assertEquals(seen.get(0).body, seen.get(1).body, "same body resent");
        assertEquals(RowOutcome.UNCHANGED, result.rows.get(0).outcome);
        assertEquals("MVL", result.rows.get(0).item.railroad.reportingMark);
    }

    @Test
    public void secondConflictIsThrown() {
        respond(409, "{\"title\":\"Conflict\"}");
        respond(409, "{\"title\":\"Conflict\"}");

        ApiConflictException e = assertThrows(ApiConflictException.class,
                () -> client.upsertCars("inst", List.of(carRow())));

        assertTrue(e.isRetryable());
        assertEquals(2, seen.size());
    }

    @Test
    public void fetchIsNotRetriedOnConflict() {
        respond(409, "");

        assertThrows(ApiConflictException.class, () -> client.fetchCars(List.of("c1")));
        assertEquals(1, seen.size());
    }

    @Test
    public void serverErrorsAndThrottlingAreRetryable() {
        respond(500, "boom");
        respond(503, "");
        respond(429, "");

        for (int i = 0; i < 3; i++) {
            ApiUnavailableException e = assertThrows(ApiUnavailableException.class, () -> client.handshake());
            assertTrue(e.isRetryable());
        }
    }

    @Test
    public void validationProblemIsDescribed() {
        respond(400, "{\"type\":\"ValidationFailure\",\"title\":\"Validation error\","
                + "\"detail\":\"One or more validation errors has occurred\",\"status\":400,"
                + "\"errors\":[{\"propertyName\":\"Items\",\"errorMessage\":\"Too many rows\"}]}");

        ApiException e = assertThrows(ApiException.class, () -> client.handshake());

        assertEquals(ApiException.class, e.getClass());
        assertEquals(400, e.getStatus());
        assertNotNull(e.getProblem());
        assertEquals(List.of("Items: Too many rows"), e.getProblem().errorMessages());
        assertTrue(e.getMessage().contains("(Items: Too many rows)"), e.getMessage());
    }

    @Test
    public void unreadableBodyIsReported() {
        respond(200, "<html>not json</html>");

        ApiException e = assertThrows(ApiException.class, () -> client.handshake());

        assertFalse(e.isRetryable());
    }

    @Test
    public void timeoutIsUnavailable() {
        responses.add(new Canned(200, "{}", Map.of(), 2000));
        RailOpsClient quick = new RailOpsClient(baseUrl(), "test-key", Duration.ofSeconds(2), Duration.ofMillis(200));

        assertThrows(ApiUnavailableException.class, quick::handshake);
    }

    @Test
    public void unreachableServerIsUnavailable() throws IOException {
        int port;
        try (ServerSocket s = new ServerSocket(0)) {
            port = s.getLocalPort();
        }
        RailOpsClient dead = new RailOpsClient("http://127.0.0.1:" + port + "/", "k",
                Duration.ofSeconds(2), Duration.ofSeconds(2));

        ApiUnavailableException e = assertThrows(ApiUnavailableException.class, dead::handshake);

        assertEquals(0, e.getStatus());
    }

    @Test
    public void linksPageThroughHeaders() throws Exception {
        respond(200, "[{\"id\":\"l1\",\"entityType\":\"Car\",\"entityId\":\"c1\",\"externalId\":\"MVL1\","
                + "\"isPrimary\":true}]", Map.of("X-Pagination-PageCount", "2", "X-Pagination-TotalCount", "2"));
        respond(200, "[{\"id\":\"l2\",\"entityType\":\"CarType\",\"entityId\":\"t1\",\"externalId\":\"Boxcar-40\","
                + "\"isPrimary\":false}]", Map.of("X-Pagination-PageCount", "2", "X-Pagination-TotalCount", "2"));

        List<SyncModels.Link> links = client.getAllLinks("inst-1", null);

        assertEquals(2, links.size());
        assertTrue(links.get(0).isPrimary);
        assertEquals(EntityType.CAR_TYPE, links.get(1).entityType);
        assertEquals("/api/sync/links?installationId=inst-1&page=1&pageSize=100", seen.get(0).pathAndQuery);
        assertEquals("/api/sync/links?installationId=inst-1&page=2&pageSize=100", seen.get(1).pathAndQuery);
    }

    @Test
    public void pagingWithoutHeadersStopsOnShortPage() throws Exception {
        StringBuilder full = new StringBuilder("[");
        for (int i = 0; i < RailOpsClient.MAX_PAGE_SIZE; i++) {
            full.append(i == 0 ? "" : ",").append("{\"id\":\"t").append(i).append("\",\"name\":\"T\"}");
        }
        respond(200, full.append("]").toString());
        respond(200, "[{\"id\":\"last\",\"name\":\"Boxcar\"}]");

        List<RosterModels.CarType> types = client.getAllCarTypes();

        assertEquals(RailOpsClient.MAX_PAGE_SIZE + 1, types.size());
        assertEquals(2, seen.size());
        assertEquals("/api/car-types?page=2&pageSize=100", seen.get(1).pathAndQuery);
    }

    @Test
    public void rosterListUsesPascalCaseParameters() throws Exception {
        respond(200, "[]");

        client.getAllCars();

        assertEquals("/api/cars?Page=1&PageSize=100", seen.get(0).pathAndQuery);
    }

    @Test
    public void deleteLinkSendsDelete() throws Exception {
        respond(204, "");

        client.deleteLink("abc");

        assertEquals("DELETE", seen.get(0).method);
        assertEquals("/api/sync/links/abc", seen.get(0).pathAndQuery);
    }

    @Test
    public void oversizedBatchIsRejectedBeforeSending() {
        List<SyncRequests.CarUpsertRow> rows = new ArrayList<>();
        for (int i = 0; i <= RailOpsClient.MAX_UPSERT_BATCH; i++) {
            rows.add(carRow());
        }

        assertThrows(IllegalArgumentException.class, () -> client.upsertCars("inst", rows));
        assertTrue(seen.isEmpty());
    }

    private static SyncRequests.CarUpsertRow carRow() {
        SyncRequests.CarUpsertRow row = new SyncRequests.CarUpsertRow();
        row.clientRowId = "r1";
        row.externalId = "MVL1234";
        row.railroadId = "rr";
        row.roadNumber = "1234";
        row.color = Patch.of("Red");
        return row;
    }

    private String baseUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    private void handle(HttpExchange ex) throws IOException {
        String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        seen.add(new Seen(ex, body));
        Canned c = responses.poll();
        if (c == null) {
            c = new Canned(599, "no canned response", Map.of(), 0);
        }
        if (c.delayMillis > 0) {
            try {
                Thread.sleep(c.delayMillis);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        c.headers.forEach((k, v) -> ex.getResponseHeaders().add(k, v));
        ex.getResponseHeaders().add("Content-Type", "application/json");
        byte[] bytes = c.body.getBytes(StandardCharsets.UTF_8);
        if (c.status == 204) {
            ex.sendResponseHeaders(204, -1);
        } else {
            ex.sendResponseHeaders(c.status, bytes.length == 0 ? -1 : bytes.length);
            if (bytes.length > 0) {
                try (OutputStream os = ex.getResponseBody()) {
                    os.write(bytes);
                }
            }
        }
        ex.close();
    }

    @BeforeEach
    public void setUp() throws IOException {
        JUnitUtil.setUp();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::handle);
        server.start();
        // no trailing slash, to check the client adds one
        client = new RailOpsClient(baseUrl(), "test-key", Duration.ofSeconds(5), Duration.ofSeconds(5));
    }

    @AfterEach
    public void tearDown() {
        server.stop(0);
        JUnitUtil.tearDown();
    }
}
