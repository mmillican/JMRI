package jmri.jmrit.railops.api.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;

import java.math.BigDecimal;

/**
 * Roster and lookup objects as the API returns them ({@code CarApiResponse},
 * {@code LocomotiveApiResponse} and the lookup responses in {@code api-spec.json}).
 * IDs are UUID strings. Dates are kept as the ISO strings the API sends.
 * Fields the add-on does not use (logos, thumbnails, decoder) are left out and ignored.
 */
@SuppressFBWarnings(value = {"UWF_UNWRITTEN_PUBLIC_OR_PROTECTED_FIELD", "URF_UNREAD_PUBLIC_OR_PROTECTED_FIELD"},
        justification = "Populated by Jackson")
public final class RosterModels {

    private RosterModels() {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    @SuppressFBWarnings(value = "UWF_UNWRITTEN_PUBLIC_OR_PROTECTED_FIELD", justification = "Populated by Jackson")
    public static class Railroad {
        public String id;
        public String name;
        public String reportingMark;
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    @SuppressFBWarnings(value = "UWF_UNWRITTEN_PUBLIC_OR_PROTECTED_FIELD", justification = "Populated by Jackson")
    public static class CarType {
        public String id;
        public String name;
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    @SuppressFBWarnings(value = "UWF_UNWRITTEN_PUBLIC_OR_PROTECTED_FIELD", justification = "Populated by Jackson")
    public static class LocomotiveModel {
        public String id;
        public String name;
        public String type;
        public Integer horsepower;
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    @SuppressFBWarnings(value = "UWF_UNWRITTEN_PUBLIC_OR_PROTECTED_FIELD", justification = "Populated by Jackson")
    public static class Manufacturer {
        public String id;
        public String name;
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    @SuppressFBWarnings(value = "UWF_UNWRITTEN_PUBLIC_OR_PROTECTED_FIELD", justification = "Populated by Jackson")
    public static class Car {
        public String id;
        public Railroad railroad;
        public String roadNumber;
        public CarType carType;
        public BigDecimal capacity;
        public Integer emptyWeight;
        public Integer loadedWeight;
        public Integer length;
        public String color;
        public Manufacturer manufacturer;
        public String buildDate;
        public String rebuildDate;
        public String acquiredOn;
        public BigDecimal purchasePrice;
        public String notes;
        public String createdUtc;
        public String updatedUtc;
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    @SuppressFBWarnings(value = "UWF_UNWRITTEN_PUBLIC_OR_PROTECTED_FIELD", justification = "Populated by Jackson")
    public static class Locomotive {
        public String id;
        public Railroad railroad;
        public String roadNumber;
        public LocomotiveModel model;
        public Integer horsePower;
        public Integer length;
        /** Prototype weight. Not JMRI's model weight; never map one to the other. */
        public Integer weight;
        public Manufacturer manufacturer;
        public String acquiredOn;
        public BigDecimal purchasePrice;
        public String notes;
        public String createdUtc;
        public String updatedUtc;
    }
}
