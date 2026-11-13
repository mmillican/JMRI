package jmri.jmrit.railops.state;

import java.util.LinkedHashMap;
import java.util.Map;

import javax.annotation.CheckForNull;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;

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
    @JsonInclude(JsonInclude.Include.NON_DEFAULT)
    private boolean deletedInRailOps;
    @JsonInclude(JsonInclude.Include.NON_DEFAULT)
    private boolean missingInJmri;
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private String problem;
    @JsonInclude(JsonInclude.Include.NON_DEFAULT)
    private boolean linkPending;
    @JsonInclude(JsonInclude.Include.NON_DEFAULT)
    private boolean recheck;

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

    /**
     * @return true when RailOps reported the item deleted and the user has not yet chosen to
     *         delete it in JMRI or unlink it; the item is not synced meanwhile
     */
    public boolean isDeletedInRailOps() {
        return deletedInRailOps;
    }

    public void setDeletedInRailOps(boolean deletedInRailOps) {
        this.deletedInRailOps = deletedInRailOps;
    }

    /**
     * @return true when no JMRI item has the linked ID (deleted, or renumbered while the add-on
     *         was not running); the item is not synced meanwhile
     */
    public boolean isMissingInJmri() {
        return missingInJmri;
    }

    public void setMissingInJmri(boolean missingInJmri) {
        this.missingInJmri = missingInJmri;
    }

    /**
     * @return why the last sync could not finish this item, or null
     */
    @CheckForNull
    public String getProblem() {
        return problem;
    }

    public void setProblem(@CheckForNull String problem) {
        this.problem = problem;
    }

    /**
     * @return true when JMRI renumbered the item but RailOps' link still has the old ID
     */
    public boolean isLinkPending() {
        return linkPending;
    }

    public void setLinkPending(boolean linkPending) {
        this.linkPending = linkPending;
    }

    /**
     * @return true when the next sync must merge the item even if neither side changed, for
     *         example after the user resolved one of its conflicts
     */
    public boolean isRecheck() {
        return recheck;
    }

    public void setRecheck(boolean recheck) {
        this.recheck = recheck;
    }
}
