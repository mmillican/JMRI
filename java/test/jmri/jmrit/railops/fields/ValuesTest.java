package jmri.jmrit.railops.fields;

import java.time.Year;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

public class ValuesTest {

    @Test
    public void textTreatsBlankAndUnknownAsAbsent() {
        assertNull(Values.text(null));
        assertNull(Values.text("   "));
        assertNull(Values.text("Unknown"));
        assertNull(Values.text(" unknown "));
        assertEquals("Red", Values.text(" Red "));
        assertEquals("Unknown Pacific", Values.text("Unknown Pacific"));
    }

    @Test
    public void positiveInt() throws Exception {
        assertNull(Values.positiveInt("f", ""));
        assertNull(Values.positiveInt("f", "0"), "RailOps stores unknown as 0");
        assertEquals("40", Values.positiveInt("f", " 040 "));
        assertThrows(FieldValueException.class, () -> Values.positiveInt("f", "40ft"));
        assertThrows(FieldValueException.class, () -> Values.positiveInt("f", "-1"));
    }

    @Test
    public void lengthsInFeetPassThrough() throws Exception {
        assertEquals("50", Values.lengthToApi("length", "50", false));
        assertEquals("50", Values.lengthToJmri("length", "50", false));
    }

    @Test
    public void metricLengthsConvert() throws Exception {
        assertEquals("49", Values.lengthToApi("length", "15", true));
        assertEquals("15", Values.lengthToJmri("length", "50", true));
        assertEquals("1", Values.lengthToJmri("length", "1", true), "never rounds to 0");
        assertNull(Values.lengthToApi("length", "", true));
    }

    @Test
    public void builtToApi() throws Exception {
        assertEquals("1985", Values.builtToApi("built", "1985"));
        assertEquals("06/1985", Values.builtToApi("built", "06-85"));
        assertEquals("06/1985", Values.builtToApi("built", "6-85"));
        assertEquals("03/2004", Values.builtToApi("built", "03-2004"));
        assertNull(Values.builtToApi("built", " "));
        assertNull(Values.builtToApi("built", "Unknown"));
    }

    @Test
    public void builtThatRailOpsWouldDropIsRejected() {
        for (String bad : new String[]{"85", "1985s", "13-85", "00-1999", "1700", "June 1985", "06/1985",
                Integer.toString(Year.now().getValue() + 11)}) {
            FieldValueException e = assertThrows(FieldValueException.class, () -> Values.builtToApi("built", bad), bad);
            assertEquals(FieldValueException.Reason.INVALID_VALUE, e.getReason());
            assertEquals("built", e.getField());
        }
    }

    @Test
    public void builtToJmri() throws Exception {
        assertEquals("1985", Values.builtToJmri("built", "1985"));
        assertEquals("06-85", Values.builtToJmri("built", "06/1985"), "JMRI writes the 1900s as MM-YY");
        assertEquals("06-2004", Values.builtToJmri("built", "06/2004"));
        assertEquals("01-1899", Values.builtToJmri("built", "1/1899"));
        assertNull(Values.builtToJmri("built", null));
        assertThrows(FieldValueException.class, () -> Values.builtToJmri("built", "1985-06-01"));
    }

    @Test
    public void builtRoundTripsBothWays() throws Exception {
        for (String api : new String[]{"1985", "06/1985", "12/2010"}) {
            assertEquals(api, Values.builtToApi("built", Values.builtToJmri("built", api)));
        }
        for (String jmri : new String[]{"1985", "06-85", "12-2010"}) {
            assertEquals(jmri, Values.builtToJmri("built", Values.builtToApi("built", jmri)));
        }
    }
}
