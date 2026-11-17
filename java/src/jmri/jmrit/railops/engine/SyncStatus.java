package jmri.jmrit.railops.engine;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;

import javax.annotation.CheckForNull;

import jmri.jmrit.railops.Bundle;
import jmri.jmrit.railops.api.model.EntityType;
import jmri.jmrit.railops.api.model.WinningSide;
import jmri.jmrit.railops.state.ConflictRecord;
import jmri.jmrit.railops.state.SyncState;
import jmri.jmrit.railops.state.TrackedItem;

/**
 * A copy of what the Sync window shows, taken under the run lock so the window never reads
 * state a run is changing.
 */
public final class SyncStatus {

    /** How many resolved conflicts the window lists. */
    static final int RECENT_LIMIT = 200;

    /** Why an item is listed. */
    public enum Issue {
        /** A field waits for the user to pick a side. */
        CONFLICT,
        /** RailOps deleted it; the user deletes it in JMRI or unlinks it. */
        DELETED_IN_RAILOPS,
        /** No JMRI item has the linked ID, for example after a renumber made while JMRI was closed. */
        MISSING_IN_JMRI,
        /** Deleted in JMRI; the next sync unlinks it. */
        REMOVED_IN_JMRI,
        /** The last sync could not finish it. */
        PROBLEM
    }

    /** One row of the "needs attention" list. */
    public static final class Attention {
        private final EntityType _type;
        private final String _railOpsId;
        private final String _label;
        private final Issue _issue;
        private final String _detail;
        private final String _conflictId;

        Attention(EntityType type, String railOpsId, String label, Issue issue, String detail,
                @CheckForNull String conflictId) {
            _type = type;
            _railOpsId = railOpsId;
            _label = label;
            _issue = issue;
            _detail = detail;
            _conflictId = conflictId;
        }

        public EntityType getType() {
            return _type;
        }

        public String getRailOpsId() {
            return _railOpsId;
        }

        /** @return road and number as JMRI shows them */
        public String getLabel() {
            return _label;
        }

        public Issue getIssue() {
            return _issue;
        }

        public String getDetail() {
            return _detail;
        }

        /** @return the open conflict, for {@link Issue#CONFLICT} */
        @CheckForNull
        public String getConflictId() {
            return _conflictId;
        }
    }

    /** One resolved conflict. */
    public static final class Recent {
        private final EntityType _type;
        private final String _label;
        private final String _field;
        private final String _kept;
        private final String _replaced;
        private final WinningSide _winner;
        private final boolean _byUser;
        private final String _resolvedUtc;

        Recent(EntityType type, String label, String field, String kept, String replaced, WinningSide winner,
                boolean byUser, String resolvedUtc) {
            _type = type;
            _label = label;
            _field = field;
            _kept = kept;
            _replaced = replaced;
            _winner = winner;
            _byUser = byUser;
            _resolvedUtc = resolvedUtc;
        }

        public EntityType getType() {
            return _type;
        }

        public String getLabel() {
            return _label;
        }

        /** @return the field's display name */
        public String getField() {
            return _field;
        }

        public String getKept() {
            return _kept;
        }

        public String getReplaced() {
            return _replaced;
        }

        public WinningSide getWinner() {
            return _winner;
        }

        /** @return true when the user chose; false when the field's owner rule decided */
        public boolean isByUser() {
            return _byUser;
        }

        public String getResolvedUtc() {
            return _resolvedUtc;
        }
    }

    private final boolean _reconciled;
    private final String _lastSyncUtc;
    private final String _accountName;
    private final int _linkedCars;
    private final int _linkedLocomotives;
    private final List<Attention> _attention;
    private final List<Recent> _recent;

    private SyncStatus(SyncState state, List<Attention> attention, List<Recent> recent) {
        _reconciled = state.getCursor() != null;
        _lastSyncUtc = state.getLastSyncUtc();
        _accountName = state.getAccountName();
        _linkedCars = state.getCars().size();
        _linkedLocomotives = state.getLocomotives().size();
        _attention = Collections.unmodifiableList(attention);
        _recent = Collections.unmodifiableList(recent);
    }

    /**
     * @param state the sync state; the caller holds the run lock
     * @param label road and number for a JMRI ID, or the ID itself if JMRI has no such item
     * @return the window's view of it
     */
    public static SyncStatus of(SyncState state, BiFunction<EntityType, String, String> label) {
        List<Attention> attention = new ArrayList<>();
        for (EntityType type : List.of(EntityType.CAR, EntityType.LOCOMOTIVE)) {
            for (Map.Entry<String, TrackedItem> e : state.getTracked(type).entrySet()) {
                TrackedItem t = e.getValue();
                String name = label.apply(type, t.getExternalId());
                if (t.isRemovedInJmri()) {
                    attention.add(new Attention(type, e.getKey(), name, Issue.REMOVED_IN_JMRI,
                            Bundle.getMessage("StatusRemovedInJmri"), null));
                } else if (t.isDeletedInRailOps()) {
                    attention.add(new Attention(type, e.getKey(), name, Issue.DELETED_IN_RAILOPS,
                            Bundle.getMessage("StatusDeletedInRailOps"), null));
                } else if (t.isMissingInJmri()) {
                    attention.add(new Attention(type, e.getKey(), name, Issue.MISSING_IN_JMRI,
                            Bundle.getMessage("StatusMissingInJmri"), null));
                } else if (t.getProblem() != null) {
                    attention.add(new Attention(type, e.getKey(), name, Issue.PROBLEM, t.getProblem(), null));
                }
            }
        }
        List<Recent> recent = new ArrayList<>();
        for (ConflictRecord c : state.getConflicts()) {
            String name = label.apply(c.getEntityType(), c.getExternalId());
            String field = Reconciler.fieldLabel(c.getFieldName());
            if (c.isOpen()) {
                attention.add(new Attention(c.getEntityType(), c.getEntityId(), name, Issue.CONFLICT,
                        Bundle.getMessage(conflictKey(c.getKind()), field, show(c.getJmriDisplay()),
                                show(c.getRailOpsDisplay())), c.getId()));
            } else {
                recent.add(new Recent(c.getEntityType(), name, field, show(c.getWinningDisplay()),
                        show(c.getLosingDisplay()), c.getWinningSide(), c.getKind() != ConflictRecord.Kind.OWNER,
                        c.getResolvedUtc()));
            }
        }
        attention.sort(Comparator.comparing(Attention::getIssue).thenComparing(Attention::getLabel));
        recent.sort(Comparator.comparing(Recent::getResolvedUtc, Comparator.nullsLast(Comparator.reverseOrder())));
        return new SyncStatus(state, attention, recent.size() > RECENT_LIMIT ? recent.subList(0, RECENT_LIMIT) : recent);
    }

    private static String conflictKey(ConflictRecord.Kind kind) {
        switch (kind) {
            case NEGOTIATED:
                return "StatusConflictBothChanged";
            case MODEL:
                return "StatusConflictModel";
            default:
                return "StatusConflictUndecided";
        }
    }

    private static String show(@CheckForNull String value) {
        return value == null || value.isEmpty() ? Bundle.getMessage("StatusEmptyValue") : value;
    }

    /** @return true once the first reconcile has run */
    public boolean isReconciled() {
        return _reconciled;
    }

    @CheckForNull
    public String getLastSyncUtc() {
        return _lastSyncUtc;
    }

    @CheckForNull
    public String getAccountName() {
        return _accountName;
    }

    public int getLinkedCars() {
        return _linkedCars;
    }

    public int getLinkedLocomotives() {
        return _linkedLocomotives;
    }

    /** @return conflicts first, then deletes, missing items and problems */
    public List<Attention> getAttention() {
        return _attention;
    }

    /** @return resolved conflicts, newest first */
    public List<Recent> getRecent() {
        return _recent;
    }
}
