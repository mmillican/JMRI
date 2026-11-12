package jmri.jmrit.railops.api.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;

import java.util.ArrayList;
import java.util.List;

/**
 * Responses from the {@code /api/sync} endpoints. See
 * {@code services-v2/docs/plans/2026-11-04-jmri-sync-phase-1-backend.md} for the semantics.
 */
public final class SyncModels {

    private SyncModels() {
    }

    /** {@code GET /api/sync/handshake}. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    @SuppressFBWarnings(value = "UWF_UNWRITTEN_PUBLIC_OR_PROTECTED_FIELD", justification = "Populated by Jackson")
    public static class Handshake {
        public int protocolVersion;
        public int minSupportedProtocolVersion;
        public boolean compatible;
        public List<String> enabledScopes = new ArrayList<>();
        public String accountName;
        /** Record this before a full fetch, then replay the feed from it. */
        public long headSequence;
    }

    /** {@code GET /api/sync/changes}. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    @SuppressFBWarnings(value = "UWF_UNWRITTEN_PUBLIC_OR_PROTECTED_FIELD", justification = "Populated by Jackson")
    public static class ChangesPage {
        public List<Change> changes = new ArrayList<>();
        public long nextCursor;
        public boolean hasMore;
        public long headSequence;
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    @SuppressFBWarnings(value = "UWF_UNWRITTEN_PUBLIC_OR_PROTECTED_FIELD", justification = "Populated by Jackson")
    public static class Change {
        public long sequence;
        public EntityType entityType;
        public String entityId;
        public ChangeKind changeKind;
        public String occurredUtc;
    }

    /**
     * {@code POST /api/sync/{cars,locomotives}/fetch}.
     *
     * @param <T> {@link RosterModels.Car} or {@link RosterModels.Locomotive}
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    @SuppressFBWarnings(value = "UWF_UNWRITTEN_PUBLIC_OR_PROTECTED_FIELD", justification = "Populated by Jackson")
    public static class FetchResult<T> {
        public List<T> items = new ArrayList<>();
        /** Requested IDs that no longer exist (deleted, or never in this account). */
        public List<String> missingIds = new ArrayList<>();
    }

    /**
     * {@code POST /api/sync/{cars,locomotives}/upsert}. Rows come back in request order.
     *
     * @param <T> {@link RosterModels.Car} or {@link RosterModels.Locomotive}
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    @SuppressFBWarnings(value = "UWF_UNWRITTEN_PUBLIC_OR_PROTECTED_FIELD", justification = "Populated by Jackson")
    public static class UpsertResult<T> {
        public List<UpsertRowResult<T>> rows = new ArrayList<>();
    }

    /**
     * @param <T> {@link RosterModels.Car} or {@link RosterModels.Locomotive}
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    @SuppressFBWarnings(value = "UWF_UNWRITTEN_PUBLIC_OR_PROTECTED_FIELD", justification = "Populated by Jackson")
    public static class UpsertRowResult<T> {
        public String clientRowId;
        public RowOutcome outcome;
        public String id;
        /** Set when {@link #outcome} is {@link RowOutcome#FAILED}. */
        public RowError error;
        /** The full object after the write, for every successful row. */
        public T item;
    }

    /** A per-row failure, for example {@code Sync.RowLinkedItemDeleted}. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    @SuppressFBWarnings(value = "UWF_UNWRITTEN_PUBLIC_OR_PROTECTED_FIELD", justification = "Populated by Jackson")
    public static class RowError {
        public String code;
        public String name;
    }

    /** {@code GET} and {@code POST /api/sync/links}. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    @SuppressFBWarnings(value = "UWF_UNWRITTEN_PUBLIC_OR_PROTECTED_FIELD", justification = "Populated by Jackson")
    public static class Link {
        public String id;
        public String installationId;
        public EntityType entityType;
        public String entityId;
        public String externalId;
        public boolean isPrimary;
        public String externalFingerprint;
        public String lastSyncedUtc;
    }

    /** {@code GET} and {@code POST /api/sync/conflicts}. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    @SuppressFBWarnings(value = "UWF_UNWRITTEN_PUBLIC_OR_PROTECTED_FIELD", justification = "Populated by Jackson")
    public static class Conflict {
        public String id;
        public String installationId;
        public EntityType entityType;
        public String entityId;
        public String fieldName;
        public WinningSide winningSide;
        public String winningValue;
        public String losingValue;
        public String detectedUtc;
        public String resolvedUtc;
        public String createdUtc;
    }
}
