package jmri.jmrit.railops.fields;

import com.fasterxml.jackson.databind.JsonNode;

import jmri.InstanceManager;
import jmri.jmrit.operations.OperationsTestCase;
import jmri.jmrit.operations.rollingstock.cars.Car;
import jmri.jmrit.operations.rollingstock.cars.CarColors;
import jmri.jmrit.operations.rollingstock.cars.CarLengths;
import jmri.jmrit.operations.rollingstock.cars.CarManager;
import jmri.jmrit.operations.rollingstock.cars.CarTypes;
import jmri.jmrit.railops.api.Json;
import jmri.jmrit.railops.api.model.EntityType;
import jmri.jmrit.railops.api.model.RosterModels;
import jmri.jmrit.railops.api.model.SyncRequests.CarUpsertRow;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

public class CarFieldsTest extends OperationsTestCase {

    private Car car;
    private FieldContext context;

    @Test
    public void readsJmriValues() {
        assertEquals("MVL", CarFields.ROAD.readJmri(car));
        assertEquals("1234", CarFields.NUMBER.readJmri(car));
        assertEquals("Boxcar", CarFields.TYPE.readJmri(car));
        assertEquals("50", CarFields.LENGTH.readJmri(car));
        assertEquals("Red", CarFields.COLOR.readJmri(car));
        assertEquals("06-85", CarFields.BUILT.readJmri(car));
        assertEquals("Leaky roof", CarFields.COMMENT.readJmri(car));
    }

    @Test
    public void unknownAndBlankAreAbsent() {
        car.setColorName("Unknown");
        car.setBuilt("");
        assertNull(CarFields.COLOR.readJmri(car));
        assertNull(CarFields.BUILT.readJmri(car));
    }

    @Test
    public void writesAndRegistersNames() {
        CarFields.TYPE.writeJmri(car, "Tank Oil");
        CarFields.COLOR.writeJmri(car, "Teal");
        CarFields.LENGTH.writeJmri(car, "61");
        CarFields.BUILT.writeJmri(car, "1999");
        CarFields.COMMENT.writeJmri(car, "From RailOps");

        assertEquals("Tank Oil", car.getTypeName());
        assertEquals("Teal", car.getColorName());
        assertEquals("61", car.getLength());
        assertEquals("1999", car.getBuilt());
        assertEquals("From RailOps", car.getComment());
        assertTrue(InstanceManager.getDefault(CarTypes.class).containsName("Tank Oil"));
        assertTrue(InstanceManager.getDefault(CarColors.class).containsName("Teal"));
        assertTrue(InstanceManager.getDefault(CarLengths.class).containsName("61"));
    }

    @Test
    public void clearingOnlyTouchesClearableFields() {
        CarFields.COLOR.writeJmri(car, null);
        CarFields.BUILT.writeJmri(car, null);
        CarFields.COMMENT.writeJmri(car, null);
        CarFields.LENGTH.writeJmri(car, null);
        CarFields.TYPE.writeJmri(car, null);
        CarFields.ROAD.writeJmri(car, null);

        assertEquals("", car.getColorName());
        assertEquals("", car.getBuilt());
        assertEquals("", car.getComment());
        assertEquals("50", car.getLength(), "length is never cleared");
        assertEquals("Boxcar", car.getTypeName(), "type is never cleared");
        assertEquals("MVL", car.getRoadName(), "road is never cleared");
    }

    @Test
    public void jmriOnlyFieldsAreUntouched() {
        for (FieldSpec<Car, RosterModels.Car, CarUpsertRow> f : CarFields.ALL) {
            if (!f.isIdentity()) {
                f.writeJmri(car, f.getLookupType() != null ? "Flatcar" : "7");
            }
        }
        CarFields.ROAD.writeJmri(car, "SP");
        CarFields.NUMBER.writeJmri(car, "99");

        assertEquals("Mill Valley Leasing", car.getOwnerName());
        assertEquals("1.5", car.getWeight());
        assertEquals("40", car.getWeightTons());
        assertTrue(car.isCaboose());
        assertTrue(car.hasFred());
        assertTrue(car.isPassenger());
        assertTrue(car.isCarHazardous());
        assertTrue(car.isUtility());
        assertEquals(12, car.getMoves());
        assertEquals("$100", car.getValue());
    }

    @Test
    public void readsApiValues() {
        RosterModels.Car c = apiCar();

        assertEquals("rr-1", CarFields.ROAD.readApi(c));
        assertEquals("1234", CarFields.NUMBER.readApi(c));
        assertEquals("ct-1", CarFields.TYPE.readApi(c));
        assertEquals("50", CarFields.LENGTH.readApi(c));
        assertEquals("Red", CarFields.COLOR.readApi(c));
        assertEquals("06/1985", CarFields.BUILT.readApi(c));
        assertNull(CarFields.COMMENT.readApi(c), "empty notes are absent");

        c.length = null;
        c.color = "Unknown";
        assertNull(CarFields.LENGTH.readApi(c));
        assertNull(CarFields.COLOR.readApi(c));
    }

    @Test
    public void writesUpsertRow() {
        CarUpsertRow row = new CarUpsertRow();
        CarFields.ROAD.writeApi(row, "rr-1");
        CarFields.NUMBER.writeApi(row, "1234");
        CarFields.TYPE.writeApi(row, "ct-1");
        CarFields.LENGTH.writeApi(row, "50");
        CarFields.COLOR.writeApi(row, null);
        CarFields.BUILT.writeApi(row, "06/1985");

        JsonNode json = Json.mapper().valueToTree(row);

        assertEquals("rr-1", json.get("railroadId").asText());
        assertEquals("1234", json.get("roadNumber").asText());
        assertEquals("ct-1", json.get("carTypeId").asText());
        assertEquals(50, json.get("length").asInt());
        assertTrue(json.get("color").isNull(), "cleared");
        assertEquals("06/1985", json.get("buildDate").asText());
        assertFalse(json.has("notes"), "not written, so absent");
    }

    @Test
    public void nullLookupLeavesRowFieldUnset() {
        CarUpsertRow row = new CarUpsertRow();
        CarFields.TYPE.writeApi(row, null);

        assertFalse(Json.mapper().valueToTree(row).has("carTypeId"));
    }

    @Test
    public void convertsLookups() throws Exception {
        assertEquals("ct-1", CarFields.TYPE.toApi("Boxcar", context));
        assertEquals("Boxcar", CarFields.TYPE.toJmri("ct-1", context));
        assertEquals("rr-1", CarFields.ROAD.toApi("MVL", context));

        FieldValueException e = assertThrows(FieldValueException.class, () -> CarFields.TYPE.toApi("Hopper", context));
        assertEquals(FieldValueException.Reason.UNMAPPED_LOOKUP, e.getReason());
        assertEquals("Hopper", e.getValue());
        assertThrows(FieldValueException.class, () -> CarFields.TYPE.toJmri("ct-unknown", context));
        assertNull(CarFields.TYPE.toApi(null, context));
    }

    @Test
    public void convertsValues() throws Exception {
        assertEquals("06/1985", CarFields.BUILT.toApi("06-85", context));
        assertEquals("06-85", CarFields.BUILT.toJmri("06/1985", context));
        assertEquals("50", CarFields.LENGTH.toApi("50", context));
        assertEquals("15", CarFields.LENGTH.toJmri("50", new FieldContext(context.getLookups(), true)));
        assertEquals("Red", CarFields.COLOR.toApi("Red", context));
        assertThrows(FieldValueException.class, () -> CarFields.BUILT.toApi("about 1980", context));
    }

    @Test
    public void ownersAndFlags() {
        assertTrue(CarFields.ROAD.isIdentity() && CarFields.NUMBER.isIdentity());
        assertEquals(Owner.NEGOTIATED, CarFields.COMMENT.getOwner());
        assertTrue(CarFields.COMMENT.isComment());
        for (FieldSpec<Car, RosterModels.Car, CarUpsertRow> f : CarFields.ALL) {
            assertFalse(f.isOnModel(), f.getName());
            if (!f.isComment()) {
                assertEquals(Owner.RAILOPS, f.getOwner(), f.getName());
            }
        }
    }

    private static RosterModels.Car apiCar() {
        RosterModels.Car c = new RosterModels.Car();
        c.railroad = new RosterModels.Railroad();
        c.railroad.id = "rr-1";
        c.roadNumber = "1234";
        c.carType = new RosterModels.CarType();
        c.carType.id = "ct-1";
        c.length = 50;
        c.color = "Red";
        c.buildDate = "06/1985";
        c.notes = "";
        return c;
    }

    @BeforeEach
    @Override
    public void setUp() {
        super.setUp();
        car = InstanceManager.getDefault(CarManager.class).newRS("MVL", "1234");
        car.setTypeName("Boxcar");
        car.setLength("50");
        car.setColorName("Red");
        car.setBuilt("06-85");
        car.setComment("Leaky roof");
        car.setOwnerName("Mill Valley Leasing");
        car.setWeight("1.5");
        car.setWeightTons("40");
        car.setCaboose(true);
        car.setFred(true);
        car.setPassenger(true);
        car.setCarHazardous(true);
        car.setUtility(true);
        car.setMoves(12);
        car.setValue("$100");
        context = new FieldContext(new MapLookupResolver()
                .map(EntityType.CAR_TYPE, "Boxcar", "ct-1")
                .map(EntityType.RAILROAD, "MVL", "rr-1"), false);
    }
}
