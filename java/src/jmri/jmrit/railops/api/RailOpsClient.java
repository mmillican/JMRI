package jmri.jmrit.railops.api;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JavaType;
import com.fasterxml.jackson.databind.ObjectMapper;
import jmri.jmrit.railops.Version;
import jmri.jmrit.railops.api.model.EntityType;
import jmri.jmrit.railops.api.model.RosterModels;
import jmri.jmrit.railops.api.model.SyncModels;
import jmri.jmrit.railops.api.model.SyncRequests;
import jmri.jmrit.railops.config.ApiSettings;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.StringJoiner;
import java.util.stream.Collectors;

import javax.annotation.CheckForNull;

/**
 * HTTP client for the RailOps API, authenticated with an API key.
 * <p>
 * Every call blocks, so never call it on the EDT. Failures are thrown as
 * {@link ApiException} subclasses that say how to react. Sync writes that hit a
 * 409 are resent once, which the sync contract makes safe. Nothing else is
 * retried here; backoff is the caller's job (see {@link Backoff}).
 * <p>
 * The key is bound to one account, so no {@code X-Account-Id} header is sent.
 */
public class RailOpsClient {

    /** The sync protocol version this add-on speaks. */
    public static final int PROTOCOL_VERSION = 1;

    /** Largest page the list endpoints accept. */
    public static final int MAX_PAGE_SIZE = 100;
    /** Largest batch for the upsert endpoints and for conflicts. */
    public static final int MAX_UPSERT_BATCH = 200;
    /** Largest batch for the fetch endpoints and for link upserts. */
    public static final int MAX_FETCH_BATCH = 500;
    /** Largest page the change feed returns. */
    public static final int MAX_CHANGES_LIMIT = 1000;

    public static final Duration DEFAULT_CONNECT_TIMEOUT = Duration.ofSeconds(10);
    public static final Duration DEFAULT_REQUEST_TIMEOUT = Duration.ofSeconds(30);

    static final String API_KEY_HEADER = "X-Api-Key"; // NOI18N
    private static final String JSON = "application/json"; // NOI18N

    private final String _baseUrl;
    private final String _apiKey;
    private final HttpClient _http;
    private final Duration _requestTimeout;
    private final ObjectMapper _mapper = Json.mapper();

    /**
     * @param baseUrl        the API root, for example {@code https://localhost:5001/}
     * @param apiKey         the account's API key
     * @param connectTimeout how long to wait for a connection
     * @param requestTimeout how long to wait for each response
     */
    public RailOpsClient(String baseUrl, String apiKey, Duration connectTimeout, Duration requestTimeout) {
        _baseUrl = baseUrl.endsWith("/") ? baseUrl : baseUrl + "/";
        _apiKey = apiKey;
        _requestTimeout = requestTimeout;
        _http = HttpClient.newBuilder()
                .connectTimeout(connectTimeout)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    /**
     * @return a client for the URL and key currently in {@link ApiSettings}
     */
    public static RailOpsClient fromSettings() {
        return new RailOpsClient(ApiSettings.getApiUrl(), ApiSettings.getApiKey(),
                DEFAULT_CONNECT_TIMEOUT, DEFAULT_REQUEST_TIMEOUT);
    }

    // ---- sync ----

    /**
     * Check protocol compatibility. Call before every sync and stop if
     * {@code compatible} is false. Also serves as Test Connection.
     */
    public SyncModels.Handshake handshake() throws ApiException, InterruptedException {
        return get("api/sync/handshake", query("protocolVersion", PROTOCOL_VERSION), SyncModels.Handshake.class);
    }

    /**
     * @param since the last sequence applied
     * @param types entity types to include, or empty for all
     * @param limit page size, at most {@link #MAX_CHANGES_LIMIT}
     * @throws CursorExpiredException if {@code since} is older than the prune floor
     */
    public SyncModels.ChangesPage getChanges(long since, Collection<EntityType> types, int limit)
            throws ApiException, InterruptedException {
        Map<String, Object> q = query("since", since);
        if (!types.isEmpty()) {
            q.put("types", types.stream().map(this::apiName).collect(Collectors.joining(",")));
        }
        q.put("limit", Math.min(limit, MAX_CHANGES_LIMIT));
        return get("api/sync/changes", q, SyncModels.ChangesPage.class);
    }

    public SyncModels.FetchResult<RosterModels.Car> fetchCars(List<String> ids)
            throws ApiException, InterruptedException {
        return post("api/sync/cars/fetch", fetchRequest(ids),
                new TypeReference<SyncModels.FetchResult<RosterModels.Car>>() {}, false);
    }

    public SyncModels.FetchResult<RosterModels.Locomotive> fetchLocomotives(List<String> ids)
            throws ApiException, InterruptedException {
        return post("api/sync/locomotives/fetch", fetchRequest(ids),
                new TypeReference<SyncModels.FetchResult<RosterModels.Locomotive>>() {}, false);
    }

    public SyncModels.UpsertResult<RosterModels.Car> upsertCars(String installationId,
            List<SyncRequests.CarUpsertRow> rows) throws ApiException, InterruptedException {
        checkBatch(rows.size(), MAX_UPSERT_BATCH);
        SyncRequests.UpsertRequest<SyncRequests.CarUpsertRow> body = new SyncRequests.UpsertRequest<>();
        body.installationId = installationId;
        body.items = new ArrayList<>(rows);
        return post("api/sync/cars/upsert", body,
                new TypeReference<SyncModels.UpsertResult<RosterModels.Car>>() {}, true);
    }

    public SyncModels.UpsertResult<RosterModels.Locomotive> upsertLocomotives(String installationId,
            List<SyncRequests.LocomotiveUpsertRow> rows) throws ApiException, InterruptedException {
        checkBatch(rows.size(), MAX_UPSERT_BATCH);
        SyncRequests.UpsertRequest<SyncRequests.LocomotiveUpsertRow> body = new SyncRequests.UpsertRequest<>();
        body.installationId = installationId;
        body.items = new ArrayList<>(rows);
        return post("api/sync/locomotives/upsert", body,
                new TypeReference<SyncModels.UpsertResult<RosterModels.Locomotive>>() {}, true);
    }

    /**
     * @param entityType a type to filter on, or null for all
     */
    public Page<SyncModels.Link> getLinks(String installationId, @CheckForNull EntityType entityType,
            int page, int pageSize) throws ApiException, InterruptedException {
        Map<String, Object> q = query("installationId", installationId);
        if (entityType != null) {
            q.put("entityType", apiName(entityType));
        }
        q.put("page", page);
        q.put("pageSize", pageSize);
        return getPage("api/sync/links", q, SyncModels.Link.class);
    }

    /**
     * @param entityType a type to filter on, or null for all
     * @return every link for this installation
     */
    public List<SyncModels.Link> getAllLinks(String installationId, @CheckForNull EntityType entityType)
            throws ApiException, InterruptedException {
        return getAll((p, s) -> getLinks(installationId, entityType, p, s));
    }

    /** All or nothing, up to {@link #MAX_FETCH_BATCH} links. */
    public List<SyncModels.Link> upsertLinks(String installationId, List<SyncRequests.LinkUpsertItem> items)
            throws ApiException, InterruptedException {
        checkBatch(items.size(), MAX_FETCH_BATCH);
        SyncRequests.LinksUpsertRequest body = new SyncRequests.LinksUpsertRequest();
        body.installationId = installationId;
        body.items = new ArrayList<>(items);
        return post("api/sync/links", body, new TypeReference<List<SyncModels.Link>>() {}, true);
    }

    public void deleteLink(String linkId) throws ApiException, InterruptedException {
        send(request("api/sync/links/" + encode(linkId), Map.of()).DELETE().build(), false);
    }

    /**
     * @param resolved filter on resolution, or null for all
     */
    public Page<SyncModels.Conflict> getConflicts(@CheckForNull Boolean resolved, int page, int pageSize)
            throws ApiException, InterruptedException {
        Map<String, Object> q = new LinkedHashMap<>();
        if (resolved != null) {
            q.put("resolved", resolved);
        }
        q.put("page", page);
        q.put("pageSize", pageSize);
        return getPage("api/sync/conflicts", q, SyncModels.Conflict.class);
    }

    /** Resending a known conflict ID is a no-op, except to resolve it. */
    public List<SyncModels.Conflict> recordConflicts(String installationId,
            List<SyncRequests.ConflictRecordItem> items) throws ApiException, InterruptedException {
        checkBatch(items.size(), MAX_UPSERT_BATCH);
        SyncRequests.ConflictsRecordRequest body = new SyncRequests.ConflictsRecordRequest();
        body.installationId = installationId;
        body.items = new ArrayList<>(items);
        return post("api/sync/conflicts", body, new TypeReference<List<SyncModels.Conflict>>() {}, true);
    }

    // ---- roster lists, for the first-run reconcile ----

    public Page<RosterModels.Car> getCars(int page, int pageSize) throws ApiException, InterruptedException {
        return getPage("api/cars", pageQuery("Page", "PageSize", page, pageSize), RosterModels.Car.class);
    }

    public List<RosterModels.Car> getAllCars() throws ApiException, InterruptedException {
        return getAll(this::getCars);
    }

    public Page<RosterModels.Locomotive> getLocomotives(int page, int pageSize)
            throws ApiException, InterruptedException {
        return getPage("api/locomotives", pageQuery("Page", "PageSize", page, pageSize),
                RosterModels.Locomotive.class);
    }

    public List<RosterModels.Locomotive> getAllLocomotives() throws ApiException, InterruptedException {
        return getAll(this::getLocomotives);
    }

    // ---- lookups ----

    public List<RosterModels.CarType> getAllCarTypes() throws ApiException, InterruptedException {
        return getAll((p, s) -> getPage("api/car-types", pageQuery("page", "pageSize", p, s),
                RosterModels.CarType.class));
    }

    public List<RosterModels.LocomotiveModel> getAllLocomotiveModels() throws ApiException, InterruptedException {
        return getAll((p, s) -> getPage("api/locomotive-models", pageQuery("page", "pageSize", p, s),
                RosterModels.LocomotiveModel.class));
    }

    public List<RosterModels.Railroad> getAllRailroads() throws ApiException, InterruptedException {
        return getAll((p, s) -> getPage("api/railroads", pageQuery("page", "pageSize", p, s),
                RosterModels.Railroad.class));
    }

    public RosterModels.CarType createCarType(SyncRequests.CreateCarTypeRequest body)
            throws ApiException, InterruptedException {
        return post("api/car-types", body, new TypeReference<RosterModels.CarType>() {}, false);
    }

    public RosterModels.LocomotiveModel createLocomotiveModel(SyncRequests.CreateLocomotiveModelRequest body)
            throws ApiException, InterruptedException {
        return post("api/locomotive-models", body, new TypeReference<RosterModels.LocomotiveModel>() {}, false);
    }

    public RosterModels.Railroad createRailroad(SyncRequests.CreateRailroadRequest body)
            throws ApiException, InterruptedException {
        return post("api/railroads", body, new TypeReference<RosterModels.Railroad>() {}, false);
    }

    /** Manufacturers are global and not in the change feed, so re-read them each sync. */
    public List<RosterModels.Manufacturer> getAllManufacturers() throws ApiException, InterruptedException {
        return getAll((p, s) -> getPage("api/model-manufacturers", pageQuery("page", "pageSize", p, s),
                RosterModels.Manufacturer.class));
    }

    // ---- plumbing ----

    @FunctionalInterface
    interface PageFetcher<T> {
        Page<T> fetch(int page, int pageSize) throws ApiException, InterruptedException;
    }

    static <T> List<T> getAll(PageFetcher<T> fetcher) throws ApiException, InterruptedException {
        List<T> all = new ArrayList<>();
        int page = 1;
        while (true) {
            Page<T> p = fetcher.fetch(page, MAX_PAGE_SIZE);
            all.addAll(p.getItems());
            if (!p.hasNext(page, MAX_PAGE_SIZE)) {
                return all;
            }
            page++;
        }
    }

    private <T> T get(String path, Map<String, Object> query, Class<T> type)
            throws ApiException, InterruptedException {
        HttpResponse<String> response = send(request(path, query).GET().build(), false);
        return read(response, _mapper.constructType(type));
    }

    private <T> Page<T> getPage(String path, Map<String, Object> query, Class<T> itemType)
            throws ApiException, InterruptedException {
        HttpResponse<String> response = send(request(path, query).GET().build(), false);
        List<T> items = read(response, _mapper.getTypeFactory().constructCollectionType(List.class, itemType));
        return new Page<>(items == null ? List.of() : items,
                intHeader(response, "X-Pagination-PageCount"),
                intHeader(response, "X-Pagination-PageSize"),
                intHeader(response, "X-Pagination-TotalCount"));
    }

    private <T> T post(String path, Object body, TypeReference<T> type, boolean retryConflict)
            throws ApiException, InterruptedException {
        String json;
        try {
            json = _mapper.writeValueAsString(body);
        } catch (JsonProcessingException e) {
            throw new ApiException("Could not build request for " + path, 0, null, e);
        }
        HttpRequest request = request(path, Map.of())
                .header("Content-Type", JSON)
                .POST(HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8))
                .build();
        HttpResponse<String> response = send(request, retryConflict);
        return read(response, _mapper.constructType(type));
    }

    private HttpRequest.Builder request(String path, Map<String, Object> query) {
        StringBuilder url = new StringBuilder(_baseUrl).append(path);
        if (!query.isEmpty()) {
            StringJoiner qs = new StringJoiner("&", "?", "");
            query.forEach((k, v) -> qs.add(encode(k) + "=" + encode(String.valueOf(v))));
            url.append(qs);
        }
        return HttpRequest.newBuilder(URI.create(url.toString()))
                .timeout(_requestTimeout)
                .header(API_KEY_HEADER, _apiKey)
                .header("Accept", JSON)
                .header("User-Agent", "RailOps-Sync-JMRI/" + Version.getVersion());
    }

    private HttpResponse<String> send(HttpRequest request, boolean retryConflict)
            throws ApiException, InterruptedException {
        HttpResponse<String> response = exchange(request);
        if (response.statusCode() == 409 && retryConflict) {
            log.debug("409 from {}; resending once", request.uri().getPath());
            response = exchange(request);
        }
        int status = response.statusCode();
        if (status >= 200 && status < 300) {
            return response;
        }
        throw toException(request, response);
    }

    private HttpResponse<String> exchange(HttpRequest request) throws ApiException, InterruptedException {
        try {
            return _http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (HttpTimeoutException e) {
            throw new ApiUnavailableException("Timed out calling " + request.uri().getPath(), 0, null, e);
        } catch (IOException e) {
            throw new ApiUnavailableException("Could not reach " + _baseUrl + ": " + e.getMessage(), 0, null, e);
        }
    }

    private ApiException toException(HttpRequest request, HttpResponse<String> response) {
        int status = response.statusCode();
        ProblemDetails problem = parseProblem(response.body());
        String described = problem == null ? null : problem.describe();
        String message = String.format("%s %s returned %d%s", request.method(), request.uri().getPath(), status,
                described == null ? "" : ": " + described);
        if (status == 401 || status == 403) {
            return new ApiAuthException(message, status, problem);
        }
        if (status == 409) {
            return new ApiConflictException(message, problem);
        }
        if (status == 410) {
            return new CursorExpiredException(message, problem);
        }
        if (status == 429 || status >= 500) {
            return new ApiUnavailableException(message, status, problem, null);
        }
        return new ApiException(message, status, problem, null);
    }

    @CheckForNull
    private ProblemDetails parseProblem(@CheckForNull String body) {
        if (body == null || body.isBlank()) {
            return null;
        }
        try {
            return _mapper.readValue(body, ProblemDetails.class);
        } catch (JsonProcessingException e) {
            return null;
        }
    }

    private <T> T read(HttpResponse<String> response, JavaType type) throws ApiException {
        try {
            return _mapper.readValue(response.body(), type);
        } catch (JsonProcessingException e) {
            throw new ApiException("Unexpected response from " + response.uri().getPath(),
                    response.statusCode(), null, e);
        }
    }

    @CheckForNull
    private static Integer intHeader(HttpResponse<?> response, String name) {
        return response.headers().firstValue(name).map(v -> {
            try {
                return Integer.valueOf(v.trim());
            } catch (NumberFormatException e) {
                return null;
            }
        }).orElse(null);
    }

    private String apiName(EntityType type) {
        return _mapper.convertValue(type, String.class);
    }

    private static SyncRequests.FetchRequest fetchRequest(List<String> ids) {
        checkBatch(ids.size(), MAX_FETCH_BATCH);
        SyncRequests.FetchRequest body = new SyncRequests.FetchRequest();
        body.ids = new ArrayList<>(ids);
        return body;
    }

    private static void checkBatch(int size, int max) {
        if (size > max) {
            throw new IllegalArgumentException("batch of " + size + " exceeds " + max);
        }
    }

    private static Map<String, Object> query(String key, Object value) {
        Map<String, Object> q = new LinkedHashMap<>();
        q.put(key, value);
        return q;
    }

    private static Map<String, Object> pageQuery(String pageKey, String sizeKey, int page, int pageSize) {
        Map<String, Object> q = query(pageKey, page);
        q.put(sizeKey, pageSize);
        return q;
    }

    private static String encode(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }

    private static final Logger log = LoggerFactory.getLogger(RailOpsClient.class);
}
