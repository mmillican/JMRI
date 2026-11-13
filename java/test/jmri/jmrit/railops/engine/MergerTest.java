package jmri.jmrit.railops.engine;

import jmri.jmrit.railops.fields.Owner;

import org.junit.jupiter.api.Test;

import static jmri.jmrit.railops.engine.Merger.Outcome.*;
import static org.junit.jupiter.api.Assertions.*;

public class MergerTest {

    private static Merger.Outcome merge(Owner owner, String shadow, String jmri, String railOps) {
        return Merger.merge(owner, true, shadow, jmri, railOps);
    }

    @Test
    public void truthTable() {
        for (Owner owner : Owner.values()) {
            assertEquals(SAME, merge(owner, "a", "a", "a"), owner + ": nothing changed");
            assertEquals(SAME, merge(owner, "a", "b", "b"), owner + ": both made the same change");
            assertEquals(TO_RAILOPS, merge(owner, "a", "b", "a"), owner + ": only JMRI changed");
            assertEquals(TO_JMRI, merge(owner, "a", "a", "b"), owner + ": only RailOps changed");
        }
        assertEquals(RAILOPS_WINS, merge(Owner.RAILOPS, "a", "b", "c"));
        assertEquals(JMRI_WINS, merge(Owner.JMRI, "a", "b", "c"));
        assertEquals(ASK_NEGOTIATED, merge(Owner.NEGOTIATED, "a", "b", "c"));
    }

    @Test
    public void absentIsAValue() {
        assertEquals(TO_RAILOPS, merge(Owner.RAILOPS, null, "b", null), "set in JMRI");
        assertEquals(TO_RAILOPS, merge(Owner.RAILOPS, "a", null, "a"), "cleared in JMRI");
        assertEquals(TO_JMRI, merge(Owner.RAILOPS, "a", "a", null), "cleared in RailOps");
        assertEquals(RAILOPS_WINS, merge(Owner.RAILOPS, "a", null, "c"), "cleared in JMRI, changed in RailOps");
        assertEquals(SAME, merge(Owner.RAILOPS, "a", null, null), "cleared on both");
    }

    @Test
    public void noAgreedValue() {
        assertEquals(SAME, Merger.merge(Owner.RAILOPS, false, null, "a", "a"), "equal values become agreed");
        assertEquals(ASK_UNDECIDED, Merger.merge(Owner.RAILOPS, false, null, "a", "b"));
        assertEquals(ASK_UNDECIDED, Merger.merge(Owner.JMRI, false, null, null, "b"));
    }

    @Test
    public void outcomeFlags() {
        assertTrue(TO_JMRI.writesJmri());
        assertTrue(RAILOPS_WINS.writesJmri());
        assertFalse(TO_RAILOPS.writesJmri());
        assertTrue(JMRI_WINS.writesRailOps());
        assertFalse(ASK_NEGOTIATED.writesJmri() || ASK_NEGOTIATED.writesRailOps());
        assertTrue(ASK_UNDECIDED.isConflict() && ASK_UNDECIDED.isAsk());
        assertTrue(RAILOPS_WINS.isConflict() && !RAILOPS_WINS.isAsk());
        assertFalse(SAME.isConflict() || TO_JMRI.isConflict());
    }
}
