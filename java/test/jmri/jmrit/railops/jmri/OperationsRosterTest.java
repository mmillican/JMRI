package jmri.jmrit.railops.jmri;

import java.util.LinkedHashMap;
import java.util.Map;

import jmri.InstanceManager;
import jmri.jmrit.operations.OperationsTestCase;
import jmri.jmrit.operations.rollingstock.cars.Car;
import jmri.jmrit.operations.rollingstock.cars.CarManager;
import jmri.jmrit.operations.rollingstock.cars.CarRoads;
import jmri.jmrit.operations.rollingstock.engines.Engine;
import jmri.jmrit.operations.rollingstock.engines.EngineModels;
import jmri.jmrit.operations.setup.Setup;
import jmri.jmrit.railops.fields.CarFields;
import jmri.jmrit.railops.fields.EngineFields;
import jmri.jmrit.railops.fields.FieldSpec;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

public class OperationsRosterTest extends OperationsTestCase {

    private OperationsRoster roster;
    private CarManager cars;

    @Test
    public void createsAndFinds() throws Exception {
        Car car = roster.createCar("NEWRR", "1");

        assertSame(car, roster.findCar("NEWRR", "1"));
        assertEquals(1, roster.getCars().size());
        assertTrue(InstanceManager.getDefault(CarRoads.class).containsName("NEWRR"));
        assertThrows(OperationsRoster.RenumberCollisionException.class, () -> roster.createCar("NEWRR", "1"));
    }

    @Test
    public void readsInFieldOrder() throws Exception {
        Car car = roster.createCar("MVL", "1");
        car.setTypeName("Boxcar");
        car.setColorName("Unknown");

        Map<FieldSpec<Car, ?, ?>, String> values = roster.readCar(car);

        assertEquals(CarFields.ALL, java.util.List.copyOf(values.keySet()));
        assertEquals("Boxcar", values.get(CarFields.TYPE));
        assertNull(values.get(CarFields.COLOR));
    }

    @Test
    public void writesOnlyGivenFields() throws Exception {
        Car car = roster.createCar("MVL", "1");
        car.setColorName("Red");
        car.setComment("keep");
        Map<FieldSpec<Car, ?, ?>, String> values = new LinkedHashMap<>();
        values.put(CarFields.LENGTH, "44");
        values.put(CarFields.COLOR, null);

        roster.writeCar(car, values);

        assertEquals("44", car.getLength());
        assertEquals("", car.getColorName());
        assertEquals("keep", car.getComment());
    }

    @Test
    public void renumberKeepsTheSameCar() throws Exception {
        Car car = roster.createCar("MVL", "1");
        Map<FieldSpec<Car, ?, ?>, String> values = new LinkedHashMap<>();
        values.put(CarFields.ROAD, "SP");
        values.put(CarFields.NUMBER, "2");

        roster.writeCar(car, values);

        assertSame(car, cars.getById("SP2"));
        assertNull(cars.getById("MVL1"));
    }

    @Test
    public void renumberOntoAnotherCarIsRefused() throws Exception {
        Car car = roster.createCar("MVL", "1");
        car.setColorName("Red");
        Car other = roster.createCar("SP", "2");
        Map<FieldSpec<Car, ?, ?>, String> values = new LinkedHashMap<>();
        values.put(CarFields.ROAD, "SP");
        values.put(CarFields.NUMBER, "2");
        values.put(CarFields.COLOR, "Blue");

        OperationsRoster.RenumberCollisionException e = assertThrows(OperationsRoster.RenumberCollisionException.class,
                () -> roster.writeCar(car, values));

        assertEquals("SP2", e.getId());
        assertEquals("Red", car.getColorName(), "nothing written");
        assertSame(car, cars.getById("MVL1"));
        assertSame(other, cars.getById("SP2"));
    }

    @Test
    public void renumberAvoidsIntermediateIds() throws Exception {
        // MVL1 -> SP2 while SP1 and MVL2 both exist: either setter order passes through one of them
        Car car = roster.createCar("MVL", "1");
        Car sp1 = roster.createCar("SP", "1");
        Car mvl2 = roster.createCar("MVL", "2");
        Map<FieldSpec<Car, ?, ?>, String> values = new LinkedHashMap<>();
        values.put(CarFields.ROAD, "SP");
        values.put(CarFields.NUMBER, "2");

        roster.writeCar(car, values);

        assertSame(car, cars.getById("SP2"));
        assertSame(sp1, cars.getById("SP1"), "not disposed");
        assertSame(mvl2, cars.getById("MVL2"), "not disposed");
        assertEquals(4 - 1, cars.getNumEntries());
    }

    @Test
    public void renumberUsesTheFreeIntermediate() throws Exception {
        Car car = roster.createCar("MVL", "1");
        Car sp1 = roster.createCar("SP", "1");
        Map<FieldSpec<Car, ?, ?>, String> values = new LinkedHashMap<>();
        values.put(CarFields.ROAD, "SP");
        values.put(CarFields.NUMBER, "2");

        roster.writeCar(car, values);

        assertSame(car, cars.getById("SP2"));
        assertSame(sp1, cars.getById("SP1"));
    }

    @Test
    public void engineModelThenHp() throws Exception {
        Engine engine = roster.createEngine("MVL", "3001");
        Map<FieldSpec<Engine, ?, ?>, String> values = new LinkedHashMap<>();
        values.put(EngineFields.HP, "2000");
        values.put(EngineFields.MODEL, "RailOps Model X");

        roster.writeEngine(engine, values);

        assertEquals("RailOps Model X", engine.getModel());
        assertEquals("2000", InstanceManager.getDefault(EngineModels.class).getModelHorsepower("RailOps Model X"),
                "hp written after the model despite map order");
        assertSame(engine, roster.findEngine("MVL", "3001"));
        assertEquals(1, roster.getEngines().size());
    }

    @Test
    public void countsLookupUsage() throws Exception {
        Car a = roster.createCar("MVL", "1");
        a.setTypeName("Boxcar");
        Car b = roster.createCar("MVL", "2");
        b.setTypeName("boxcar");
        roster.createCar("SP", "3");
        Engine e = roster.createEngine("MVL", "3001");
        e.setModel("SD40-2");

        Map<jmri.jmrit.railops.api.model.EntityType, Map<String, Integer>> usage = roster.lookupUsage();

        assertEquals(Map.of("MVL", 3, "SP", 1), usage.get(jmri.jmrit.railops.api.model.EntityType.RAILROAD));
        assertEquals(Map.of("Boxcar", 1, "boxcar", 1), usage.get(jmri.jmrit.railops.api.model.EntityType.CAR_TYPE),
                "values are exact; blank types are skipped");
        assertEquals(Map.of("SD40-2", 1), usage.get(jmri.jmrit.railops.api.model.EntityType.LOCOMOTIVE_MODEL));
    }

    @Test
    public void modelDetails() throws Exception {
        Engine e = roster.createEngine("MVL", "3001");
        e.setModel("RailOps Model Y");
        e.setHp("2500");
        e.setTypeName("Diesel");

        assertEquals("2500", roster.getModelHorsepower("RailOps Model Y"));
        assertEquals("Diesel", roster.getModelType("RailOps Model Y"));
        assertNull(roster.getModelHorsepower("No Such Model"));
    }

    @Test
    public void lengthUnit() {
        Setup.setLengthUnit(Setup.FEET);
        assertFalse(roster.isMetric());
        Setup.setLengthUnit(Setup.METER);
        assertTrue(roster.isMetric());
    }

    @BeforeEach
    @Override
    public void setUp() {
        super.setUp();
        roster = new OperationsRoster();
        cars = InstanceManager.getDefault(CarManager.class);
    }
}
