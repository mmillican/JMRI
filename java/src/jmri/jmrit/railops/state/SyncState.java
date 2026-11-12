package jmri.jmrit.railops.state;

import java.util.Map;
import java.util.TreeMap;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import jmri.jmrit.railops.api.model.EntityType;

/**
 * The add-on's per-profile sync state, stored as JSON by {@link SyncStateStore}.
 * <p>
 * Holds the installation ID, the change-feed cursor, and each linked car and locomotive
 * with its shadow values. Later steps add the push queue and unsent conflicts.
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
