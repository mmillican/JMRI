package jmri.jmrit.railops.swing;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;

import jmri.util.JUnitUtil;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

public class ConnectionCheckTest {

    private static final String COMPATIBLE = "{\"protocolVersion\":1,\"minSupportedProtocolVersion\":1,"
            + "\"compatible\":true,\"enabledScopes\":[\"roster\"],\"accountName\":\"Mill Valley\",\"headSequence\":5}";

    private HttpServer server;
    private volatile int status = 200;
    private volatile String body = COMPATIBLE;
    private final AtomicReference<String> seenKey = new AtomicReference<>();
    private final AtomicReference<String> seenQuery = new AtomicReference<>();

    @Test
    public void connected() throws Exception {
        ConnectionCheck.Result r = ConnectionCheck.check(baseUrl(), "  the-key  ");

        assertEquals(ConnectionCheck.Status.OK, r.getStatus());
        assertTrue(r.getMessage().contains("Mill Valley"), r.getMessage());
        assertEquals("the-key", seenKey.get(), "key is trimmed");
        assertEquals("protocolVersion=1", seenQuery.get());
    }

    @Test
    public void incompatible() throws Exception {
        body = "{\"protocolVersion\":3,\"minSupportedProtocolVersion\":2,\"compatible\":false,"
                + "\"enabledScopes\":[],\"accountName\":\"Mill Valley\",\"headSequence\":5}";

        ConnectionCheck.Result r = ConnectionCheck.check(baseUrl(), "k");

        assertEquals(ConnectionCheck.Status.INCOMPATIBLE, r.getStatus());
        assertTrue(r.getMessage().contains("2 to 3"), r.getMessage());
    }

    @Test
    public void rosterScopeMissing() throws Exception {
        body = COMPATIBLE.replace("[\"roster\"]", "[]");

        assertEquals(ConnectionCheck.Status.NO_ROSTER_SCOPE, ConnectionCheck.check(baseUrl(), "k").getStatus());
    }

    @Test
    public void keyRejected() throws Exception {
        status = 401;
        body = "";

        assertEquals(ConnectionCheck.Status.KEY_REJECTED, ConnectionCheck.check(baseUrl(), "k").getStatus());
    }

    @Test
    public void serverDown() throws Exception {
        status = 503;
        body = "";

        ConnectionCheck.Result r = ConnectionCheck.check(baseUrl(), "k");

        assertEquals(ConnectionCheck.Status.UNREACHABLE, r.getStatus());
        assertTrue(r.getMessage().contains("503"), r.getMessage());
    }

    @Test
    public void wrongUrl() throws Exception {
        status = 404;
        body = "";

        assertEquals(ConnectionCheck.Status.NOT_FOUND, ConnectionCheck.check(baseUrl(), "k").getStatus());
    }

    @Test
    public void redirectMeansWrongUrl() throws Exception {
        status = 301;
        body = "";

        assertEquals(ConnectionCheck.Status.NOT_FOUND, ConnectionCheck.check(baseUrl(), "k").getStatus());
    }

    @Test
    public void otherErrorShowsProblemDetail() throws Exception {
        status = 400;
        body = "{\"title\":\"Bad request\",\"detail\":\"protocolVersion is required\"}";

        ConnectionCheck.Result r = ConnectionCheck.check(baseUrl(), "k");

        assertEquals(ConnectionCheck.Status.ERROR, r.getStatus());
        assertTrue(r.getMessage().contains("protocolVersion is required"), r.getMessage());
    }

    @Test
    public void nothingListening() throws Exception {
        int port;
        try (ServerSocket s = new ServerSocket(0)) {
            port = s.getLocalPort();
        }

        ConnectionCheck.Result r = ConnectionCheck.check("http://127.0.0.1:" + port + "/", "k");

        assertEquals(ConnectionCheck.Status.UNREACHABLE, r.getStatus());
    }

    @Test
    public void missingKeyIsNotSent() throws Exception {
        assertEquals(ConnectionCheck.Status.MISSING_KEY, ConnectionCheck.check(baseUrl(), "   ").getStatus());
        assertNull(seenKey.get(), "no request made");
    }

    @Test
    public void urlValidation() throws Exception {
        assertNull(ConnectionCheck.validateUrl("https://prod-api.railops.app/"));
        assertNull(ConnectionCheck.validateUrl("http://localhost:5000"));
        assertNull(ConnectionCheck.validateUrl(" https://example.test/base/ "));
        assertNotNull(ConnectionCheck.validateUrl(""));
        assertNotNull(ConnectionCheck.validateUrl(null));
        assertNotNull(ConnectionCheck.validateUrl("localhost:5000"));
        assertNotNull(ConnectionCheck.validateUrl("ftp://example.test/"));
        assertNotNull(ConnectionCheck.validateUrl("https://"));
        assertNotNull(ConnectionCheck.validateUrl("https://example.test/?x=1"));
        assertNotNull(ConnectionCheck.validateUrl("https://exa mple.test/"));

        assertEquals(ConnectionCheck.Status.INVALID_URL, ConnectionCheck.check("nope", "k").getStatus());
    }

    private String baseUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    private void handle(HttpExchange ex) throws IOException {
        seenKey.set(ex.getRequestHeaders().getFirst("X-Api-Key"));
        seenQuery.set(ex.getRequestURI().getQuery());
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", "application/json");
        if (status >= 300 && status < 400) {
            ex.getResponseHeaders().add("Location", "https://example.test/");
        }
        ex.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
        if (bytes.length > 0) {
            try (OutputStream os = ex.getResponseBody()) {
                os.write(bytes);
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
    }

    @AfterEach
    public void tearDown() {
        server.stop(0);
        JUnitUtil.tearDown();
    }
}
