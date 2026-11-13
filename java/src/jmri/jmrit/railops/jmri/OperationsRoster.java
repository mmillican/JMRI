package jmri.jmrit.railops.jmri;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.TreeMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import javax.annotation.CheckForNull;

import jmri.InstanceManager;
import jmri.jmrit.operations.rollingstock.RollingStock;
import jmri.jmrit.operations.rollingstock.RollingStockManager;
import jmri.jmrit.operations.rollingstock.cars.Car;
import jmri.jmrit.operations.rollingstock.cars.CarManager;
import jmri.jmrit.operations.rollingstock.engines.Engine;
import jmri.jmrit.operations.rollingstock.engines.EngineManager;
import jmri.jmrit.operations.rollingstock.engines.EngineModels;
import jmri.jmrit.operations.setup.Setup;
import jmri.jmrit.railops.api.model.EntityType;
import jmri.jmrit.railops.fields.CarFields;
import jmri.jmrit.railops.fields.EngineFields;
import jmri.jmrit.railops.fields.FieldSpec;
import jmri.util.ThreadingUtil;

/**
 * Reads and writes JMRI operations cars and engines through their managers.
 * <p>
 * Every read and write runs on JMRI's layout thread, because operations frames listen to
 * these managers and some getters have side effects ({@code Engine.getLength()} can update
 * the stored length). Callers on a background thread block until it is done.
 */
public class OperationsRoster {

    /** The road and number already belong to another item; nothing was written. */
    public static class RenumberCollisionException extends Exception {
        private final String _id;

        public RenumberCollisionException(String id) {
            super("Another item already has ID " + id);
            _id = id;
        }

        /**
         * @return the JMRI ID that is already taken
         */
        public String getId() {
            return _id;
        }
    }

    private final CarManager _cars;
    private final EngineManager _engines;

    public OperationsRoster() {
        this(InstanceManager.getDefault(CarManager.class), InstanceManager.getDefault(EngineManager.class));
    }

    public OperationsRoster(CarManager cars, EngineManager engines) {
        _cars = cars;
        _engines = engines;
    }

    /**
     * @return true when the profile's operations lengths are in meters
     */
    public boolean isMetric() {
        return !Setup.FEET.equals(Setup.getLengthUnit());
    }

    public List<Car> getCars() {
        return onLayout(() -> new ArrayList<>(_cars.getList()));
    }

    public List<Engine> getEngines() {
        return onLayout(() -> new ArrayList<>(_engines.getList()));
    }

    @CheckForNull
    public Car findCar(String road, String number) {
        return onLayout(() -> _cars.getByRoadAndNumber(road, number));
    }

    @CheckForNull
    public Engine findEngine(String road, String number) {
        return onLayout(() -> _engines.getByRoadAndNumber(road, number));
    }

    /**
     * @param id a JMRI operations ID (road + number)
     * @return the car, or null
     */
    @CheckForNull
    public Car findCarById(String id) {
        return onLayout(() -> _cars.getById(id));
    }

    /**
     * @param id a JMRI operations ID (road + number)
     * @return the engine, or null
     */
    @CheckForNull
    public Engine findEngineById(String id) {
        return onLayout(() -> _engines.getById(id));
    }

    /**
     * Delete a car from the JMRI roster.
     *
     * @param car the car
     */
    public void deleteCar(Car car) {
        ThreadingUtil.runOnLayout(() -> _cars.deregister(car));
    }

    /**
     * Delete an engine from the JMRI roster.
     *
     * @param engine the engine
     */
    public void deleteEngine(Engine engine) {
        ThreadingUtil.runOnLayout(() -> _engines.deregister(engine));
    }

    /**
     * Count how many cars and engines use each road, car type and engine model.
     *
     * @return for {@link EntityType#RAILROAD}, {@link EntityType#CAR_TYPE} and
     *         {@link EntityType#LOCOMOTIVE_MODEL}: normalized JMRI value to number of items, sorted
     */
    public Map<EntityType, Map<String, Integer>> lookupUsage() {
        return onLayout(() -> {
            Map<EntityType, Map<String, Integer>> usage = new EnumMap<>(EntityType.class);
            usage.put(EntityType.RAILROAD, new TreeMap<>());
            usage.put(EntityType.CAR_TYPE, new TreeMap<>());
            usage.put(EntityType.LOCOMOTIVE_MODEL, new TreeMap<>());
            for (Car car : _cars.getList()) {
                count(usage.get(EntityType.RAILROAD), CarFields.ROAD.readJmri(car));
                count(usage.get(EntityType.CAR_TYPE), CarFields.TYPE.readJmri(car));
            }
            for (Engine engine : _engines.getList()) {
                count(usage.get(EntityType.RAILROAD), EngineFields.ROAD.readJmri(engine));
                count(usage.get(EntityType.LOCOMOTIVE_MODEL), EngineFields.MODEL.readJmri(engine));
            }
            return usage;
        });
    }

    private static void count(Map<String, Integer> counts, @CheckForNull String value) {
        if (value != null) {
            counts.merge(value, 1, Integer::sum);
        }
    }

    /**
     * @param model a JMRI engine model name
     * @return the model's JMRI type (Diesel, Steam and so on), or null when not set
     */
    @CheckForNull
    public String getModelType(String model) {
        return onLayout(() -> blankToNull(InstanceManager.getDefault(EngineModels.class).getModelType(model)));
    }

    /**
     * @param model a JMRI engine model name
     * @return the model's horsepower text, or null when not set
     */
    @CheckForNull
    public String getModelHorsepower(String model) {
        return onLayout(() -> blankToNull(InstanceManager.getDefault(EngineModels.class).getModelHorsepower(model)));
    }

    @CheckForNull
    private static String blankToNull(@CheckForNull String s) {
        return s == null || s.trim().isEmpty() ? null : s.trim();
    }

    /**
     * @param car a JMRI car
     * @return each car field's normalized JMRI value (null when absent), in field order
     */
    public Map<FieldSpec<Car, ?, ?>, String> readCar(Car car) {
        return read(car, CarFields.ALL);
    }

    /**
     * @param engine a JMRI engine
     * @return each engine field's normalized JMRI value (null when absent), in field order
     */
    public Map<FieldSpec<Engine, ?, ?>, String> readEngine(Engine engine) {
        return read(engine, EngineFields.ALL);
    }

    /**
     * Create a car, or fail if one with that road and number exists.
     *
     * @param road   JMRI road name
     * @param number road number
     * @return the new car
     * @throws RenumberCollisionException if the road and number are taken
     */
    public Car createCar(String road, String number) throws RenumberCollisionException {
        return create(_cars, CarFields.ROAD, road, number);
    }

    /**
     * Create an engine, or fail if one with that road and number exists.
     *
     * @param road   JMRI road name
     * @param number road number
     * @return the new engine
     * @throws RenumberCollisionException if the road and number are taken
     */
    public Engine createEngine(String road, String number) throws RenumberCollisionException {
        return create(_engines, EngineFields.ROAD, road, number);
    }

    /**
     * Write values to a car in field order. Only fields present in {@code values} are written;
     * a null value clears the field where JMRI allows it.
     *
     * @param car    the car
     * @param values JMRI-form values by field
     * @throws RenumberCollisionException if a new road or number would collide with another
     *                                    car; nothing is written
     */
    public void writeCar(Car car, Map<FieldSpec<Car, ?, ?>, String> values) throws RenumberCollisionException {
        write(_cars, car, CarFields.ALL, values);
    }

    /**
     * Write values to an engine in field order. See {@link #writeCar}.
     *
     * @param engine the engine
     * @param values JMRI-form values by field
     * @throws RenumberCollisionException if a new road or number would collide; nothing is written
     */
    public void writeEngine(Engine engine, Map<FieldSpec<Engine, ?, ?>, String> values) throws RenumberCollisionException {
        write(_engines, engine, EngineFields.ALL, values);
    }

    private <J extends RollingStock> Map<FieldSpec<J, ?, ?>, String> read(J item, List<? extends FieldSpec<J, ?, ?>> fields) {
        return onLayout(() -> {
            Map<FieldSpec<J, ?, ?>, String> values = new LinkedHashMap<>();
            for (FieldSpec<J, ?, ?> f : fields) {
                values.put(f, f.readJmri(item));
            }
            return values;
        });
    }

    private <J extends RollingStock> J create(RollingStockManager<J> manager, FieldSpec<J, ?, ?> roadField,
            String road, String number) throws RenumberCollisionException {
        AtomicReference<RenumberCollisionException> failure = new AtomicReference<>();
        J created = onLayout(() -> {
            if (manager.getByRoadAndNumber(road, number) != null) {
                failure.set(new RenumberCollisionException(RollingStock.createId(road, number)));
                return null;
            }
            manager.newRS(road, number);
            J item = manager.getByRoadAndNumber(road, number);
            roadField.writeJmri(item, road); // registers the road name
            return item;
        });
        if (failure.get() != null) {
            throw failure.get();
        }
        return created;
    }

    private <J extends RollingStock> void write(RollingStockManager<J> manager, J item,
            List<? extends FieldSpec<J, ?, ?>> fields, Map<? extends FieldSpec<J, ?, ?>, String> values)
            throws RenumberCollisionException {
        AtomicReference<RenumberCollisionException> failure = new AtomicReference<>();
        ThreadingUtil.runOnLayout(() -> {
            String road = item.getRoadName();
            String number = item.getNumber();
            for (FieldSpec<J, ?, ?> f : fields) {
                if (f.isIdentity() && values.containsKey(f) && values.get(f) != null) {
                    if (f.getLookupType() != null) {
                        road = values.get(f);
                    } else {
                        number = values.get(f);
                    }
                }
            }
            J existing = manager.getByRoadAndNumber(road, number);
            if (existing != null && existing != item) {
                // JMRI would dispose one of them on the ID clash
                failure.set(new RenumberCollisionException(RollingStock.createId(road, number)));
                return;
            }
            FieldSpec<J, ?, ?> roadField = null;
            FieldSpec<J, ?, ?> numberField = null;
            for (FieldSpec<J, ?, ?> f : fields) {
                if (f.isIdentity()) {
                    if (f.getLookupType() != null) {
                        roadField = f;
                    } else {
                        numberField = f;
                    }
                }
            }
            renumber(manager, item, roadField, numberField, road, number);
            for (FieldSpec<J, ?, ?> f : fields) {
                if (!f.isIdentity() && values.containsKey(f)) {
                    f.writeJmri(item, values.get(f));
                }
            }
        });
        if (failure.get() != null) {
            throw failure.get();
        }
    }

    /**
     * Change road and number without passing through an ID another item holds. JMRI re-keys
     * the item after each setter, and disposes one of two items that share an ID, so when both
     * change, the intermediate ID matters too.
     */
    private static <J extends RollingStock> void renumber(RollingStockManager<J> manager, J item,
            FieldSpec<J, ?, ?> roadField, FieldSpec<J, ?, ?> numberField, String road, String number) {
        boolean roadChanges = !road.equals(item.getRoadName());
        boolean numberChanges = !number.equals(item.getNumber());
        if (!roadChanges && !numberChanges) {
            return;
        }
        if (!numberChanges) {
            roadField.writeJmri(item, road);
            return;
        }
        if (!roadChanges) {
            numberField.writeJmri(item, number);
            return;
        }
        if (isFree(manager, item, road, item.getNumber())) {
            roadField.writeJmri(item, road);
            numberField.writeJmri(item, number);
        } else if (isFree(manager, item, item.getRoadName(), number)) {
            numberField.writeJmri(item, number);
            roadField.writeJmri(item, road);
        } else {
            // both intermediate IDs are taken: go through a number nobody has
            String temp = number;
            do {
                temp = temp + "~"; // NOI18N
            } while (!isFree(manager, item, item.getRoadName(), temp) || !isFree(manager, item, road, temp));
            numberField.writeJmri(item, temp);
            roadField.writeJmri(item, road);
            numberField.writeJmri(item, number);
        }
    }

    private static <J extends RollingStock> boolean isFree(RollingStockManager<J> manager, J item, String road, String number) {
        J other = manager.getByRoadAndNumber(road, number);
        return other == null || other == item;
    }

    private static <T> T onLayout(Supplier<T> s) {
        AtomicReference<T> result = new AtomicReference<>();
        ThreadingUtil.runOnLayout(() -> result.set(s.get()));
        return result.get();
    }
}
