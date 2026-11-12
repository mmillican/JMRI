package jmri.jmrit.railops.fields;

/**
 * Which side wins when a field changed on both sides since the last sync.
 */
public enum Owner {
    /** RailOps wins; JMRI's value goes to the conflict log. */
    RAILOPS,
    /** JMRI wins; RailOps' value goes to the conflict log. */
    JMRI,
    /** Never merged automatically. The field is held until the user picks a value. */
    NEGOTIATED
}
