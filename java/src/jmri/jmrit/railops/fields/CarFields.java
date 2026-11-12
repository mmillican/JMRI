package jmri.jmrit.railops.fields;

import java.util.List;

import jmri.InstanceManager;
import jmri.jmrit.operations.rollingstock.cars.Car;
import jmri.jmrit.operations.rollingstock.cars.CarColors;
import jmri.jmrit.operations.rollingstock.cars.CarLengths;
import jmri.jmrit.operations.rollingstock.cars.CarRoads;
import jmri.jmrit.operations.rollingstock.cars.CarTypes;
import jmri.jmrit.railops.api.Patch;
import jmri.jmrit.railops.api.model.EntityType;
import jmri.jmrit.railops.api.model.RosterModels;
import jmri.jmrit.railops.api.model.SyncRequests.CarUpsertRow;

/**
 * The car fields synced in Phase 1.
 * <p>
 * Checked against JMRI 5.x source and a real profile (2026-11-12):
 * <ul>
 * <li>Length is a whole number string in the profile's length unit (Setup feet or meters);
 * RailOps is always scale feet. Body length only; JMRI adds coupler length itself.</li>
 * <li>Built is free text. JMRI documents {@code YYYY}, {@code MM-YY} (1900s) and
 * {@code MM-YYYY}; anything else is held, not sent.</li>
 * <li>Owner, weight, the car flags, kernel, moves, value, RFID and division are JMRI-only and
 * are never read or written here.</li>
 * </ul>
 */
public final class CarFields {

    public static final FieldSpec<Car, RosterModels.Car, CarUpsertRow> ROAD =
            FieldSpec.<Car, RosterModels.Car, CarUpsertRow>builder("road", Owner.RAILOPS)
                    .identity()
                    .lookup(EntityType.RAILROAD)
                    .jmri(Car::getRoadName, Car::setRoadName)
                    .register(n -> InstanceManager.getDefault(CarRoads.class).addName(n))
                    .api(c -> c.railroad == null ? null : c.railroad.id, (r, v) -> {
                        if (v != null) {
                            r.railroadId = v;
                        }
                    })
                    .build();

    public static final FieldSpec<Car, RosterModels.Car, CarUpsertRow> NUMBER =
            FieldSpec.<Car, RosterModels.Car, CarUpsertRow>builder("number", Owner.RAILOPS)
                    .identity()
                    .jmri(Car::getNumber, Car::setNumber)
                    .api(c -> c.roadNumber, (r, v) -> {
                        if (v != null) {
                            r.roadNumber = v;
                        }
                    })
                    .convert(FieldSpec.TEXT, FieldSpec.TEXT)
                    .build();

    public static final FieldSpec<Car, RosterModels.Car, CarUpsertRow> TYPE =
            FieldSpec.<Car, RosterModels.Car, CarUpsertRow>builder("type", Owner.RAILOPS)
                    .lookup(EntityType.CAR_TYPE)
                    .jmri(Car::getTypeName, Car::setTypeName)
                    .register(n -> InstanceManager.getDefault(CarTypes.class).addName(n))
                    .api(c -> c.carType == null ? null : c.carType.id, (r, v) -> {
                        if (v != null) {
                            r.carTypeId = Patch.of(v);
                        }
                    })
                    .build();

    public static final FieldSpec<Car, RosterModels.Car, CarUpsertRow> LENGTH =
            FieldSpec.<Car, RosterModels.Car, CarUpsertRow>builder("length", Owner.RAILOPS)
                    .neverClearInJmri()
                    .jmri(Car::getLength, Car::setLength)
                    .register(n -> InstanceManager.getDefault(CarLengths.class).addName(n))
                    .api(c -> c.length == null ? null : c.length.toString(),
                            (r, v) -> r.length = v == null ? Patch.clear() : Patch.of(Integer.valueOf(v)))
                    .convert((v, c) -> Values.lengthToApi("length", v, c.isMetric()),
                            (v, c) -> Values.lengthToJmri("length", v, c.isMetric()))
                    .build();

    public static final FieldSpec<Car, RosterModels.Car, CarUpsertRow> COLOR =
            FieldSpec.<Car, RosterModels.Car, CarUpsertRow>builder("color", Owner.RAILOPS)
                    .jmri(Car::getColorName, Car::setColorName)
                    .register(n -> InstanceManager.getDefault(CarColors.class).addName(n))
                    .api(c -> c.color, (r, v) -> r.color = v == null ? Patch.clear() : Patch.of(v))
                    .convert(FieldSpec.TEXT, FieldSpec.TEXT)
                    .build();

    public static final FieldSpec<Car, RosterModels.Car, CarUpsertRow> BUILT =
            FieldSpec.<Car, RosterModels.Car, CarUpsertRow>builder("built", Owner.RAILOPS)
                    .jmri(Car::getBuilt, Car::setBuilt)
                    .api(c -> c.buildDate, (r, v) -> r.buildDate = v == null ? Patch.clear() : Patch.of(v))
                    .convert((v, c) -> Values.builtToApi("built", v), (v, c) -> Values.builtToJmri("built", v))
                    .build();

    public static final FieldSpec<Car, RosterModels.Car, CarUpsertRow> COMMENT =
            FieldSpec.<Car, RosterModels.Car, CarUpsertRow>builder("comment", Owner.NEGOTIATED)
                    .comment()
                    .jmri(Car::getComment, Car::setComment)
                    .api(c -> c.notes, (r, v) -> r.notes = v == null ? Patch.clear() : Patch.of(v))
                    .convert(FieldSpec.TEXT, FieldSpec.TEXT)
                    .build();

    /** Every synced car field, in the order they are written. */
    public static final List<FieldSpec<Car, RosterModels.Car, CarUpsertRow>> ALL =
            List.of(ROAD, NUMBER, TYPE, LENGTH, COLOR, BUILT, COMMENT);

    private CarFields() {
    }
}
