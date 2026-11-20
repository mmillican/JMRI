package jmri.jmrit.railops.fields;

import jmri.jmrit.operations.OperationsTestCase;
import jmri.jmrit.operations.rollingstock.cars.Car;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

public class CarColorTest extends OperationsTestCase {

    @Test
    public void readsAndWritesThroughWhicheverAccessorJmriHas() {
        Car c = new Car("MVL", "1");
        CarColor.set(c, "Green");
        assertEquals("Green", c.getColorName());
        c.setColorName("Blue");
        assertEquals("Blue", CarColor.get(c));
    }
}
