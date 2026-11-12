package jmri.jmrit.railops.api.model;

import com.fasterxml.jackson.annotation.JsonEnumDefaultValue;
import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * What happened to an entity in the change feed. {@code DELETED} rows are tombstones.
 */
public enum ChangeKind {
    @JsonProperty("Created")
    CREATED,
    @JsonProperty("Updated")
    UPDATED,
    @JsonProperty("Deleted")
    DELETED,
    /** A value this version of the add-on does not know. */
    @JsonEnumDefaultValue
    UNKNOWN
}
