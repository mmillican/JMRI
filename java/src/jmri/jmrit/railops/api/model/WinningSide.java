package jmri.jmrit.railops.api.model;

import com.fasterxml.jackson.annotation.JsonEnumDefaultValue;
import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * Which side's value a conflict resolution kept. {@code EXTERNAL} is JMRI.
 */
public enum WinningSide {
    @JsonProperty("RailOps")
    RAILOPS,
    @JsonProperty("External")
    EXTERNAL,
    /** A value this version of the add-on does not know. */
    @JsonEnumDefaultValue
    UNKNOWN
}
