package jmri.jmrit.railops.state;

import java.util.LinkedHashMap;
import java.util.Map;

import javax.annotation.CheckForNull;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * A linked roster item: the JMRI ID it is linked to and the last agreed value of each field.
 * <p>
 * Shadow values are in RailOps form (lookup IDs, scale feet, {@code YYYY} or {@code MM/YYYY}),
 * keyed by field name. A field with a null value was agreed to be absent on both sides. A field
 * that is missing from the map has no agreed value yet (the sides differed and neither was
 * written), so the next change on either side needs a decision.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public class TrackedItem {

    private String externalId;
    private Map<String, String> shadow = new LinkedHashMap<>();

    public TrackedItem() {
    }

    public TrackedItem(String externalId, Map<String, String> shadow) {
        this.externalId = externalId;
        this.shadow = new LinkedHashMap<>(shadow);
    }

    /**
     * @return the JMRI operations ID (road + number) the item is linked to
     */
    public String getExternalId() {
        return externalId;
    }

    public void setExternalId(String externalId) {
        this.externalId = externalId;
    }

    public Map<String, String> getShadow() {
        return shadow;
    }

    public void setShadow(@CheckForNull Map<String, String> shadow) {
        this.shadow = shadow == null ? new LinkedHashMap<>() : new LinkedHashMap<>(shadow);
    }
}
