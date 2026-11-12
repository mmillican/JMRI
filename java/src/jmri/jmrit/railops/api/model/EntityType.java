package jmri.jmrit.railops.api.model;

import com.fasterxml.jackson.annotation.JsonEnumDefaultValue;
import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * The synced entity kinds, as the API names them in links, changes and conflicts.
 */
public enum EntityType {
    @JsonProperty("Car")
    CAR,
    @JsonProperty("Locomotive")
    LOCOMOTIVE,
    @JsonProperty("Railroad")
    RAILROAD,
    @JsonProperty("CarType")
    CAR_TYPE,
    @JsonProperty("LocomotiveModel")
    LOCOMOTIVE_MODEL,
    /** A value this version of the add-on does not know. */
    @JsonEnumDefaultValue
    UNKNOWN
}
