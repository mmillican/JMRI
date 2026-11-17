package jmri.jmrit.railops.engine;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.Collectors;

import javax.annotation.CheckForNull;

import jmri.jmrit.operations.rollingstock.RollingStock;
import jmri.jmrit.operations.rollingstock.cars.Car;
import jmri.jmrit.operations.rollingstock.engines.Engine;
import jmri.jmrit.railops.Bundle;
import jmri.jmrit.railops.api.ApiException;
import jmri.jmrit.railops.api.RailOpsClient;
import jmri.jmrit.railops.api.model.EntityType;
import jmri.jmrit.railops.api.model.RosterModels;
import jmri.jmrit.railops.api.model.RowOutcome;
import jmri.jmrit.railops.api.model.SyncModels;
import jmri.jmrit.railops.api.model.SyncRequests;
import jmri.jmrit.railops.fields.FieldContext;
import jmri.jmrit.railops.fields.FieldSpec;
import jmri.jmrit.railops.fields.FieldValueException;
import jmri.jmrit.railops.fields.Fingerprint;
import jmri.jmrit.railops.fields.LookupResolver;
import jmri.jmrit.railops.fields.Owner;
import jmri.jmrit.railops.jmri.OperationsRoster;
import jmri.jmrit.railops.state.SyncState;
import jmri.jmrit.railops.state.SyncStateStore;
import jmri.jmrit.railops.state.TrackedItem;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The first-run reconcile: pairs the JMRI roster with the RailOps roster, lets the user approve
 * what happens to each item, then links, creates and seeds shadow values.
 * <p>
 * {@link #load()} records the feed's head sequence before reading anything, so changes made in
 * RailOps while the user decides are replayed by the first incremental sync. {@link #apply}
 * runs cars to the end, then locomotives, saving state after every batch. When both finish the
 * recorded sequence becomes the cursor.
 * <p>
 * Every call blocks, so run it off the EDT. JMRI writes go through {@link OperationsRoster},
 * which runs them on the layout thread.
 */
public final class Reconciler {

    /** Reports progress and asks whether to stop. */
    public interface Progress {
        /**
         * @param type  the kind being applied
         * @param done  items sent so far
         * @param total items to send
         */
        void progress(EntityType type, int done, int total);

        /** @return true to stop before the next batch */
        boolean isCancelled();
    }

    /** What {@link #load()} found. */
    public static final class Plan {
        private final String _installationId;
        private final LookupMapper _mapper;
        private final List<ReconcileItem<Car, RosterModels.Car, SyncRequests.CarUpsertRow>> _cars;
        private final List<ReconcileItem<Engine, RosterModels.Locomotive, SyncRequests.LocomotiveUpsertRow>> _locomotives;

        Plan(String installationId, LookupMapper mapper,
                List<ReconcileItem<Car, RosterModels.Car, SyncRequests.CarUpsertRow>> cars,
                List<ReconcileItem<Engine, RosterModels.Locomotive, SyncRequests.LocomotiveUpsertRow>> locomotives) {
            _installationId = installationId;
            _mapper = mapper;
            _cars = cars;
            _locomotives = locomotives;
        }

        public String getInstallationId() {
            return _installationId;
        }

        public LookupMapper getMapper() {
            return _mapper;
        }

        public List<ReconcileItem<Car, RosterModels.Car, SyncRequests.CarUpsertRow>> getCars() {
            return _cars;
        }

        public List<ReconcileItem<Engine, RosterModels.Locomotive, SyncRequests.LocomotiveUpsertRow>> getLocomotives() {
            return _locomotives;
        }
    }

    /** An item that could not be applied. */
    public static final class Failure {
        private final EntityType _type;
        private final String _label;
        private final String _message;

        Failure(EntityType type, String label, String message) {
            _type = type;
            _label = label;
            _message = message;
        }

        public EntityType getType() {
            return _type;
        }

        public String getLabel() {
            return _label;
        }

        public String getMessage() {
            return _message;
        }
    }

    /** What {@link #apply} did. */
    public static final class Result {
        private int _linked;
        private int _createdInRailOps;
        private int _createdInJmri;
        private final List<Failure> _failures = new ArrayList<>();
        private boolean _complete;

        /** @return matched pairs linked */
        public int getLinked() {
            return _linked;
        }

        public int getCreatedInRailOps() {
            return _createdInRailOps;
        }

        public int getCreatedInJmri() {
            return _createdInJmri;
        }

        public List<Failure> getFailures() {
            return _failures;
        }

        /** @return true when both kinds ran to the end; false when cancelled */
        public boolean isComplete() {
            return _complete;
        }
    }

    /** One JMRI item as read for the reconcile. */
    static final class JmriItem<J extends RollingStock> {
        final J item;
        final String id;
        final Map<FieldSpec<J, ?, ?>, String> values;

        JmriItem(J item, String id, Map<FieldSpec<J, ?, ?>, String> values) {
            this.item = item;
            this.id = id;
            this.values = values;
        }
    }

    private final RailOpsClient _client;
    private final OperationsRoster _roster;
    private final SyncStateStore _store;
    private final boolean _commentSync;

    /**
     * @param client      the API client
     * @param roster      the JMRI roster
     * @param store       this profile's sync state
     * @param commentSync whether comments sync
     */
    public Reconciler(RailOpsClient client, OperationsRoster roster, SyncStateStore store, boolean commentSync) {
        _client = client;
        _roster = roster;
        _store = store;
        _commentSync = commentSync;
    }

    /**
     * Handshake, record the head sequence, read both rosters and classify every item.
     *
     * @return the plan, with each item's default action set
     * @throws ApiException         if a call fails
     * @throws IOException          if the protocol is incompatible or the state cannot be saved
     * @throws InterruptedException if interrupted
     */
    public Plan load() throws ApiException, IOException, InterruptedException {
        ReentrantLock lock = _store.getRunLock();
        lock.lockInterruptibly();
        try {
            return loadLocked();
        } finally {
            lock.unlock();
        }
    }

    private Plan loadLocked() throws ApiException, IOException, InterruptedException {
        SyncModels.Handshake h = _client.handshake();
        if (!h.compatible) {
            throw new IOException(Bundle.getMessage("TestConnectionIncompatible",
                    RailOpsClient.PROTOCOL_VERSION, h.minSupportedProtocolVersion, h.protocolVersion));
        }
        SyncState state = _store.getState();
        if (state.getCursor() == null && state.getReconcileSequence() == null) {
            state.setReconcileSequence(h.headSequence);
            _store.save();
        }
        String installationId = state.getInstallationId();
        LookupMapper mapper = LookupMapper.fetch(_client, installationId, _roster.lookupUsage());
        boolean metric = _roster.isMetric();
        return new Plan(installationId, mapper,
                load(RosterKind.CARS, installationId, mapper, metric),
                load(RosterKind.LOCOMOTIVES, installationId, mapper, metric));
    }

    private <J extends RollingStock, A, U extends SyncRequests.UpsertRow> List<ReconcileItem<J, A, U>> load(
            RosterKind<J, A, U> kind, String installationId, LookupMapper mapper, boolean metric)
            throws ApiException, InterruptedException {
        List<A> api = kind.listApi(_client);
        List<SyncModels.Link> links = _client.getAllLinks(installationId, kind.getType());
        List<JmriItem<J>> jmri = new ArrayList<>();
        for (J item : kind.list(_roster)) {
            jmri.add(new JmriItem<>(item, item.getId(), kind.read(_roster, item)));
        }
        return classify(kind, jmri, api, links, mapper, metric, _commentSync);
    }

    /**
     * Pair and classify. Pure: reads nothing and writes nothing.
     *
     * @param <J>         the JMRI item
     * @param <A>         the RailOps response
     * @param <U>         the upsert row
     * @param kind        cars or locomotives
     * @param jmriItems   the JMRI roster with its values
     * @param apiItems    the RailOps roster
     * @param links       this installation's roster links of this kind
     * @param mapper      lookups and lookup links
     * @param metric      whether JMRI lengths are meters
     * @param commentSync whether comments sync
     * @return one item per JMRI item and per unpaired RailOps item, in that order
     */
    static <J extends RollingStock, A, U extends SyncRequests.UpsertRow> List<ReconcileItem<J, A, U>> classify(
            RosterKind<J, A, U> kind, List<JmriItem<J>> jmriItems, List<A> apiItems, List<SyncModels.Link> links,
            LookupMapper mapper, boolean metric, boolean commentSync) {
        PlanningResolver lookups = new PlanningResolver(mapper);
        FieldContext ctx = new FieldContext(lookups, metric);

        Map<String, SyncModels.Link> linkByExternal = new HashMap<>();
        Map<String, SyncModels.Link> linkByEntity = new HashMap<>();
        for (SyncModels.Link l : links) {
            if (l.entityType == kind.getType() && l.externalId != null && l.entityId != null) {
                linkByExternal.put(l.externalId, l);
                linkByEntity.put(l.entityId, l);
            }
        }
        Map<String, A> apiById = new LinkedHashMap<>();
        Map<String, A> apiByKey = new HashMap<>();
        for (A a : apiItems) {
            apiById.put(kind.apiId(a), a);
            apiByKey.put(key(kind.getRoad().readApi(a), kind.getNumber().readApi(a)), a);
        }
        Set<String> jmriIds = new HashSet<>();
        jmriItems.forEach(j -> jmriIds.add(j.id));
        Map<String, A> renumbered = renumbered(kind, jmriItems, apiById, links, linkByExternal, jmriIds, ctx);

        List<ReconcileItem<J, A, U>> items = new ArrayList<>();
        Set<String> paired = new HashSet<>();
        for (JmriItem<J> j : jmriItems) {
            SyncModels.Link link = linkByExternal.get(j.id);
            if (link != null) {
                A a = apiById.get(link.entityId);
                ReconcileItem<J, A, U> item = new ReconcileItem<>(ReconcileItem.Status.LINKED, j.item, j.id,
                        j.values, Fingerprint.of(j.values), a, a == null ? null : kind.apiLabel(a), link);
                if (a == null) {
                    item.hold(Bundle.getMessage("ReconcileHeldLinkedDeleted"));
                } else {
                    paired.add(link.entityId);
                    diff(kind, item, j.values, a, ctx, mapper, commentSync, false);
                }
                items.add(item);
                continue;
            }
            items.add(classifyJmri(kind, j, renumbered.get(j.id), apiByKey, linkByEntity, paired, ctx, mapper,
                    commentSync));
        }
        for (A a : apiItems) {
            String id = kind.apiId(a);
            if (!paired.contains(id)) {
                items.add(classifyApi(kind, a, linkByEntity.get(id), jmriIds, ctx, commentSync));
            }
        }
        for (ReconcileItem<J, A, U> item : items) {
            item.setAction(item.defaultAction());
        }
        return items;
    }

    private static <J extends RollingStock, A, U extends SyncRequests.UpsertRow> ReconcileItem<J, A, U> classifyJmri(
            RosterKind<J, A, U> kind, JmriItem<J> j, @CheckForNull A renumberedFrom, Map<String, A> apiByKey,
            Map<String, SyncModels.Link> linkByEntity, Set<String> paired, FieldContext ctx, LookupMapper mapper,
            boolean commentSync) {
        ReconcileItem<J, A, U> item = new ReconcileItem<>(ReconcileItem.Status.JMRI_ONLY, j.item, j.id, j.values,
                Fingerprint.of(j.values), null, null, null);
        for (FieldSpec<J, A, U> f : kind.getFields()) {
            if (f.isComment() && !commentSync) {
                continue;
            }
            try {
                item.getApiValues().put(f, f.toApi(j.values.get(f), ctx));
            } catch (FieldValueException e) {
                item.hold(holdReason(e));
            }
        }
        String roadId = item.getApiValues().get(kind.getRoad());
        String number = item.getApiValues().get(kind.getNumber());
        if (roadId == null || number == null) {
            return item; // held: the road is not mapped
        }
        A a = renumberedFrom != null ? renumberedFrom : apiByKey.get(key(roadId, number));
        if (a != null) {
            String id = kind.apiId(a);
            SyncModels.Link other = linkByEntity.get(id);
            if (renumberedFrom != null) {
                item.note(Bundle.getMessage("ReconcileNoteRenumbered", other.externalId));
            } else if (other != null || paired.contains(id)) {
                item.hold(Bundle.getMessage("ReconcileHeldKeyLinked", kind.apiLabel(a),
                        other == null ? "?" : other.externalId));
                return item;
            }
            paired.add(id);
            item.setApi(a, kind.apiLabel(a));
            if (item.getStatus() != ReconcileItem.Status.HELD) {
                item.setStatus(ReconcileItem.Status.MATCH);
                diff(kind, item, j.values, a, ctx, mapper, commentSync, true);
            }
            return item;
        }
        if (item.getStatus() != ReconcileItem.Status.HELD && item.getApiValues().get(kind.getRequired()) == null) {
            item.hold(Bundle.getMessage("ReconcileHeldRequired", fieldLabel(kind.getRequired().getName())));
        }
        return item;
    }

    private static <J extends RollingStock, A, U extends SyncRequests.UpsertRow> ReconcileItem<J, A, U> classifyApi(
            RosterKind<J, A, U> kind, A a, @CheckForNull SyncModels.Link link, Set<String> jmriIds, FieldContext ctx,
            boolean commentSync) {
        ReconcileItem<J, A, U> item = new ReconcileItem<>(ReconcileItem.Status.RAILOPS_ONLY, null, null, null, null,
                a, kind.apiLabel(a), link);
        if (link != null) {
            item.note(Bundle.getMessage("ReconcileNoteLinkedMissing", link.externalId));
        }
        for (FieldSpec<J, A, U> f : kind.getFields()) {
            if (f.isComment() && !commentSync) {
                continue;
            }
            String value = f.readApi(a);
            try {
                item.jmriCreateValues().put(f, f.toJmri(value, ctx));
            } catch (FieldValueException e) {
                if (f.isIdentity() || f == kind.getRequired()) {
                    item.hold(Bundle.getMessage("ReconcileHeldNoJmriValue", fieldLabel(f.getName()),
                            label(ctx, f, value)));
                } else {
                    item.note(Bundle.getMessage("ReconcileNoteNotCopied", fieldLabel(f.getName()), value));
                }
            }
        }
        String road = item.jmriCreateValues().get(kind.getRoad());
        String number = item.jmriCreateValues().get(kind.getNumber());
        if (road != null && number != null && jmriIds.contains(RollingStock.createId(road, number))) {
            item.hold(Bundle.getMessage("ReconcileHeldJmriTaken", RollingStock.createId(road, number)));
        }
        return item;
    }

    /**
     * Pair renumbers made while the add-on was not running. A link whose JMRI item is gone is
     * paired with an unlinked JMRI item that has the fingerprint the link recorded, when the
     * pairing is unique; identical cars are told apart by road if that makes it unique. The pair
     * is offered as a match, never applied without the user.
     *
     * @return RailOps items by the JMRI ID they pair with
     */
    static <J extends RollingStock, A, U extends SyncRequests.UpsertRow> Map<String, A> renumbered(
            RosterKind<J, A, U> kind, List<JmriItem<J>> jmriItems, Map<String, A> apiById, List<SyncModels.Link> links,
            Map<String, SyncModels.Link> linkByExternal, Set<String> jmriIds, FieldContext ctx) {
        Map<String, List<A>> gone = new HashMap<>();
        for (SyncModels.Link l : links) {
            A a = l.entityType == kind.getType() && l.externalId != null && l.externalFingerprint != null
                    && !jmriIds.contains(l.externalId) ? apiById.get(l.entityId) : null;
            if (a != null) {
                gone.computeIfAbsent(l.externalFingerprint, k -> new ArrayList<>()).add(a);
            }
        }
        Map<String, A> pairs = new HashMap<>();
        if (gone.isEmpty()) {
            return pairs;
        }
        Map<String, List<JmriItem<J>>> unlinked = new HashMap<>();
        for (JmriItem<J> j : jmriItems) {
            if (!linkByExternal.containsKey(j.id)) {
                unlinked.computeIfAbsent(Fingerprint.of(j.values), k -> new ArrayList<>()).add(j);
            }
        }
        for (Map.Entry<String, List<A>> e : gone.entrySet()) {
            List<JmriItem<J>> candidates = unlinked.getOrDefault(e.getKey(), List.of());
            if (e.getValue().size() == 1 && candidates.size() == 1) {
                pairs.put(candidates.get(0).id, e.getValue().get(0));
                continue;
            }
            Map<String, List<A>> goneByRoad = new HashMap<>();
            e.getValue().forEach(a -> goneByRoad.computeIfAbsent(kind.getRoad().readApi(a), k -> new ArrayList<>()).add(a));
            Map<String, List<JmriItem<J>>> candidatesByRoad = new HashMap<>();
            for (JmriItem<J> j : candidates) {
                try {
                    String road = kind.getRoad().toApi(j.values.get(kind.getRoad()), ctx);
                    candidatesByRoad.computeIfAbsent(road, k -> new ArrayList<>()).add(j);
                } catch (FieldValueException ex) {
                    // road not mapped: cannot be told apart
                }
            }
            goneByRoad.forEach((road, as) -> {
                List<JmriItem<J>> js = candidatesByRoad.getOrDefault(road, List.of());
                if (road != null && as.size() == 1 && js.size() == 1) {
                    pairs.put(js.get(0).id, as.get(0));
                }
            });
        }
        return pairs;
    }

    /**
     * Compare a pair field by field. RailOps owns every Phase 1 field, so where both have a
     * value and they differ, RailOps wins; where one side is empty the other fills it. Comments
     * that differ, and engine length and hp (which JMRI keeps on the model, shared by every
     * engine of that model), are left alone on both sides.
     */
    private static <J extends RollingStock, A, U extends SyncRequests.UpsertRow> void diff(RosterKind<J, A, U> kind,
            ReconcileItem<J, A, U> item, Map<FieldSpec<J, ?, ?>, String> jmriValues, A a, FieldContext ctx,
            LookupMapper mapper, boolean commentSync, boolean planWrites) {
        for (FieldSpec<J, A, U> f : kind.getFields()) {
            if (f.isIdentity() || (f.isComment() && !commentSync)) {
                continue;
            }
            String jmriValue = jmriValues.get(f);
            String railOps = f.readApi(a);
            String jmriApi;
            ReconcileItem.Resolution r;
            try {
                jmriApi = f.toApi(jmriValue, ctx);
                r = resolve(f, jmriApi, railOps);
            } catch (FieldValueException e) {
                jmriApi = null;
                r = ReconcileItem.Resolution.KEEP_BOTH;
            }
            String jmriWrite = null;
            if (r == ReconcileItem.Resolution.TO_JMRI) {
                if (planWrites) {
                    try {
                        jmriWrite = f.getLookupType() != null
                                ? lookupWrite(mapper, ctx, f, jmriValue, railOps)
                                : f.toJmri(railOps, ctx);
                    } catch (FieldValueException e) {
                        r = ReconcileItem.Resolution.KEEP_BOTH;
                    }
                }
            }
            item.addDiff(new ReconcileItem.FieldDiff<>(f, jmriValue, jmriApi, railOps,
                    label(ctx, f, railOps), r, jmriWrite));
        }
    }

    static <J extends RollingStock, A, U extends SyncRequests.UpsertRow> String lookupWrite(
            LookupMapper mapper, FieldContext ctx, FieldSpec<J, A, U> f, @CheckForNull String current, String railOpsId)
            throws FieldValueException {
        String v = mapper.chooseJmriValue(f.getLookupType(), current, railOpsId);
        return v != null ? v : f.toJmri(railOpsId, ctx);
    }

    static ReconcileItem.Resolution resolve(FieldSpec<?, ?, ?> f, @CheckForNull String jmriApi,
            @CheckForNull String railOps) {
        if (Objects.equals(jmriApi, railOps)) {
            return ReconcileItem.Resolution.SAME;
        }
        if (railOps == null) {
            return ReconcileItem.Resolution.TO_RAILOPS;
        }
        if (f.isOnModel()) {
            return ReconcileItem.Resolution.KEEP_BOTH;
        }
        if (jmriApi == null) {
            return ReconcileItem.Resolution.TO_JMRI;
        }
        if (f.isComment() || f.getOwner() == Owner.NEGOTIATED) {
            return ReconcileItem.Resolution.KEEP_BOTH;
        }
        return f.getOwner() == Owner.JMRI ? ReconcileItem.Resolution.TO_RAILOPS : ReconcileItem.Resolution.TO_JMRI;
    }

    // ---- apply ----

    /**
     * Apply the user's choices: cars first, then locomotives.
     *
     * @param plan     from {@link #load()}, with actions chosen
     * @param progress progress and cancel
     * @return counts and failures
     * @throws ApiException         if a batch call fails outright (rows already applied stay applied)
     * @throws IOException          if the state cannot be saved
     * @throws InterruptedException if interrupted
     */
    public Result apply(Plan plan, Progress progress) throws ApiException, IOException, InterruptedException {
        ReentrantLock lock = _store.getRunLock();
        lock.lockInterruptibly();
        try {
            return applyLocked(plan, progress);
        } finally {
            lock.unlock();
        }
    }

    private Result applyLocked(Plan plan, Progress progress) throws ApiException, IOException, InterruptedException {
        Result result = new Result();
        SyncState state = _store.getState();
        boolean done = apply(RosterKind.CARS, plan.getCars(), plan, state, progress, result)
                && apply(RosterKind.LOCOMOTIVES, plan.getLocomotives(), plan, state, progress, result);
        if (done) {
            if (state.getCursor() == null) {
                state.setCursor(state.getReconcileSequence());
            }
            state.setReconcileSequence(null);
            result._complete = true;
        }
        _store.save();
        return result;
    }

    private <J extends RollingStock, A, U extends SyncRequests.UpsertRow> boolean apply(RosterKind<J, A, U> kind,
            List<ReconcileItem<J, A, U>> items, Plan plan, SyncState state, Progress progress, Result result)
            throws ApiException, IOException, InterruptedException {
        Map<String, TrackedItem> tracked = state.getTracked(kind.getType());
        for (ReconcileItem<J, A, U> item : items) {
            if (item.getStatus() == ReconcileItem.Status.LINKED && item.getApi() != null) {
                tracked.computeIfAbsent(kind.apiId(item.getApi()),
                        id -> new TrackedItem(item.getJmriId(), linkedShadow(kind, item)));
            }
        }
        List<ReconcileItem<J, A, U>> approved = new ArrayList<>();
        for (ReconcileItem<J, A, U> item : items) {
            if (item.getStatus() != ReconcileItem.Status.LINKED && item.getStatus() != ReconcileItem.Status.HELD
                    && item.getAction() != ReconcileItem.Action.SKIP) {
                approved.add(item);
            }
        }
        if (progress.isCancelled()) {
            return false;
        }
        linkLookups(kind, approved, plan);

        List<ReconcileItem<J, A, U>> toSend = new ArrayList<>();
        for (ReconcileItem<J, A, U> item : approved) {
            if (item.getAction() == ReconcileItem.Action.CREATE_IN_JMRI) {
                try {
                    createInJmri(kind, item);
                } catch (OperationsRoster.RenumberCollisionException e) {
                    result._failures.add(new Failure(kind.getType(), item.getLabel(),
                            Bundle.getMessage("ReconcileHeldJmriTaken", e.getId())));
                    continue;
                }
                result._createdInJmri++;
            }
            toSend.add(item);
        }

        int done = 0;
        progress.progress(kind.getType(), done, toSend.size());
        for (int start = 0; start < toSend.size(); start += RailOpsClient.MAX_UPSERT_BATCH) {
            if (progress.isCancelled()) {
                return false;
            }
            List<ReconcileItem<J, A, U>> batch =
                    toSend.subList(start, Math.min(toSend.size(), start + RailOpsClient.MAX_UPSERT_BATCH));
            List<U> rows = new ArrayList<>();
            for (int i = 0; i < batch.size(); i++) {
                rows.add(row(kind, batch.get(i), Integer.toString(i)));
            }
            SyncModels.UpsertResult<A> response = kind.upsert(_client, plan.getInstallationId(), rows);
            Map<String, SyncModels.UpsertRowResult<A>> byRow = new HashMap<>();
            for (SyncModels.UpsertRowResult<A> r : response.rows) {
                byRow.put(r.clientRowId, r);
            }
            for (int i = 0; i < batch.size(); i++) {
                applyRow(kind, batch.get(i), byRow.get(Integer.toString(i)), rows.get(i).externalFingerprint, tracked,
                        result);
            }
            _store.save();
            done += batch.size();
            progress.progress(kind.getType(), done, toSend.size());
        }
        return true;
    }

    private <J extends RollingStock, A, U extends SyncRequests.UpsertRow> void applyRow(RosterKind<J, A, U> kind,
            ReconcileItem<J, A, U> item, @CheckForNull SyncModels.UpsertRowResult<A> r, String fingerprint,
            Map<String, TrackedItem> tracked, Result result) {
        if (r == null || r.outcome == RowOutcome.FAILED || r.outcome == RowOutcome.UNKNOWN || r.id == null) {
            String message = r == null ? Bundle.getMessage("ReconcileNoResult")
                    : r.error == null ? String.valueOf(r.outcome)
                    : r.error.name != null ? r.error.name : r.error.code;
            result._failures.add(new Failure(kind.getType(), item.getLabel(), message));
            return;
        }
        A after = r.item != null ? r.item : item.getApi();
        String externalId = item.getAction() == ReconcileItem.Action.CREATE_IN_JMRI ? item.getCreatedId() : item.getJmriId();
        switch (item.getAction()) {
            case MATCH:
                try {
                    writeToJmri(kind, item);
                } catch (OperationsRoster.RenumberCollisionException e) {
                    result._failures.add(new Failure(kind.getType(), item.getLabel(),
                            Bundle.getMessage("ReconcileHeldJmriTaken", e.getId())));
                    return;
                }
                result._linked++;
                break;
            case CREATE_IN_RAILOPS:
                result._createdInRailOps++;
                break;
            default:
                break;
        }
        TrackedItem t = new TrackedItem(externalId, shadow(kind, item, after));
        t.setFingerprint(fingerprint);
        tracked.put(r.id, t);
    }

    private <J extends RollingStock, A, U extends SyncRequests.UpsertRow> U row(RosterKind<J, A, U> kind,
            ReconcileItem<J, A, U> item, String clientRowId) {
        U row = kind.newRow();
        row.clientRowId = clientRowId;
        switch (item.getAction()) {
            case MATCH:
                row.id = kind.apiId(item.getApi());
                row.externalId = item.getJmriId();
                row.externalFingerprint = matchedFingerprint(item);
                row.railroadId = item.getApiValues().get(kind.getRoad());
                row.roadNumber = item.getApiValues().get(kind.getNumber());
                for (ReconcileItem.FieldDiff<J, A, U> d : item.getDiffs()) {
                    if (d.getResolution() == ReconcileItem.Resolution.TO_RAILOPS) {
                        d.getField().writeApi(row, d.getJmriApiValue());
                    }
                }
                break;
            case CREATE_IN_RAILOPS:
                row.externalId = item.getJmriId();
                row.externalFingerprint = item.getFingerprint();
                row.railroadId = item.getApiValues().get(kind.getRoad());
                row.roadNumber = item.getApiValues().get(kind.getNumber());
                item.getApiValues().forEach((f, v) -> {
                    if (!f.isIdentity() && v != null) {
                        f.writeApi(row, v);
                    }
                });
                break;
            case CREATE_IN_JMRI:
                // link only: the row resolves by id and changes nothing in RailOps
                row.id = kind.apiId(item.getApi());
                row.externalId = item.getCreatedId();
                row.externalFingerprint = item.getCreatedFingerprint();
                row.railroadId = kind.getRoad().readApi(item.getApi());
                row.roadNumber = kind.getNumber().readApi(item.getApi());
                break;
            default:
                throw new IllegalStateException("nothing to send for " + item.getAction());
        }
        return row;
    }

    /** Register and link RailOps lookups that approved items will write into JMRI. */
    private <J extends RollingStock, A, U extends SyncRequests.UpsertRow> void linkLookups(RosterKind<J, A, U> kind,
            List<ReconcileItem<J, A, U>> approved, Plan plan) throws ApiException, InterruptedException {
        Map<String, SyncRequests.LinkUpsertItem> links = new LinkedHashMap<>();
        for (ReconcileItem<J, A, U> item : approved) {
            if (item.getAction() == ReconcileItem.Action.MATCH) {
                for (ReconcileItem.FieldDiff<J, A, U> d : item.getDiffs()) {
                    if (d.getResolution() == ReconcileItem.Resolution.TO_JMRI && d.getField().getLookupType() != null) {
                        addLookupLink(links, plan.getMapper(), d.getField().getLookupType(), d.getJmriWrite(),
                                d.getRailOpsValue());
                    }
                }
            } else if (item.getAction() == ReconcileItem.Action.CREATE_IN_JMRI) {
                item.getJmriCreateValues().forEach((f, v) -> {
                    if (f.getLookupType() != null) {
                        addLookupLink(links, plan.getMapper(), f.getLookupType(), v, f.readApi(item.getApi()));
                    }
                });
            }
        }
        List<SyncRequests.LinkUpsertItem> all = new ArrayList<>(links.values());
        for (int start = 0; start < all.size(); start += RailOpsClient.MAX_FETCH_BATCH) {
            _client.upsertLinks(plan.getInstallationId(),
                    all.subList(start, Math.min(all.size(), start + RailOpsClient.MAX_FETCH_BATCH)));
        }
    }

    static void addLookupLink(Map<String, SyncRequests.LinkUpsertItem> links, LookupMapper mapper,
            EntityType type, @CheckForNull String jmriValue, @CheckForNull String railOpsId) {
        if (jmriValue == null || railOpsId == null || railOpsId.equals(mapper.railOpsId(type, jmriValue))) {
            return;
        }
        SyncRequests.LinkUpsertItem link = new SyncRequests.LinkUpsertItem();
        link.entityType = type;
        link.entityId = railOpsId;
        link.externalId = jmriValue;
        links.putIfAbsent(type + "\u0000" + jmriValue, link); // NOI18N
    }

    private <J extends RollingStock, A, U extends SyncRequests.UpsertRow> void createInJmri(RosterKind<J, A, U> kind,
            ReconcileItem<J, A, U> item) throws OperationsRoster.RenumberCollisionException {
        Map<FieldSpec<J, A, U>, String> values = item.getJmriCreateValues();
        J created = kind.create(_roster, values.get(kind.getRoad()), values.get(kind.getNumber()));
        Map<FieldSpec<J, ?, ?>, String> plain = new LinkedHashMap<>();
        values.forEach((f, v) -> {
            if (!f.isIdentity() && !f.isOnModel() && v != null) {
                plain.put(f, v);
            }
        });
        kind.write(_roster, created, plain);
        item.written().addAll(kind.getFields().stream().filter(f -> f.isIdentity() || plain.containsKey(f))
                .collect(Collectors.toList()));
        // a value on the engine model is written only when the model has none, since it is shared
        Map<FieldSpec<J, ?, ?>, String> current = kind.read(_roster, created);
        Map<FieldSpec<J, ?, ?>, String> onModel = new LinkedHashMap<>();
        values.forEach((f, v) -> {
            if (f.isOnModel() && v != null && current.get(f) == null) {
                onModel.put(f, v);
                item.written().add(f);
            } else if (f.isOnModel() && Objects.equals(v, current.get(f))) {
                item.written().add(f);
            }
        });
        if (!onModel.isEmpty()) {
            kind.write(_roster, created, onModel);
        }
        Map<FieldSpec<J, ?, ?>, String> after = kind.read(_roster, created);
        item.created(created, created.getId(), Fingerprint.of(after));
    }

    /**
     * The fingerprint a matched JMRI item will have once the RailOps values are written to it,
     * so a later renumber made while JMRI is closed can still be paired by it.
     */
    private static <J extends RollingStock, A, U extends SyncRequests.UpsertRow> String matchedFingerprint(
            ReconcileItem<J, A, U> item) {
        Map<FieldSpec<J, ?, ?>, String> values = new LinkedHashMap<>(item.getJmriValues());
        for (ReconcileItem.FieldDiff<J, A, U> d : item.getDiffs()) {
            if (d.getResolution() == ReconcileItem.Resolution.TO_JMRI) {
                values.put(d.getField(), d.getJmriWrite());
            }
        }
        return Fingerprint.of(values);
    }

    private <J extends RollingStock, A, U extends SyncRequests.UpsertRow> void writeToJmri(RosterKind<J, A, U> kind,
            ReconcileItem<J, A, U> item) throws OperationsRoster.RenumberCollisionException {
        Map<FieldSpec<J, ?, ?>, String> values = new LinkedHashMap<>();
        for (ReconcileItem.FieldDiff<J, A, U> d : item.getDiffs()) {
            if (d.getResolution() == ReconcileItem.Resolution.TO_JMRI) {
                values.put(d.getField(), d.getJmriWrite());
            }
        }
        if (!values.isEmpty()) {
            kind.write(_roster, item.getJmri(), values);
        }
    }

    /** Shadow values for an item just applied, read from what RailOps returned. */
    private <J extends RollingStock, A, U extends SyncRequests.UpsertRow> Map<String, String> shadow(
            RosterKind<J, A, U> kind, ReconcileItem<J, A, U> item, A after) {
        Map<String, String> shadow = new LinkedHashMap<>();
        Set<FieldSpec<J, A, U>> kept = new HashSet<>();
        item.getDiffs().forEach(d -> {
            if (d.getResolution() == ReconcileItem.Resolution.KEEP_BOTH) {
                kept.add(d.getField());
            }
        });
        for (FieldSpec<J, A, U> f : kind.getFields()) {
            if (f.isComment() && !_commentSync) {
                continue;
            }
            boolean agreed;
            switch (item.getAction()) {
                case MATCH:
                    agreed = !kept.contains(f);
                    break;
                case CREATE_IN_RAILOPS:
                    agreed = true;
                    break;
                default:
                    agreed = item.written().contains(f) || (item.getJmriCreateValues().containsKey(f)
                            && item.getJmriCreateValues().get(f) == null && f.readApi(after) == null);
                    break;
            }
            if (agreed) {
                shadow.put(f.getName(), f.readApi(after));
            }
        }
        return shadow;
    }

    private <J extends RollingStock, A, U extends SyncRequests.UpsertRow> Map<String, String> linkedShadow(
            RosterKind<J, A, U> kind, ReconcileItem<J, A, U> item) {
        Map<String, String> shadow = new LinkedHashMap<>();
        for (FieldSpec<J, A, U> f : kind.getFields()) {
            if (f.isIdentity()) {
                shadow.put(f.getName(), f.readApi(item.getApi()));
            }
        }
        for (ReconcileItem.FieldDiff<J, A, U> d : item.getDiffs()) {
            if (d.getResolution() == ReconcileItem.Resolution.SAME) {
                shadow.put(d.getField().getName(), d.getRailOpsValue());
            }
        }
        return shadow;
    }

    // ---- helpers ----

    private static String key(@CheckForNull String railroadId, @CheckForNull String number) {
        return railroadId + "\u0000" + number; // NOI18N
    }

    /**
     * @param name a field name
     * @return its display name
     */
    public static String fieldLabel(String name) {
        return Bundle.getMessage("Field_" + name); // NOI18N
    }

    static String holdReason(FieldValueException e) {
        String key = e.getReason() == FieldValueException.Reason.UNMAPPED_LOOKUP
                ? "ReconcileHeldUnmapped" : "ReconcileHeldInvalid"; // NOI18N
        return Bundle.getMessage(key, fieldLabel(e.getField()), e.getValue());
    }

    private static String label(FieldContext ctx, FieldSpec<?, ?, ?> f, @CheckForNull String railOpsValue) {
        if (railOpsValue == null || f.getLookupType() == null) {
            return railOpsValue;
        }
        LookupMapper.Lookup l = ((PlanningResolver) ctx.getLookups()).mapper.getLookup(f.getLookupType(), railOpsValue);
        return l == null ? railOpsValue : l.getLabel();
    }

    /**
     * Resolves lookups through the mapper and, for a RailOps lookup no JMRI value is linked to
     * yet, proposes its own name (registered and linked when applied). A name already linked
     * to a different lookup, or proposed for one, is not reused.
     */
    static final class PlanningResolver implements LookupResolver {
        final LookupMapper mapper;
        private final Map<String, String> _proposed = new HashMap<>();

        PlanningResolver(LookupMapper mapper) {
            this.mapper = mapper;
        }

        @Override
        @CheckForNull
        public String railOpsId(EntityType type, String jmriName) {
            return mapper.railOpsId(type, jmriName);
        }

        @Override
        @CheckForNull
        public String jmriName(EntityType type, String railOpsId) {
            String linked = mapper.jmriName(type, railOpsId);
            if (linked != null) {
                return linked;
            }
            LookupMapper.Lookup lookup = mapper.getLookup(type, railOpsId);
            if (lookup == null || lookup.getJmriName() == null) {
                return null;
            }
            String name = lookup.getJmriName();
            String existing = mapper.railOpsId(type, name);
            String proposedFor = _proposed.putIfAbsent(type + "\u0000" + name, railOpsId); // NOI18N
            if ((existing != null && !existing.equals(railOpsId))
                    || (proposedFor != null && !proposedFor.equals(railOpsId))) {
                log.debug("{} {} cannot be named {} in JMRI", type, railOpsId, name);
                return null;
            }
            return name;
        }
    }

    private static final Logger log = LoggerFactory.getLogger(Reconciler.class);
}
