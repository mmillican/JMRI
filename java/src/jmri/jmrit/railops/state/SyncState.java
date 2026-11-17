package jmri.jmrit.railops.state;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import jmri.jmrit.railops.api.model.EntityType;

/**
 * The add-on's per-profile sync state, stored as JSON by {@link SyncStateStore}.
 * <p>
 * Holds the installation ID, the change-feed cursor, and each linked car and locomotive
 * with its shadow values, and the conflict log. There is no separate push queue: what is dirty
 * is worked out from JMRI's current values and the shadows, which survive a crash or a long
 * time offline.
 * Bump {@link #CURRENT_SCHEMA_VERSION} when a change cannot be read by older code.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public class SyncState {

    public static final int CURRENT_SCHEMA_VERSION = 1;

    private int schemaVersion = CURRENT_SCHEMA_VERSION;
    private String installationId;
    private Long cursor;
    private Long reconcileSequence;
    private Map<String, TrackedItem> cars = new TreeMap<>();
    private Map<String, TrackedItem> locomotives = new TreeMap<>();
    private List<ConflictRecord> conflicts = new ArrayList<>();
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private String lastSyncUtc;
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private String accountName;

    public int getSchemaVersion() {
        return schemaVersion;
    }

    public void setSchemaVersion(int schemaVersion) {
        this.schemaVersion = schemaVersion;
    }

    /**
     * @return this profile's installation ID, a GUID generated once and never changed
     */
    public String getInstallationId() {
        return installationId;
    }

    public void setInstallationId(String installationId) {
        this.installationId = installationId;
    }

    /**
     * @return the last change-feed sequence applied, or null before the first reconcile
     */
    public Long getCursor() {
        return cursor;
    }

    public void setCursor(Long cursor) {
        this.cursor = cursor;
    }

    /**
     * @return the feed's head sequence recorded when the first reconcile started, kept until
     *         it finishes and becomes the cursor; null otherwise
     */
    public Long getReconcileSequence() {
        return reconcileSequence;
    }

    public void setReconcileSequence(Long reconcileSequence) {
        this.reconcileSequence = reconcileSequence;
    }

    /**
     * @return linked cars by RailOps ID
     */
    public Map<String, TrackedItem> getCars() {
        return cars;
    }

    public void setCars(Map<String, TrackedItem> cars) {
        this.cars = cars == null ? new TreeMap<>() : new TreeMap<>(cars);
    }

    /**
     * @return linked locomotives by RailOps ID
     */
    public Map<String, TrackedItem> getLocomotives() {
        return locomotives;
    }

    public void setLocomotives(Map<String, TrackedItem> locomotives) {
        this.locomotives = locomotives == null ? new TreeMap<>() : new TreeMap<>(locomotives);
    }

    /**
     * @return the conflict log, oldest first: open conflicts, and resolved ones kept for display
     */
    public List<ConflictRecord> getConflicts() {
        return conflicts;
    }

    public void setConflicts(List<ConflictRecord> conflicts) {
        this.conflicts = conflicts == null ? new ArrayList<>() : new ArrayList<>(conflicts);
    }

    /**
     * @return when the last sync finished (ISO-8601 UTC), or null if none has
     */
    public String getLastSyncUtc() {
        return lastSyncUtc;
    }

    public void setLastSyncUtc(String lastSyncUtc) {
        this.lastSyncUtc = lastSyncUtc;
    }

    /**
     * @return the RailOps account the last sync reached, for display
     */
    public String getAccountName() {
        return accountName;
    }

    public void setAccountName(String accountName) {
        this.accountName = accountName;
    }

    /**
     * @param type {@link EntityType#CAR} or {@link EntityType#LOCOMOTIVE}
     * @return the linked items of that kind by RailOps ID
     */
    @JsonIgnore
    public Map<String, TrackedItem> getTracked(EntityType type) {
        switch (type) {
            case CAR:
                return cars;
            case LOCOMOTIVE:
                return locomotives;
            default:
                throw new IllegalArgumentException("not a roster kind: " + type);
        }
    }
}
