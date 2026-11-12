package jmri.jmrit.railops.state;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * The add-on's per-profile sync state, stored as JSON by {@link SyncStateStore}.
 * <p>
 * Later steps add the link mirror, shadow values, push queue and unsent conflicts.
 * Bump {@link #CURRENT_SCHEMA_VERSION} when a change cannot be read by older code.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public class SyncState {

    public static final int CURRENT_SCHEMA_VERSION = 1;

    private int schemaVersion = CURRENT_SCHEMA_VERSION;
    private String installationId;
    private Long cursor;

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
}
