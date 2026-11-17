package jmri.jmrit.railops.engine;

import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.StringJoiner;
import java.util.UUID;
import java.util.concurrent.locks.ReentrantLock;

import javax.annotation.CheckForNull;

import jmri.jmrit.operations.rollingstock.RollingStock;
import jmri.jmrit.railops.Bundle;
import jmri.jmrit.railops.api.ApiException;
import jmri.jmrit.railops.api.CursorExpiredException;
import jmri.jmrit.railops.api.RailOpsClient;
import jmri.jmrit.railops.api.model.ChangeKind;
import jmri.jmrit.railops.api.model.EntityType;
import jmri.jmrit.railops.api.model.RowOutcome;
import jmri.jmrit.railops.api.model.SyncModels;
import jmri.jmrit.railops.api.model.SyncRequests;
import jmri.jmrit.railops.api.model.WinningSide;
import jmri.jmrit.railops.fields.FieldContext;
import jmri.jmrit.railops.fields.FieldSpec;
import jmri.jmrit.railops.fields.FieldValueException;
import jmri.jmrit.railops.fields.Fingerprint;
import jmri.jmrit.railops.jmri.OperationsRoster;
import jmri.jmrit.railops.state.ConflictRecord;
import jmri.jmrit.railops.state.SyncState;
import jmri.jmrit.railops.state.SyncStateStore;
import jmri.jmrit.railops.state.TrackedItem;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * One incremental sync run for linked cars and locomotives: pull, merge, push, then send
 * conflicts.
 * <p>
 * A run pages the change feed from the cursor, then merges every linked item that changed in
 * RailOps, changed in JMRI (its values differ from the shadow), or was marked for a recheck.
 * Each field goes through {@link Merger}. JMRI writes happen before the upsert, so a JMRI
 * renumber is sent with the new external ID and the server repoints the link. The cursor
 * advances only after everything pulled has been applied and the state saved; a failed call
 * leaves it where it was, and the next run merges the same items again (a merge that finds
 * both sides equal changes nothing).
 * <p>
 * Engine length and horsepower are on the JMRI model but per locomotive in RailOps. A RailOps
 * value is written to the model only when every linked locomotive of that model agrees;
 * otherwise the model is left alone and a conflict waits for the user. A JMRI model change
 * reaches every linked engine of that model, because each of them reads the new value.
 * <p>
 * JMRI renumbers and deletes seen by the {@link ChangeTracker} are applied first: a renumbered
 * item is sent with its new external ID, and a deleted one is unlinked (RailOps keeps the
 * item). Two items that swapped road numbers both fail on the server, so they are moved to
 * temporary numbers in RailOps and then sent again.
 * <p>
 * Items that are not linked are left to the reconcile window. Every call blocks, so run it off
 * the EDT. A run holds the store's run lock throughout.
 */
public final class SyncEngine {

    /** How many closed conflicts to keep for display once RailOps has them. */
    static final int KEEP_CLOSED_CONFLICTS = 500;

    /** Prefix of the temporary road number and external ID used to swap road numbers. */
    static final String PARKED_PREFIX = "railops-swap-"; // NOI18N

    private static final String ROAD_NUMBER_IN_USE = "Sync.RowRoadNumberInUse"; // NOI18N
    private static final String LINK_MISMATCH = "Sync.RowLinkMismatch"; // NOI18N

    /** What a run did. */
    public static final class Result {
        private int _changes;
        private boolean _fullResync;
        private int _updatedInJmri;
        private int _updatedInRailOps;
        private int _conflicts;
        private int _openConflicts;
        private int _held;
        private int _failed;
        private int _deletedInRailOps;
        private int _missingInJmri;
        private int _notLinked;
        private int _unlinked;
        private final List<String> _problems = new ArrayList<>();

        /** @return change-feed rows read */
        public int getChanges() {
            return _changes;
        }

        /** @return true when the cursor had expired and every linked item was merged */
        public boolean isFullResync() {
            return _fullResync;
        }

        public int getUpdatedInJmri() {
            return _updatedInJmri;
        }

        public int getUpdatedInRailOps() {
            return _updatedInRailOps;
        }

        /** @return conflicts logged in this run */
        public int getConflicts() {
            return _conflicts;
        }

        /** @return conflicts waiting for the user, from this run and earlier ones */
        public int getOpenConflicts() {
            return _openConflicts;
        }

        /** @return items with a field that could not be converted, such as an unmapped type */
        public int getHeld() {
            return _held;
        }

        /** @return items that could not be written on one side */
        public int getFailed() {
            return _failed;
        }

        /** @return linked items deleted in RailOps, waiting for the user */
        public int getDeletedInRailOps() {
            return _deletedInRailOps;
        }

        /** @return linked items whose JMRI ID no longer exists */
        public int getMissingInJmri() {
            return _missingInJmri;
        }

        /** @return RailOps items in the feed that are not linked (see the reconcile window) */
        public int getNotLinked() {
            return _notLinked;
        }

        /** @return linked items deleted in JMRI, now unlinked (RailOps keeps them) */
        public int getUnlinked() {
            return _unlinked;
        }

        /** @return one line per held or failed item */
        public List<String> getProblems() {
            return _problems;
        }

        /** @return a one-paragraph summary for the Sync window */
        public String summary() {
            return Bundle.getMessage("SyncResult", _changes, _updatedInJmri, _updatedInRailOps, _conflicts,
                    _openConflicts, _held + _failed, _deletedInRailOps, _missingInJmri, _unlinked);
        }
    }

    /** One field of one item, as merged. */
    static final class FieldPlan<J extends RollingStock, A, U extends SyncRequests.UpsertRow> {
        final FieldSpec<J, A, U> field;
        Merger.Outcome outcome;
        String jmriApi;
        String railOps;
        String jmriWrite;
        /** Set when the field cannot be converted; nothing is written either way. */
        String held;
        /** The value is on the engine model and the model's other engines disagree. */
        boolean modelConflict;
        /** The engine's model changes in this run; decided after the write. */
        boolean deferred;

        FieldPlan(FieldSpec<J, A, U> field) {
            this.field = field;
        }

        boolean writesJmri() {
            return held == null && !modelConflict && !deferred && outcome != null && outcome.writesJmri();
        }

        boolean writesRailOps() {
            return held == null && !modelConflict && !deferred && outcome != null && outcome.writesRailOps();
        }

        boolean agreed() {
            return held == null && !modelConflict && !deferred && outcome != null && !outcome.isAsk();
        }
    }

    /** One linked item, as merged. */
    static final class ItemPlan<J extends RollingStock, A, U extends SyncRequests.UpsertRow> {
        final String id;
        final TrackedItem tracked;
        final J item;
        final Map<FieldSpec<J, ?, ?>, String> values;
        final A api;
        final LookupMapper mapper;
        final List<FieldPlan<J, A, U>> fields = new ArrayList<>();
        String externalId;
        Map<FieldSpec<J, ?, ?>, String> after;
        boolean failed;

        ItemPlan(String id, TrackedItem tracked, J item, Map<FieldSpec<J, ?, ?>, String> values, A api,
                LookupMapper mapper) {
            this.id = id;
            this.tracked = tracked;
            this.item = item;
            this.values = values;
            this.api = api;
            this.mapper = mapper;
        }

        FieldPlan<J, A, U> get(FieldSpec<J, A, U> f) {
            for (FieldPlan<J, A, U> p : fields) {
                if (p.field == f) {
                    return p;
                }
            }
            return null;
        }

        boolean writesJmri() {
            return fields.stream().anyMatch(FieldPlan::writesJmri);
        }

        boolean writesRailOps() {
            return fields.stream().anyMatch(FieldPlan::writesRailOps);
        }
    }

    /** JMRI's side of a linked item. */
    private static final class Local<J extends RollingStock> {
        final J item;
        final Map<FieldSpec<J, ?, ?>, String> values;

        Local(J item, Map<FieldSpec<J, ?, ?>, String> values) {
            this.item = item;
            this.values = values;
        }
    }

    private final RailOpsClient _client;
    private final OperationsRoster _roster;
    private final SyncStateStore _store;
    private final boolean _commentSync;
    @CheckForNull
    private final ChangeTracker _tracker;
    private final Clock _clock;

    /**
     * @param client      the API client
     * @param roster      the JMRI roster
     * @param store       this profile's sync state
     * @param commentSync whether comments sync
     * @param tracker     JMRI's renumbers and deletes, or null when nothing is watching
     */
    public SyncEngine(RailOpsClient client, OperationsRoster roster, SyncStateStore store, boolean commentSync,
            @CheckForNull ChangeTracker tracker) {
        this(client, roster, store, commentSync, tracker, Clock.systemUTC());
    }

    SyncEngine(RailOpsClient client, OperationsRoster roster, SyncStateStore store, boolean commentSync,
            @CheckForNull ChangeTracker tracker, Clock clock) {
        _client = client;
        _roster = roster;
        _store = store;
        _commentSync = commentSync;
        _tracker = tracker;
        _clock = clock;
    }

    /**
     * Run one sync.
     *
     * @return what happened
     * @throws ApiException         if a call fails; the cursor stays where it was
     * @throws IOException          if the protocol is incompatible, the first reconcile has not
     *                              run, or the state cannot be saved
     * @throws InterruptedException if interrupted
     */
    public Result run() throws ApiException, IOException, InterruptedException {
        ReentrantLock lock = _store.getRunLock();
        lock.lockInterruptibly();
        try {
            return runLocked();
        } finally {
            lock.unlock();
        }
    }

    private Result runLocked() throws ApiException, IOException, InterruptedException {
        SyncModels.Handshake h = _client.handshake();
        if (!h.compatible) {
            throw new IOException(Bundle.getMessage("TestConnectionIncompatible",
                    RailOpsClient.PROTOCOL_VERSION, h.minSupportedProtocolVersion, h.protocolVersion));
        }
        SyncState state = _store.getState();
        if (state.getCursor() == null) {
            throw new IOException(Bundle.getMessage("SyncNeedsReconcile"));
        }
        if (_tracker != null && _tracker.applyPending(state)) {
            _store.save();
        }
        Result result = new Result();
        Map<EntityType, Map<String, ChangeKind>> changes = new HashMap<>();
        changes.put(EntityType.CAR, new HashMap<>());
        changes.put(EntityType.LOCOMOTIVE, new HashMap<>());
        long cursor = state.getCursor();
        try {
            cursor = pull(cursor, changes, result);
        } catch (CursorExpiredException e) {
            log.warn("RailOps change feed cursor {} has expired; merging every linked item", cursor);
            result._fullResync = true;
            changes.values().forEach(Map::clear);
            cursor = h.headSequence;
        }

        LookupMapper mapper = LookupMapper.fetch(_client, state.getInstallationId(), _roster.lookupUsage());
        sync(RosterKind.CARS, changes.get(EntityType.CAR), mapper, state, result);
        sync(RosterKind.LOCOMOTIVES, changes.get(EntityType.LOCOMOTIVE), mapper, state, result);
        state.setCursor(cursor);
        _store.save();

        sendConflicts(state);
        prune(state);
        if (_tracker != null) {
            _tracker.applyPending(state); // anything JMRI did during the run
        }
        _store.save();

        for (EntityType type : List.of(EntityType.CAR, EntityType.LOCOMOTIVE)) {
            for (TrackedItem t : state.getTracked(type).values()) {
                if (t.isDeletedInRailOps()) {
                    result._deletedInRailOps++;
                } else if (t.isMissingInJmri()) {
                    result._missingInJmri++;
                }
            }
        }
        result._openConflicts = (int) state.getConflicts().stream().filter(ConflictRecord::isOpen).count();
        state.setLastSyncUtc(now());
        state.setAccountName(h.accountName);
        _store.save();
        return result;
    }

    /** Read the feed from the cursor to the end. */
    private long pull(long since, Map<EntityType, Map<String, ChangeKind>> changes, Result result)
            throws ApiException, InterruptedException {
        long cursor = since;
        SyncModels.ChangesPage page;
        do {
            page = _client.getChanges(cursor, List.of(), RailOpsClient.MAX_CHANGES_LIMIT);
            for (SyncModels.Change c : page.changes) {
                Map<String, ChangeKind> byId = changes.get(c.entityType);
                if (byId != null && c.entityId != null) {
                    if (c.changeKind == ChangeKind.DELETED) {
                        byId.put(c.entityId, ChangeKind.DELETED);
                    } else {
                        byId.putIfAbsent(c.entityId, c.changeKind);
                    }
                }
            }
            result._changes += page.changes.size();
            if (page.nextCursor <= cursor && page.hasMore) {
                log.warn("RailOps change feed did not advance from {}; stopping this pull", cursor);
                break;
            }
            cursor = Math.max(cursor, page.nextCursor);
        } while (page.hasMore);
        return cursor;
    }

    private <J extends RollingStock, A, U extends SyncRequests.UpsertRow> void sync(RosterKind<J, A, U> kind,
            Map<String, ChangeKind> changes, LookupMapper mapper, SyncState state, Result result)
            throws ApiException, IOException, InterruptedException {
        Map<String, TrackedItem> tracked = state.getTracked(kind.getType());
        FieldContext ctx = new FieldContext(new Reconciler.PlanningResolver(mapper), _roster.isMetric());
        unlinkRemoved(kind, state, result);

        for (Map.Entry<String, ChangeKind> e : changes.entrySet()) {
            TrackedItem t = tracked.get(e.getKey());
            if (t == null) {
                if (e.getValue() != ChangeKind.DELETED) {
                    result._notLinked++;
                }
            } else if (e.getValue() == ChangeKind.DELETED && !t.isDeletedInRailOps()) {
                t.setDeletedInRailOps(true);
                dropOpenConflicts(state, e.getKey());
            }
        }

        Map<String, Local<J>> locals = new LinkedHashMap<>();
        Set<String> candidates = new HashSet<>();
        for (Map.Entry<String, TrackedItem> e : tracked.entrySet()) {
            TrackedItem t = e.getValue();
            if (t.isDeletedInRailOps()) {
                continue;
            }
            J item = kind.find(_roster, t.getExternalId());
            t.setMissingInJmri(item == null);
            if (item == null) {
                continue;
            }
            Local<J> local = new Local<>(item, kind.read(_roster, item));
            locals.put(e.getKey(), local);
            if (result._fullResync || changes.containsKey(e.getKey()) || t.isRecheck() || t.isLinkPending()
                    || t.isParked() || dirty(kind, e.getKey(), t, local.values, ctx, state)) {
                candidates.add(e.getKey());
            }
        }

        // an engine waiting on its model's other engines is merged again when one of them is
        FieldSpec<J, A, U> modelField = kind.getModel();
        if (modelField != null) {
            Set<String> models = new HashSet<>();
            candidates.forEach(id -> models.add(locals.get(id).values.get(modelField)));
            for (ConflictRecord c : state.getConflicts()) {
                Local<J> local = locals.get(c.getEntityId());
                if (c.isOpen() && c.getKind() == ConflictRecord.Kind.MODEL && c.getEntityType() == kind.getType()
                        && local != null && models.contains(local.values.get(modelField))) {
                    candidates.add(c.getEntityId());
                }
            }
        }

        // fetch the candidates and merge them
        List<ItemPlan<J, A, U>> plans = new ArrayList<>();
        List<String> ids = new ArrayList<>(candidates);
        for (int start = 0; start < ids.size(); start += RailOpsClient.MAX_FETCH_BATCH) {
            List<String> batch = ids.subList(start, Math.min(ids.size(), start + RailOpsClient.MAX_FETCH_BATCH));
            SyncModels.FetchResult<A> fetched = kind.fetch(_client, new ArrayList<>(batch));
            for (A a : fetched.items) {
                String id = kind.apiId(a);
                Local<J> local = locals.get(id);
                if (local != null) {
                    plans.add(merge(kind, id, tracked.get(id), local, a, mapper, ctx));
                }
            }
            for (String missing : fetched.missingIds) {
                TrackedItem t = tracked.get(missing);
                if (t != null) {
                    // no tombstone: unknown, never a delete
                    t.setProblem(Bundle.getMessage("SyncNotFoundInRailOps"));
                    t.setRecheck(false);
                    result._failed++;
                    result._problems.add(Bundle.getMessage("ReconcileFailureLine", t.getExternalId(),
                            t.getProblem()));
                }
            }
        }
        checkModels(kind, plans, locals, tracked);
        linkLookups(kind, plans, mapper, state.getInstallationId());

        for (int start = 0; start < plans.size(); start += RailOpsClient.MAX_UPSERT_BATCH) {
            List<ItemPlan<J, A, U>> batch = plans.subList(start, Math.min(plans.size(), start + RailOpsClient.MAX_UPSERT_BATCH));
            List<ItemPlan<J, A, U>> toSend = new ArrayList<>();
            List<U> rows = new ArrayList<>();
            for (ItemPlan<J, A, U> plan : batch) {
                writeJmri(kind, plan, ctx, result);
                if (plan.failed) {
                    continue;
                }
                boolean push = needsPush(plan);
                U row = push ? row(kind, plan, Integer.toString(rows.size())) : null;
                if (row != null) {
                    rows.add(row);
                    toSend.add(plan);
                } else {
                    finish(kind, plan, plan.api, false, state, result);
                }
            }
            if (!rows.isEmpty()) {
                List<SyncModels.UpsertRowResult<A>> results = send(kind, toSend, rows, state);
                for (int i = 0; i < toSend.size(); i++) {
                    pushed(kind, toSend.get(i), results.get(i), state, result);
                }
            }
            _store.save();
        }
    }

    /**
     * Send rows and return one result per row, in order. Rows the server refused because another
     * row holds their road number or external ID are sent once more, which settles a chain of
     * renumbers; rows still blocked by each other (a swap) are moved to temporary road numbers
     * and external IDs first, then sent again.
     */
    private <J extends RollingStock, A, U extends SyncRequests.UpsertRow> List<SyncModels.UpsertRowResult<A>> send(
            RosterKind<J, A, U> kind, List<ItemPlan<J, A, U>> plans, List<U> rows, SyncState state)
            throws ApiException, IOException, InterruptedException {
        List<SyncModels.UpsertRowResult<A>> results = upsert(kind, rows, state);
        List<Integer> blocked = blocked(results, null);
        if (blocked.isEmpty()) {
            return results;
        }
        resend(kind, rows, blocked, results, state);
        blocked = blocked(results, blocked);
        List<Integer> swap = swapping(kind, plans, rows, blocked);
        if (swap.isEmpty()) {
            return results;
        }

        List<U> parking = new ArrayList<>();
        for (int i : swap) {
            ItemPlan<J, A, U> plan = plans.get(i);
            U row = kind.newRow();
            row.clientRowId = Integer.toString(parking.size());
            row.id = plan.id;
            row.externalId = PARKED_PREFIX + plan.id;
            row.railroadId = kind.getRoad().readApi(plan.api);
            row.roadNumber = PARKED_PREFIX + plan.id;
            parking.add(row);
            plan.tracked.setParked(true);
        }
        _store.save(); // a crash from here on leaves the items marked, so the next run sends the real numbers
        List<SyncModels.UpsertRowResult<A>> parked = upsert(kind, parking, state);
        List<Integer> parkedOk = new ArrayList<>();
        for (int k = 0; k < swap.size(); k++) {
            ItemPlan<J, A, U> plan = plans.get(swap.get(k));
            if (succeeded(parked.get(k))) {
                plan.tracked.setLinkedAs(PARKED_PREFIX + plan.id);
                parkedOk.add(swap.get(k));
            } else {
                plan.tracked.setParked(false);
            }
        }
        _store.save();
        resend(kind, rows, parkedOk, results, state);
        return results;
    }

    private <J extends RollingStock, A, U extends SyncRequests.UpsertRow> List<SyncModels.UpsertRowResult<A>> upsert(
            RosterKind<J, A, U> kind, List<U> rows, SyncState state) throws ApiException, InterruptedException {
        SyncModels.UpsertResult<A> response = kind.upsert(_client, state.getInstallationId(), rows);
        Map<String, SyncModels.UpsertRowResult<A>> byRow = new HashMap<>();
        for (SyncModels.UpsertRowResult<A> r : response.rows) {
            byRow.put(r.clientRowId, r);
        }
        List<SyncModels.UpsertRowResult<A>> results = new ArrayList<>();
        for (U row : rows) {
            results.add(byRow.get(row.clientRowId));
        }
        return results;
    }

    /** Send some of the rows again and put their new results in place. */
    private <J extends RollingStock, A, U extends SyncRequests.UpsertRow> void resend(RosterKind<J, A, U> kind,
            List<U> rows, List<Integer> which, List<SyncModels.UpsertRowResult<A>> results, SyncState state)
            throws ApiException, InterruptedException {
        if (which.isEmpty()) {
            return;
        }
        List<U> again = new ArrayList<>();
        for (int i : which) {
            U row = rows.get(i);
            row.clientRowId = Integer.toString(again.size());
            again.add(row);
        }
        List<SyncModels.UpsertRowResult<A>> second = upsert(kind, again, state);
        for (int k = 0; k < which.size(); k++) {
            results.set(which.get(k), second.get(k));
        }
    }

    /** @return the rows refused because another item holds their road number or external ID */
    private static <A> List<Integer> blocked(List<SyncModels.UpsertRowResult<A>> results,
            @CheckForNull List<Integer> among) {
        List<Integer> out = new ArrayList<>();
        for (int i = 0; i < results.size(); i++) {
            SyncModels.UpsertRowResult<A> r = results.get(i);
            String code = r == null || r.error == null ? null : r.error.code;
            if ((among == null || among.contains(i)) && !succeeded(r)
                    && (ROAD_NUMBER_IN_USE.equals(code) || LINK_MISMATCH.equals(code))) {
                out.add(i);
            }
        }
        return out;
    }

    /**
     * @return the blocked rows held up only by other blocked rows: each one's road number or
     *         external ID is what RailOps still has for another of them
     */
    private static <J extends RollingStock, A, U extends SyncRequests.UpsertRow> List<Integer> swapping(
            RosterKind<J, A, U> kind, List<ItemPlan<J, A, U>> plans, List<U> rows, List<Integer> blocked) {
        List<Integer> members = new ArrayList<>(blocked);
        boolean changed = true;
        while (changed) {
            changed = false;
            for (Iterator<Integer> it = members.iterator(); it.hasNext();) {
                int i = it.next();
                U row = rows.get(i);
                boolean heldByMember = false;
                for (int j : members) {
                    if (i == j) {
                        continue;
                    }
                    ItemPlan<J, A, U> other = plans.get(j);
                    String otherRoad = kind.getRoad().readApi(other.api);
                    String otherNumber = kind.getNumber().readApi(other.api);
                    String otherLink = other.tracked.getLinkedAs() != null ? other.tracked.getLinkedAs()
                            : other.tracked.getExternalId();
                    if ((Objects.equals(row.railroadId, otherRoad) && Objects.equals(row.roadNumber, otherNumber))
                            || Objects.equals(row.externalId, otherLink)) {
                        heldByMember = true;
                        break;
                    }
                }
                if (!heldByMember) {
                    it.remove();
                    changed = true;
                }
            }
        }
        return members;
    }

    private static boolean succeeded(@CheckForNull SyncModels.UpsertRowResult<?> r) {
        return r != null && r.outcome != RowOutcome.FAILED && r.outcome != RowOutcome.UNKNOWN;
    }

    /** Remove the links of items deleted in JMRI and stop tracking them. RailOps keeps the items. */
    private <J extends RollingStock, A, U extends SyncRequests.UpsertRow> void unlinkRemoved(RosterKind<J, A, U> kind,
            SyncState state, Result result) throws ApiException, IOException, InterruptedException {
        Map<String, TrackedItem> tracked = state.getTracked(kind.getType());
        Set<String> removed = new HashSet<>();
        tracked.forEach((id, t) -> {
            if (t.isRemovedInJmri()) {
                removed.add(id);
            }
        });
        if (removed.isEmpty()) {
            return;
        }
        for (SyncModels.Link link : _client.getAllLinks(state.getInstallationId(), kind.getType())) {
            if (removed.contains(link.entityId)) {
                _client.deleteLink(link.id);
            }
        }
        for (String id : removed) {
            tracked.remove(id);
            dropOpenConflicts(state, id);
            result._unlinked++;
        }
        _store.save();
    }

    // ---- merge ----

    /**
     * @return true when a JMRI value differs from the shadow, or a field has no agreed value
     *         and no open conflict already records JMRI's current value
     */
    private <J extends RollingStock, A, U extends SyncRequests.UpsertRow> boolean dirty(RosterKind<J, A, U> kind,
            String id, TrackedItem t, Map<FieldSpec<J, ?, ?>, String> values, FieldContext ctx, SyncState state) {
        for (FieldSpec<J, A, U> f : kind.getFields()) {
            if (f.isComment() && !_commentSync) {
                continue;
            }
            String api;
            try {
                api = f.toApi(values.get(f), ctx);
            } catch (FieldValueException e) {
                return true;
            }
            ConflictRecord open = openConflict(state, id, f.getName());
            if (open != null && Objects.equals(open.getJmriValue(), api)) {
                continue;
            }
            if (!t.getShadow().containsKey(f.getName()) || !Objects.equals(api, t.getShadow().get(f.getName()))) {
                return true;
            }
        }
        return false;
    }

    private <J extends RollingStock, A, U extends SyncRequests.UpsertRow> ItemPlan<J, A, U> merge(
            RosterKind<J, A, U> kind, String id, TrackedItem t, Local<J> local, A a, LookupMapper mapper,
            FieldContext ctx) {
        ItemPlan<J, A, U> plan = new ItemPlan<>(id, t, local.item, local.values, a, mapper);
        boolean modelChanges = false;
        for (FieldSpec<J, A, U> f : kind.getFields()) {
            if (f.isComment() && !_commentSync) {
                continue;
            }
            FieldPlan<J, A, U> p = new FieldPlan<>(f);
            plan.fields.add(p);
            p.railOps = f.readApi(a);
            if (t.isParked() && f.isIdentity() && t.getShadow().containsKey(f.getName())) {
                p.railOps = t.getShadow().get(f.getName()); // RailOps has a temporary number
            }
            String jmriValue = local.values.get(f);
            try {
                p.jmriApi = f.toApi(jmriValue, ctx);
            } catch (FieldValueException e) {
                p.held = Reconciler.holdReason(e);
                continue;
            }
            p.outcome = Merger.merge(f.getOwner(), t.getShadow().containsKey(f.getName()),
                    t.getShadow().get(f.getName()), p.jmriApi, p.railOps);
            if (p.outcome.writesJmri()) {
                try {
                    if (f.getLookupType() == null) {
                        p.jmriWrite = f.toJmri(p.railOps, ctx);
                    } else if (p.railOps != null) {
                        p.jmriWrite = Reconciler.lookupWrite(mapper, ctx, f, jmriValue, p.railOps);
                    }
                } catch (FieldValueException e) {
                    p.held = Reconciler.holdReason(e);
                    continue;
                }
                if (f == kind.getModel() && !Objects.equals(p.jmriWrite, jmriValue)) {
                    modelChanges = true;
                }
            }
        }
        if (modelChanges) {
            for (FieldPlan<J, A, U> p : plan.fields) {
                if (p.field.isOnModel() && p.held == null) {
                    p.deferred = true;
                }
            }
        }
        return plan;
    }

    /**
     * A RailOps value for an on-model field is written to the JMRI model only when every
     * linked locomotive of that model has the same RailOps value. The RailOps value of an item
     * not merged in this run is its shadow; one with no agreed value counts as different.
     */
    private <J extends RollingStock, A, U extends SyncRequests.UpsertRow> void checkModels(RosterKind<J, A, U> kind,
            List<ItemPlan<J, A, U>> plans, Map<String, Local<J>> locals, Map<String, TrackedItem> tracked) {
        FieldSpec<J, A, U> modelField = kind.getModel();
        if (modelField == null) {
            return;
        }
        Map<String, ItemPlan<J, A, U>> planById = new HashMap<>();
        plans.forEach(p -> planById.put(p.id, p));
        for (FieldSpec<J, A, U> f : kind.getFields()) {
            if (!f.isOnModel()) {
                continue;
            }
            for (ItemPlan<J, A, U> plan : plans) {
                FieldPlan<J, A, U> p = plan.get(f);
                if (p == null || !p.writesJmri()) {
                    continue;
                }
                String model = plan.values.get(modelField);
                boolean agree = model != null;
                for (Map.Entry<String, Local<J>> e : locals.entrySet()) {
                    if (!agree) {
                        break;
                    }
                    if (!Objects.equals(model, e.getValue().values.get(modelField))) {
                        continue;
                    }
                    ItemPlan<J, A, U> other = planById.get(e.getKey());
                    String value;
                    if (other != null) {
                        FieldPlan<J, A, U> op = other.get(f);
                        value = op == null ? null : op.railOps;
                    } else {
                        Map<String, String> shadow = tracked.get(e.getKey()).getShadow();
                        if (!shadow.containsKey(f.getName())) {
                            agree = false;
                            break;
                        }
                        value = shadow.get(f.getName());
                    }
                    agree = Objects.equals(value, p.railOps);
                }
                if (!agree) {
                    p.modelConflict = true;
                }
            }
        }
    }

    /** Register and link RailOps lookups that will be written into JMRI. */
    private <J extends RollingStock, A, U extends SyncRequests.UpsertRow> void linkLookups(RosterKind<J, A, U> kind,
            List<ItemPlan<J, A, U>> plans, LookupMapper mapper, String installationId)
            throws ApiException, InterruptedException {
        Map<String, SyncRequests.LinkUpsertItem> links = new LinkedHashMap<>();
        for (ItemPlan<J, A, U> plan : plans) {
            for (FieldPlan<J, A, U> p : plan.fields) {
                if (p.writesJmri() && p.field.getLookupType() != null) {
                    Reconciler.addLookupLink(links, mapper, p.field.getLookupType(), p.jmriWrite, p.railOps);
                }
            }
        }
        List<SyncRequests.LinkUpsertItem> all = new ArrayList<>(links.values());
        for (int start = 0; start < all.size(); start += RailOpsClient.MAX_FETCH_BATCH) {
            _client.upsertLinks(installationId, all.subList(start, Math.min(all.size(), start + RailOpsClient.MAX_FETCH_BATCH)));
        }
    }

    // ---- apply ----

    private <J extends RollingStock, A, U extends SyncRequests.UpsertRow> void writeJmri(RosterKind<J, A, U> kind,
            ItemPlan<J, A, U> plan, FieldContext ctx, Result result) {
        Map<FieldSpec<J, ?, ?>, String> values = new LinkedHashMap<>();
        for (FieldPlan<J, A, U> p : plan.fields) {
            if (p.writesJmri()) {
                values.put(p.field, p.jmriWrite);
            }
        }
        if (!values.isEmpty()) {
            try {
                if (_tracker != null) {
                    _tracker.engineWrite(plan.item, () -> kind.write(_roster, plan.item, values));
                } else {
                    kind.write(_roster, plan.item, values);
                }
            } catch (OperationsRoster.RenumberCollisionException e) {
                plan.failed = true;
                plan.tracked.setProblem(Bundle.getMessage("ReconcileHeldJmriTaken", e.getId()));
                plan.tracked.setRecheck(false);
                result._failed++;
                result._problems.add(Bundle.getMessage("ReconcileFailureLine", plan.tracked.getExternalId(),
                        plan.tracked.getProblem()));
                return;
            }
            result._updatedInJmri++;
        }
        plan.after = values.isEmpty() ? plan.values : kind.read(_roster, plan.item);
        plan.externalId = plan.item.getId();
        // the model changed: its length and hp only agree if they already match RailOps
        for (FieldPlan<J, A, U> p : plan.fields) {
            if (p.deferred) {
                p.deferred = false;
                try {
                    p.jmriApi = p.field.toApi(plan.after.get(p.field), ctx);
                } catch (FieldValueException e) {
                    p.held = Reconciler.holdReason(e);
                    continue;
                }
                plan.tracked.getShadow().remove(p.field.getName());
                p.outcome = Merger.merge(p.field.getOwner(), false, null, p.jmriApi, p.railOps);
                if (p.outcome != Merger.Outcome.SAME) {
                    p.modelConflict = true;
                }
            }
        }
    }

    private static boolean needsPush(ItemPlan<?, ?, ?> plan) {
        return plan.writesRailOps() || relinkNeeded(plan) || fingerprintChanged(plan);
    }

    /**
     * True when the JMRI item no longer has the fingerprint RailOps' link records, for example
     * after RailOps values were written to it. The row is sent anyway so the link keeps a
     * fingerprint a renumber made while the add-on is off can be paired by.
     */
    private static boolean fingerprintChanged(ItemPlan<?, ?, ?> plan) {
        return plan.after != null && !Fingerprint.of(plan.after).equals(plan.tracked.getFingerprint());
    }

    @CheckForNull
    private <J extends RollingStock, A, U extends SyncRequests.UpsertRow> U row(RosterKind<J, A, U> kind,
            ItemPlan<J, A, U> plan, String clientRowId) {
        FieldPlan<J, A, U> road = plan.get(kind.getRoad());
        FieldPlan<J, A, U> number = plan.get(kind.getNumber());
        String roadId = finalApi(road);
        String roadNumber = finalApi(number);
        if (roadId == null || roadNumber == null) {
            return null; // held: the road is not mapped, so nothing can be sent
        }
        U row = kind.newRow();
        row.clientRowId = clientRowId;
        row.id = plan.id;
        row.externalId = plan.externalId;
        row.externalFingerprint = Fingerprint.of(plan.after);
        row.railroadId = roadId;
        row.roadNumber = roadNumber;
        for (FieldPlan<J, A, U> p : plan.fields) {
            if (p.writesRailOps() && !p.field.isIdentity()) {
                p.field.writeApi(row, p.jmriApi);
            }
        }
        return row;
    }

    @CheckForNull
    private static String finalApi(@CheckForNull FieldPlan<?, ?, ?> p) {
        if (p == null || p.held != null) {
            return null;
        }
        return p.writesRailOps() ? p.jmriApi : p.railOps;
    }

    private <J extends RollingStock, A, U extends SyncRequests.UpsertRow> void pushed(RosterKind<J, A, U> kind,
            ItemPlan<J, A, U> plan, @CheckForNull SyncModels.UpsertRowResult<A> r, SyncState state, Result result) {
        if (r != null && r.outcome != RowOutcome.FAILED && r.outcome != RowOutcome.UNKNOWN) {
            if (plan.writesRailOps()) {
                result._updatedInRailOps++;
            }
            finish(kind, plan, r.item != null ? r.item : plan.api, true, state, result);
            return;
        }
        String code = r == null || r.error == null ? null : r.error.code;
        if ("Sync.RowLinkedItemDeleted".equals(code)) { // NOI18N
            plan.tracked.setDeletedInRailOps(true);
            plan.tracked.setRecheck(false);
            dropOpenConflicts(state, plan.id);
            return;
        }
        // JMRI was written: keep what now agrees, and send the rest again next time
        finish(kind, plan, plan.api, false, state, result);
        String message = r == null ? Bundle.getMessage("ReconcileNoResult")
                : r.error == null ? String.valueOf(r.outcome)
                : r.error.name != null ? r.error.name : r.error.code;
        plan.tracked.setProblem(message);
        result._failed++;
        result._problems.add(Bundle.getMessage("ReconcileFailureLine", plan.externalId, message));
    }

    /** @return true when RailOps' link does not yet have the item's current JMRI ID */
    private static boolean relinkNeeded(ItemPlan<?, ?, ?> plan) {
        return plan.tracked.isLinkPending() || !Objects.equals(plan.externalId, plan.tracked.getExternalId());
    }

    /**
     * Record the item's new shadows and conflicts.
     *
     * @param after  RailOps' item after the run
     * @param pushed true when RailOps accepted the JMRI values
     */
    private <J extends RollingStock, A, U extends SyncRequests.UpsertRow> void finish(RosterKind<J, A, U> kind,
            ItemPlan<J, A, U> plan, A after, boolean pushed, SyncState state, Result result) {
        TrackedItem t = plan.tracked;
        List<String> held = new ArrayList<>();
        for (FieldPlan<J, A, U> p : plan.fields) {
            String name = p.field.getName();
            if (p.held != null) {
                held.add(p.held);
                continue;
            }
            if (p.modelConflict) {
                openConflict(kind, plan, p, ConflictRecord.Kind.MODEL, state, result);
                continue;
            }
            if (p.outcome.isAsk()) {
                openConflict(kind, plan, p, p.outcome == Merger.Outcome.ASK_NEGOTIATED
                        ? ConflictRecord.Kind.NEGOTIATED : ConflictRecord.Kind.UNDECIDED, state, result);
                continue;
            }
            if (p.writesRailOps() && !pushed) {
                continue;
            }
            if (p.field.isIdentity() && t.isParked() && !pushed) {
                continue; // RailOps has a temporary number, not an agreed one
            }
            t.getShadow().put(name, p.field.readApi(after));
            ConflictRecord open = openConflict(state, plan.id, name);
            if (open != null) {
                state.getConflicts().remove(open); // the sides agree again; it was never sent
            }
            if (p.outcome == Merger.Outcome.RAILOPS_WINS || p.outcome == Merger.Outcome.JMRI_WINS) {
                ConflictRecord c = newConflict(kind, plan, p, ConflictRecord.Kind.OWNER);
                c.setWinningSide(p.outcome == Merger.Outcome.RAILOPS_WINS ? WinningSide.RAILOPS : WinningSide.EXTERNAL);
                c.setResolvedUtc(c.getDetectedUtc());
                state.getConflicts().add(c);
                result._conflicts++;
            }
        }
        if (pushed) {
            t.setExternalId(plan.externalId);
            t.linkConfirmed();
            t.setParked(false);
            t.setFingerprint(Fingerprint.of(plan.after));
        } else if (plan.externalId != null) {
            t.renumbered(plan.externalId);
        }
        t.setRecheck(false);
        t.setProblem(held.isEmpty() ? null : String.join(" ", held));
        if (!held.isEmpty()) {
            result._held++;
            result._problems.add(Bundle.getMessage("ReconcileFailureLine", t.getExternalId(), t.getProblem()));
        }
    }

    // ---- conflicts ----

    /** Add or refresh the open conflict for a field. */
    private <J extends RollingStock, A, U extends SyncRequests.UpsertRow> void openConflict(RosterKind<J, A, U> kind,
            ItemPlan<J, A, U> plan, FieldPlan<J, A, U> p, ConflictRecord.Kind conflictKind, SyncState state,
            Result result) {
        ConflictRecord open = openConflict(state, plan.id, p.field.getName());
        if (open != null) {
            ConflictRecord fresh = newConflict(kind, plan, p, conflictKind);
            open.setKind(conflictKind);
            open.setExternalId(fresh.getExternalId());
            open.setJmriValue(fresh.getJmriValue());
            open.setRailOpsValue(fresh.getRailOpsValue());
            open.setJmriDisplay(fresh.getJmriDisplay());
            open.setRailOpsDisplay(fresh.getRailOpsDisplay());
            return;
        }
        state.getConflicts().add(newConflict(kind, plan, p, conflictKind));
        result._conflicts++;
    }

    private <J extends RollingStock, A, U extends SyncRequests.UpsertRow> ConflictRecord newConflict(
            RosterKind<J, A, U> kind, ItemPlan<J, A, U> plan, FieldPlan<J, A, U> p, ConflictRecord.Kind conflictKind) {
        ConflictRecord c = new ConflictRecord();
        c.setId(UUID.randomUUID().toString());
        c.setEntityType(kind.getType());
        c.setEntityId(plan.id);
        c.setExternalId(plan.externalId != null ? plan.externalId : plan.tracked.getExternalId());
        c.setFieldName(p.field.getName());
        c.setKind(conflictKind);
        c.setJmriValue(p.jmriApi);
        c.setRailOpsValue(p.railOps);
        FieldSpec<J, A, U> f = p.field;
        c.setJmriDisplay(f.getLookupType() != null ? plan.values.get(f) : p.jmriApi);
        c.setRailOpsDisplay(lookupLabel(plan.mapper, f, p.railOps));
        c.setDetectedUtc(now());
        return c;
    }

    @CheckForNull
    private static String lookupLabel(LookupMapper mapper, FieldSpec<?, ?, ?> f, @CheckForNull String railOps) {
        if (railOps == null || f.getLookupType() == null) {
            return railOps;
        }
        LookupMapper.Lookup l = mapper.getLookup(f.getLookupType(), railOps);
        return l == null ? railOps : l.getLabel();
    }

    @CheckForNull
    private static ConflictRecord openConflict(SyncState state, String entityId, String fieldName) {
        for (ConflictRecord c : state.getConflicts()) {
            if (c.isOpen() && entityId.equals(c.getEntityId()) && fieldName.equals(c.getFieldName())) {
                return c;
            }
        }
        return null;
    }

    private static void dropOpenConflicts(SyncState state, String entityId) {
        state.getConflicts().removeIf(c -> c.isOpen() && entityId.equals(c.getEntityId()));
    }

    /**
     * The user's choice for an open conflict. The shadow is set to the losing side's value, so
     * the next run sees only the winning side as changed and copies it across. The resolved
     * conflict is sent to RailOps on the next run. Waits for a running sync, so call it off the
     * EDT (a run writes to JMRI on the EDT while it holds the lock).
     *
     * @param conflictId the conflict
     * @param side       the side to keep
     * @throws IOException if the state cannot be saved
     */
    public void resolveConflict(String conflictId, WinningSide side) throws IOException {
        if (side != WinningSide.RAILOPS && side != WinningSide.EXTERNAL) {
            throw new IllegalArgumentException("choose RailOps or JMRI: " + side);
        }
        ReentrantLock lock = _store.getRunLock();
        lock.lock();
        try {
            resolveLocked(conflictId, side);
        } finally {
            lock.unlock();
        }
    }

    private void resolveLocked(String conflictId, WinningSide side) throws IOException {
        SyncState state = _store.getState();
        ConflictRecord c = state.getConflicts().stream().filter(x -> x.getId().equals(conflictId) && x.isOpen())
                .findFirst().orElseThrow(() -> new IllegalArgumentException("no open conflict " + conflictId));
        TrackedItem t = state.getTracked(c.getEntityType()).get(c.getEntityId());
        if (t != null) {
            t.getShadow().put(c.getFieldName(), side == WinningSide.RAILOPS ? c.getJmriValue() : c.getRailOpsValue());
            t.setRecheck(true);
        }
        c.setWinningSide(side);
        c.setResolvedUtc(now());
        c.setSent(false);
        _store.save();
    }

    private void sendConflicts(SyncState state) throws ApiException, InterruptedException {
        List<ConflictRecord> unsent = new ArrayList<>();
        for (ConflictRecord c : state.getConflicts()) {
            if (!c.isOpen() && !c.isSent()) {
                unsent.add(c);
            }
        }
        for (int start = 0; start < unsent.size(); start += RailOpsClient.MAX_UPSERT_BATCH) {
            List<ConflictRecord> batch = unsent.subList(start, Math.min(unsent.size(), start + RailOpsClient.MAX_UPSERT_BATCH));
            List<SyncRequests.ConflictRecordItem> items = new ArrayList<>();
            for (ConflictRecord c : batch) {
                SyncRequests.ConflictRecordItem i = new SyncRequests.ConflictRecordItem();
                i.id = c.getId();
                i.entityType = c.getEntityType();
                i.entityId = c.getEntityId();
                i.fieldName = c.getFieldName();
                i.winningSide = c.getWinningSide();
                i.winningValue = clip(c.getWinningDisplay());
                i.losingValue = clip(c.getLosingDisplay());
                i.detectedUtc = c.getDetectedUtc();
                i.resolvedUtc = c.getResolvedUtc();
                items.add(i);
            }
            _client.recordConflicts(state.getInstallationId(), items);
            batch.forEach(c -> c.setSent(true));
        }
    }

    @CheckForNull
    private static String clip(@CheckForNull String s) {
        int max = 2000; // SyncConflict.ValueMaxLength
        return s == null || s.length() <= max ? s : s.substring(0, max);
    }

    /** Keep every open or unsent conflict, and the newest closed ones. */
    private static void prune(SyncState state) {
        int closed = 0;
        for (ConflictRecord c : state.getConflicts()) {
            if (!c.isOpen() && c.isSent()) {
                closed++;
            }
        }
        Iterator<ConflictRecord> it = state.getConflicts().iterator();
        while (closed > KEEP_CLOSED_CONFLICTS && it.hasNext()) {
            ConflictRecord c = it.next();
            if (!c.isOpen() && c.isSent()) {
                it.remove();
                closed--;
            }
        }
    }

    // ---- deletes ----

    /**
     * Settle an item RailOps deleted: delete it in JMRI too, or keep it there unlinked. Either
     * way the link is removed, so the item is no longer synced. Call it off the EDT.
     *
     * @param type         {@link EntityType#CAR} or {@link EntityType#LOCOMOTIVE}
     * @param railOpsId    the deleted item
     * @param deleteInJmri true to delete the JMRI item as well
     * @throws ApiException         if the link cannot be removed
     * @throws IOException          if the state cannot be saved
     * @throws InterruptedException if interrupted
     */
    public void settleDeleted(EntityType type, String railOpsId, boolean deleteInJmri)
            throws ApiException, IOException, InterruptedException {
        ReentrantLock lock = _store.getRunLock();
        lock.lockInterruptibly();
        try {
            settleLocked(type, railOpsId, deleteInJmri);
        } finally {
            lock.unlock();
        }
    }

    private void settleLocked(EntityType type, String railOpsId, boolean deleteInJmri)
            throws ApiException, IOException, InterruptedException {
        SyncState state = _store.getState();
        TrackedItem t = state.getTracked(type).get(railOpsId);
        if (t == null || !t.isDeletedInRailOps()) {
            throw new IllegalArgumentException("not deleted in RailOps: " + railOpsId);
        }
        for (SyncModels.Link link : _client.getAllLinks(state.getInstallationId(), type)) {
            if (railOpsId.equals(link.entityId)) {
                _client.deleteLink(link.id);
            }
        }
        if (deleteInJmri) {
            if (type == EntityType.CAR) {
                deleteJmri(RosterKind.CARS, t.getExternalId());
            } else {
                deleteJmri(RosterKind.LOCOMOTIVES, t.getExternalId());
            }
        }
        state.getTracked(type).remove(railOpsId);
        dropOpenConflicts(state, railOpsId);
        _store.save();
    }

    private <J extends RollingStock> void deleteJmri(RosterKind<J, ?, ?> kind, String externalId) {
        J item = kind.find(_roster, externalId);
        if (item != null) {
            kind.delete(_roster, item);
        }
    }

    private String now() {
        return Instant.now(_clock).toString();
    }

    /**
     * @param problems lines from {@link Result#getProblems()}
     * @return the lines joined for a dialog, at most 20
     */
    public static String describe(List<String> problems) {
        StringJoiner j = new StringJoiner("\n");
        problems.stream().limit(20).forEach(j::add);
        if (problems.size() > 20) {
            j.add(Bundle.getMessage("SyncMoreProblems", problems.size() - 20));
        }
        return j.toString();
    }

    private static final Logger log = LoggerFactory.getLogger(SyncEngine.class);
}
