package jmri.jmrit.railops.state;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

import javax.annotation.CheckForNull;

import com.fasterxml.jackson.annotation.JsonIgnore;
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
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private String linkedAs;
    @JsonInclude(JsonInclude.Include.NON_DEFAULT)
    private boolean recheck;
    @JsonInclude(JsonInclude.Include.NON_DEFAULT)
    private boolean removedInJmri;
    @JsonInclude(JsonInclude.Include.NON_DEFAULT)
    private boolean parked;
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private String fingerprint;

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
    @JsonIgnore
    public boolean isLinkPending() {
        return linkedAs != null;
    }

    /**
     * @return the external ID RailOps' link still has, when it differs from
     *         {@link #getExternalId()}; otherwise null
     */
    @CheckForNull
    public String getLinkedAs() {
        return linkedAs;
    }

    public void setLinkedAs(@CheckForNull String linkedAs) {
        this.linkedAs = linkedAs;
    }

    /**
     * Follow a JMRI renumber that RailOps' link does not have yet. The first old ID is kept as
     * the one RailOps knows, so a chain of renumbers (or a swap through a spare number) still
     * ends at the right link; renumbering back to it clears the pending link.
     *
     * @param newId the item's new JMRI ID
     */
    public void renumbered(String newId) {
        if (Objects.equals(newId, externalId)) {
            return;
        }
        if (linkedAs == null) {
            linkedAs = externalId;
        }
        externalId = newId;
        if (newId.equals(linkedAs)) {
            linkedAs = null;
        }
    }

    /**
     * RailOps' link now has {@link #getExternalId()}.
     */
    public void linkConfirmed() {
        linkedAs = null;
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

    /**
     * @return true when the item was deleted in JMRI while the add-on was watching; the next
     *         sync removes the link and stops tracking it
     */
    public boolean isRemovedInJmri() {
        return removedInJmri;
    }

    public void setRemovedInJmri(boolean removedInJmri) {
        this.removedInJmri = removedInJmri;
    }

    /**
     * @return true when RailOps has the item under a temporary road number, part of swapping
     *         road numbers between items; the next sync sends the real one
     */
    public boolean isParked() {
        return parked;
    }

    public void setParked(boolean parked) {
        this.parked = parked;
    }

    /**
     * @return the JMRI fingerprint last sent to RailOps' link, or null if none was recorded;
     *         a renumber made while the add-on was off is paired by it
     */
    @CheckForNull
    public String getFingerprint() {
        return fingerprint;
    }

    public void setFingerprint(@CheckForNull String fingerprint) {
        this.fingerprint = fingerprint;
    }
}
