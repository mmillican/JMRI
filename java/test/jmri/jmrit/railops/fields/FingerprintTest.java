package jmri.jmrit.railops.fields;

import jmri.InstanceManager;
import jmri.jmrit.operations.OperationsTestCase;
import jmri.jmrit.operations.rollingstock.cars.Car;
import jmri.jmrit.operations.rollingstock.cars.CarManager;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

public class FingerprintTest extends OperationsTestCase {

    private Car a;
    private Car b;

    @Test
    public void sameValuesSameFingerprint() {
        String fp = Fingerprint.of(a, CarFields.ALL);

        assertEquals(64, fp.length());
        assertTrue(fp.matches("[0-9a-f]{64}"));
        assertEquals(fp, Fingerprint.of(b, CarFields.ALL), "road, number and comment are ignored");
    }

    @Test
    public void changesWithSyncedValues() {
        String before = Fingerprint.of(a, CarFields.ALL);
        a.setColorName("Blue");

        assertNotEquals(before, Fingerprint.of(a, CarFields.ALL));
    }

    @Test
    public void blankAndUnknownAreTheSame() {
        a.setColorName("");
        b.setColorName("Unknown");

        assertEquals(Fingerprint.of(a, CarFields.ALL), Fingerprint.of(b, CarFields.ALL));
    }

    @Test
    public void knownDigest() {
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", Fingerprint.sha256(""));
    }

    @BeforeEach
    @Override
    public void setUp() {
        super.setUp();
        CarManager manager = InstanceManager.getDefault(CarManager.class);
        a = manager.newRS("MVL", "1");
        b = manager.newRS("SP", "2");
        for (Car c : new Car[]{a, b}) {
            c.setTypeName("Boxcar");
            c.setLength("40");
            c.setColorName("Red");
            c.setBuilt("1955");
        }
        a.setComment("one");
        b.setComment("two");
    }
}
