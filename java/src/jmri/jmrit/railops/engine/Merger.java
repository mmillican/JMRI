package jmri.jmrit.railops.engine;

import java.util.Objects;

import javax.annotation.CheckForNull;

import jmri.jmrit.railops.fields.Owner;

/**
 * The three-way merge for one field of one linked item. Pure.
 * <p>
 * Each side is "changed" when it differs from the shadow, the last value both sides agreed on.
 * Values are compared in RailOps form.
 */
public final class Merger {

    /** What to do with the field. */
    public enum Outcome {
        /** Both sides hold the same value. Record it as agreed. */
        SAME,
        /** Only RailOps changed. Write its value to JMRI. */
        TO_JMRI,
        /** Only JMRI changed. Send its value to RailOps. */
        TO_RAILOPS,
        /** Both changed and RailOps owns the field. Write RailOps' value to JMRI and log JMRI's. */
        RAILOPS_WINS,
        /** Both changed and JMRI owns the field. Send JMRI's value and log RailOps'. */
        JMRI_WINS,
        /** Both changed on a negotiated field. Leave both and ask the user. */
        ASK_NEGOTIATED,
        /** The sides differ and there is no agreed value. Leave both and ask the user. */
        ASK_UNDECIDED;

        /** @return true when JMRI is written */
        public boolean writesJmri() {
            return this == TO_JMRI || this == RAILOPS_WINS;
        }

        /** @return true when RailOps is sent the JMRI value */
        public boolean writesRailOps() {
            return this == TO_RAILOPS || this == JMRI_WINS;
        }

        /** @return true when a conflict is logged */
        public boolean isConflict() {
            return this == RAILOPS_WINS || this == JMRI_WINS || isAsk();
        }

        /** @return true when the user has to choose */
        public boolean isAsk() {
            return this == ASK_NEGOTIATED || this == ASK_UNDECIDED;
        }
    }

    private Merger() {
    }

    /**
     * @param owner     the field's owner
     * @param hasShadow true when the sides have an agreed value (even an agreed absence)
     * @param shadow    the agreed value, or null for an agreed absence
     * @param jmri      JMRI's value in RailOps form, or null when absent
     * @param railOps   RailOps' value, or null when absent
     * @return what to do
     */
    public static Outcome merge(Owner owner, boolean hasShadow, @CheckForNull String shadow,
            @CheckForNull String jmri, @CheckForNull String railOps) {
        if (Objects.equals(jmri, railOps)) {
            return Outcome.SAME;
        }
        if (!hasShadow) {
            return Outcome.ASK_UNDECIDED;
        }
        boolean jmriChanged = !Objects.equals(jmri, shadow);
        boolean railOpsChanged = !Objects.equals(railOps, shadow);
        if (jmriChanged && !railOpsChanged) {
            return Outcome.TO_RAILOPS;
        }
        if (railOpsChanged && !jmriChanged) {
            return Outcome.TO_JMRI;
        }
        switch (owner) {
            case JMRI:
                return Outcome.JMRI_WINS;
            case NEGOTIATED:
                return Outcome.ASK_NEGOTIATED;
            default:
                return Outcome.RAILOPS_WINS;
        }
    }
}
