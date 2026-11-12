package jmri.jmrit.railops.engine;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import javax.annotation.CheckForNull;

import jmri.jmrit.operations.rollingstock.RollingStock;
import jmri.jmrit.railops.api.model.SyncModels;
import jmri.jmrit.railops.api.model.SyncRequests;
import jmri.jmrit.railops.fields.FieldSpec;

/**
 * One row of the first-run reconcile: a JMRI item, a RailOps item, or a pair of them, with what
 * the user chose to do.
 *
 * @param <J> the JMRI item
 * @param <A> the RailOps response
 * @param <U> the RailOps upsert row
 */
public final class ReconcileItem<J extends RollingStock, A, U extends SyncRequests.UpsertRow> {

    public enum Status {
        /** Already linked; nothing to approve. Its shadow is seeded if the profile has none. */
        LINKED,
        /** Same railroad and road number on both sides, neither linked. */
        MATCH,
        /** In JMRI only. */
        JMRI_ONLY,
        /** In RailOps only. */
        RAILOPS_ONLY,
        /** Cannot be matched or created until something is fixed; see the hold reasons. */
        HELD
    }

    public enum Action {
        MATCH,
        CREATE_IN_RAILOPS,
        CREATE_IN_JMRI,
        SKIP
    }

    /** What happens to one field of a matched pair. */
    public enum Resolution {
        SAME,
        /** RailOps has no value: the JMRI value is sent. */
        TO_RAILOPS,
        /** JMRI has no value, or RailOps owns the field: the RailOps value is written to JMRI. */
        TO_JMRI,
        /**
         * Left as it is on both sides: a comment that differs (the user decides later), a
         * value JMRI keeps on the engine model, or a value that cannot be converted.
         */
        KEEP_BOTH
    }

    /** One field of a matched or linked pair. */
    public static final class FieldDiff<J extends RollingStock, A, U extends SyncRequests.UpsertRow> {
        private final FieldSpec<J, A, U> _field;
        private final String _jmriValue;
        private final String _railOpsLabel;
        private final String _railOpsValue;
        private final String _jmriApiValue;
        private final String _jmriWrite;
        private final Resolution _resolution;

        FieldDiff(FieldSpec<J, A, U> field, @CheckForNull String jmriValue, @CheckForNull String jmriApiValue,
                @CheckForNull String railOpsValue, @CheckForNull String railOpsLabel,
                Resolution resolution, @CheckForNull String jmriWrite) {
            _field = field;
            _jmriValue = jmriValue;
            _jmriApiValue = jmriApiValue;
            _railOpsValue = railOpsValue;
            _railOpsLabel = railOpsLabel;
            _resolution = resolution;
            _jmriWrite = jmriWrite;
        }

        public FieldSpec<J, A, U> getField() {
            return _field;
        }

        /** @return the JMRI value as JMRI shows it */
        @CheckForNull
        public String getJmriValue() {
            return _jmriValue;
        }

        /** @return the RailOps value for display (a lookup's label rather than its ID) */
        @CheckForNull
        public String getRailOpsLabel() {
            return _railOpsLabel;
        }

        /** @return the RailOps value in RailOps form */
        @CheckForNull
        public String getRailOpsValue() {
            return _railOpsValue;
        }

        /** @return the JMRI value in RailOps form, sent when the resolution is {@link Resolution#TO_RAILOPS} */
        @CheckForNull
        public String getJmriApiValue() {
            return _jmriApiValue;
        }

        /** @return the value written to JMRI when the resolution is {@link Resolution#TO_JMRI} */
        @CheckForNull
        public String getJmriWrite() {
            return _jmriWrite;
        }

        public Resolution getResolution() {
            return _resolution;
        }
    }

    private Status _status;
    private final String _jmriId;
    private final J _jmri;
    private final Map<FieldSpec<J, ?, ?>, String> _jmriValues;
    private final String _fingerprint;
    private A _api;
    private String _apiLabel;
    private final SyncModels.Link _link;
    private final List<String> _holdReasons = new ArrayList<>();
    private final List<String> _notes = new ArrayList<>();
    private final List<FieldDiff<J, A, U>> _diffs = new ArrayList<>();
    private final Map<FieldSpec<J, A, U>, String> _apiValues = new LinkedHashMap<>();
    private final Map<FieldSpec<J, A, U>, String> _jmriCreateValues = new LinkedHashMap<>();
    private Action _action = Action.SKIP;

    // set while applying a CREATE_IN_JMRI row
    private J _created;
    private String _createdId;
    private String _createdFingerprint;
    private final Set<FieldSpec<J, A, U>> _written = new LinkedHashSet<>();

    ReconcileItem(Status status, @CheckForNull J jmri, @CheckForNull String jmriId,
            @CheckForNull Map<FieldSpec<J, ?, ?>, String> jmriValues, @CheckForNull String fingerprint,
            @CheckForNull A api, @CheckForNull String apiLabel, @CheckForNull SyncModels.Link link) {
        _status = status;
        _jmri = jmri;
        _jmriId = jmriId;
        _jmriValues = jmriValues == null ? Map.of() : jmriValues;
        _fingerprint = fingerprint;
        _api = api;
        _apiLabel = apiLabel;
        _link = link;
    }

    public Status getStatus() {
        return _status;
    }

    void setStatus(Status status) {
        _status = status;
    }

    /** @return the JMRI item, or null for a RailOps-only item */
    @CheckForNull
    public J getJmri() {
        return _jmri;
    }

    /** @return the JMRI operations ID (road + number), or null for a RailOps-only item */
    @CheckForNull
    public String getJmriId() {
        return _jmriId;
    }

    /** @return the JMRI item's normalized values by field; empty for a RailOps-only item */
    public Map<FieldSpec<J, ?, ?>, String> getJmriValues() {
        return Collections.unmodifiableMap(_jmriValues);
    }

    @CheckForNull
    String getFingerprint() {
        return _fingerprint;
    }

    /** @return the RailOps item, or null for a JMRI-only item */
    @CheckForNull
    public A getApi() {
        return _api;
    }

    /** @return the RailOps item's reporting mark and number, or null */
    @CheckForNull
    public String getApiLabel() {
        return _apiLabel;
    }

    void setApi(A api, String apiLabel) {
        _api = api;
        _apiLabel = apiLabel;
    }

    /** @return the existing roster link, or null */
    @CheckForNull
    public SyncModels.Link getLink() {
        return _link;
    }

    /** @return why the item is held; empty unless {@link Status#HELD} */
    public List<String> getHoldReasons() {
        return Collections.unmodifiableList(_holdReasons);
    }

    void hold(String reason) {
        _status = Status.HELD;
        if (!_holdReasons.contains(reason)) {
            _holdReasons.add(reason);
        }
    }

    /** @return things worth knowing that do not hold the item */
    public List<String> getNotes() {
        return Collections.unmodifiableList(_notes);
    }

    void note(String note) {
        _notes.add(note);
    }

    /** @return field by field comparison for a matched or linked pair */
    public List<FieldDiff<J, A, U>> getDiffs() {
        return Collections.unmodifiableList(_diffs);
    }

    void addDiff(FieldDiff<J, A, U> diff) {
        _diffs.add(diff);
    }

    /** @return the JMRI values in RailOps form, including road and number */
    Map<FieldSpec<J, A, U>, String> getApiValues() {
        return _apiValues;
    }

    /** @return for a RailOps-only item, the values to create it with in JMRI, including road and number */
    public Map<FieldSpec<J, A, U>, String> getJmriCreateValues() {
        return Collections.unmodifiableMap(_jmriCreateValues);
    }

    Map<FieldSpec<J, A, U>, String> jmriCreateValues() {
        return _jmriCreateValues;
    }

    /**
     * @return what the user can choose for this item
     */
    public List<Action> getAllowedActions() {
        switch (_status) {
            case MATCH:
                return List.of(Action.MATCH, Action.SKIP);
            case JMRI_ONLY:
                return List.of(Action.CREATE_IN_RAILOPS, Action.SKIP);
            case RAILOPS_ONLY:
                return List.of(Action.CREATE_IN_JMRI, Action.SKIP);
            default:
                return List.of(Action.SKIP);
        }
    }

    public Action getAction() {
        return _action;
    }

    /**
     * @param action one of {@link #getAllowedActions()}
     */
    public void setAction(Action action) {
        if (!getAllowedActions().contains(action)) {
            throw new IllegalArgumentException(action + " is not allowed for " + _status);
        }
        _action = action;
    }

    /**
     * @return the starting choice: link matched pairs, skip everything else
     */
    Action defaultAction() {
        return _status == Status.MATCH ? Action.MATCH : Action.SKIP;
    }

    /**
     * @return a short label: the JMRI ID, or the RailOps mark and number
     */
    public String getLabel() {
        return _jmriId != null ? _jmriId : _apiLabel;
    }

    void created(J item, String id, String fingerprint) {
        _created = item;
        _createdId = id;
        _createdFingerprint = fingerprint;
    }

    @CheckForNull
    J getCreated() {
        return _created;
    }

    @CheckForNull
    String getCreatedId() {
        return _createdId;
    }

    @CheckForNull
    String getCreatedFingerprint() {
        return _createdFingerprint;
    }

    Set<FieldSpec<J, A, U>> written() {
        return _written;
    }
}
