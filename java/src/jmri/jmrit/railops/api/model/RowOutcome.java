package jmri.jmrit.railops.api.model;

import com.fasterxml.jackson.annotation.JsonEnumDefaultValue;
import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * The result of one upsert row. A {@code FAILED} row does not block the rest of the batch.
 */
public enum RowOutcome {
    @JsonProperty("Created")
    CREATED,
    @JsonProperty("Updated")
    UPDATED,
    @JsonProperty("Unchanged")
    UNCHANGED,
    @JsonProperty("Failed")
    FAILED,
    /** A value this version of the add-on does not know. */
    @JsonEnumDefaultValue
    UNKNOWN
}
