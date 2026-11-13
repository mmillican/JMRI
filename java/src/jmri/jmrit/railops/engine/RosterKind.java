package jmri.jmrit.railops.engine;

import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.Supplier;

import javax.annotation.CheckForNull;

import jmri.jmrit.operations.rollingstock.RollingStock;
import jmri.jmrit.operations.rollingstock.cars.Car;
import jmri.jmrit.operations.rollingstock.engines.Engine;
import jmri.jmrit.railops.api.ApiException;
import jmri.jmrit.railops.api.RailOpsClient;
import jmri.jmrit.railops.api.model.EntityType;
import jmri.jmrit.railops.api.model.RosterModels;
import jmri.jmrit.railops.api.model.SyncModels;
import jmri.jmrit.railops.api.model.SyncRequests;
import jmri.jmrit.railops.fields.CarFields;
import jmri.jmrit.railops.fields.EngineFields;
import jmri.jmrit.railops.fields.FieldSpec;
import jmri.jmrit.railops.jmri.OperationsRoster;

/**
 * Everything the sync engine needs to treat cars and locomotives alike.
 *
 * @param <J> the JMRI item
 * @param <A> the RailOps response
 * @param <U> the RailOps upsert row
 */
public final class RosterKind<J extends RollingStock, A, U extends SyncRequests.UpsertRow> {

    /** Creates a JMRI item. */
    @FunctionalInterface
    public interface Create<J> {
        J create(OperationsRoster roster, String road, String number) throws OperationsRoster.RenumberCollisionException;
    }

    /** Writes values to a JMRI item. */
    @FunctionalInterface
    public interface Write<J extends RollingStock> {
        void write(OperationsRoster roster, J item, Map<FieldSpec<J, ?, ?>, String> values)
                throws OperationsRoster.RenumberCollisionException;
    }

    /** Lists every RailOps item of the kind. */
    @FunctionalInterface
    public interface ListAll<A> {
        List<A> list(RailOpsClient client) throws ApiException, InterruptedException;
    }

    /** Fetches RailOps items by ID. */
    @FunctionalInterface
    public interface Fetch<A> {
        SyncModels.FetchResult<A> fetch(RailOpsClient client, List<String> ids) throws ApiException, InterruptedException;
    }

    /** Sends one upsert batch. */
    @FunctionalInterface
    public interface Upsert<A, U> {
        SyncModels.UpsertResult<A> upsert(RailOpsClient client, String installationId, List<U> rows)
                throws ApiException, InterruptedException;
    }

    public static final RosterKind<Car, RosterModels.Car, SyncRequests.CarUpsertRow> CARS = new RosterKind<>(
            EntityType.CAR, CarFields.ALL, CarFields.ROAD, CarFields.NUMBER, CarFields.TYPE, null,
            c -> c.id, c -> c.railroad, SyncRequests.CarUpsertRow::new,
            OperationsRoster::getCars, OperationsRoster::findCarById, OperationsRoster::readCar,
            OperationsRoster::createCar, OperationsRoster::writeCar, OperationsRoster::deleteCar,
            RailOpsClient::getAllCars, RailOpsClient::fetchCars, RailOpsClient::upsertCars);

    public static final RosterKind<Engine, RosterModels.Locomotive, SyncRequests.LocomotiveUpsertRow> LOCOMOTIVES =
            new RosterKind<>(
                    EntityType.LOCOMOTIVE, EngineFields.ALL, EngineFields.ROAD, EngineFields.NUMBER, EngineFields.MODEL,
                    EngineFields.MODEL, l -> l.id, l -> l.railroad, SyncRequests.LocomotiveUpsertRow::new,
                    OperationsRoster::getEngines, OperationsRoster::findEngineById, OperationsRoster::readEngine,
                    OperationsRoster::createEngine, OperationsRoster::writeEngine, OperationsRoster::deleteEngine,
                    RailOpsClient::getAllLocomotives, RailOpsClient::fetchLocomotives, RailOpsClient::upsertLocomotives);

    private final EntityType _type;
    private final List<FieldSpec<J, A, U>> _fields;
    private final FieldSpec<J, A, U> _road;
    private final FieldSpec<J, A, U> _number;
    private final FieldSpec<J, A, U> _required;
    private final FieldSpec<J, A, U> _model;
    private final Function<A, String> _apiId;
    private final Function<A, RosterModels.Railroad> _apiRailroad;
    private final Supplier<U> _newRow;
    private final Function<OperationsRoster, List<J>> _list;
    private final BiFunction<OperationsRoster, String, J> _find;
    private final BiFunction<OperationsRoster, J, Map<FieldSpec<J, ?, ?>, String>> _read;
    private final Create<J> _create;
    private final Write<J> _write;
    private final BiConsumer<OperationsRoster, J> _delete;
    private final ListAll<A> _listApi;
    private final Fetch<A> _fetch;
    private final Upsert<A, U> _upsert;

    private RosterKind(EntityType type, List<FieldSpec<J, A, U>> fields, FieldSpec<J, A, U> road,
            FieldSpec<J, A, U> number, FieldSpec<J, A, U> required, @CheckForNull FieldSpec<J, A, U> model,
            Function<A, String> apiId, Function<A, RosterModels.Railroad> apiRailroad, Supplier<U> newRow,
            Function<OperationsRoster, List<J>> list, BiFunction<OperationsRoster, String, J> find,
            BiFunction<OperationsRoster, J, Map<FieldSpec<J, ?, ?>, String>> read,
            Create<J> create, Write<J> write, BiConsumer<OperationsRoster, J> delete, ListAll<A> listApi,
            Fetch<A> fetch, Upsert<A, U> upsert) {
        _type = type;
        _fields = fields;
        _road = road;
        _number = number;
        _required = required;
        _model = model;
        _apiId = apiId;
        _apiRailroad = apiRailroad;
        _newRow = newRow;
        _list = list;
        _find = find;
        _read = read;
        _create = create;
        _write = write;
        _delete = delete;
        _listApi = listApi;
        _fetch = fetch;
        _upsert = upsert;
    }

    public EntityType getType() {
        return _type;
    }

    /**
     * @return the synced fields, in write order
     */
    public List<FieldSpec<J, A, U>> getFields() {
        return _fields;
    }

    public FieldSpec<J, A, U> getRoad() {
        return _road;
    }

    public FieldSpec<J, A, U> getNumber() {
        return _number;
    }

    /**
     * @return the lookup RailOps needs to create an item: car type or locomotive model
     */
    public FieldSpec<J, A, U> getRequired() {
        return _required;
    }

    /**
     * @return the engine model field, whose value decides which {@link FieldSpec#isOnModel()}
     *         values an item shares with others; null for cars
     */
    @CheckForNull
    public FieldSpec<J, A, U> getModel() {
        return _model;
    }

    public String apiId(A item) {
        return _apiId.apply(item);
    }

    /**
     * @param item a RailOps item
     * @return its reporting mark and road number, for display
     */
    public String apiLabel(A item) {
        RosterModels.Railroad r = _apiRailroad.apply(item);
        String number = _number.readApi(item);
        return (r == null || r.reportingMark == null ? "?" : r.reportingMark) + " " + (number == null ? "" : number);
    }

    public U newRow() {
        return _newRow.get();
    }

    public List<J> list(OperationsRoster roster) {
        return _list.apply(roster);
    }

    /**
     * @param roster the JMRI roster
     * @param id     a JMRI operations ID
     * @return the item, or null
     */
    @CheckForNull
    public J find(OperationsRoster roster, String id) {
        return _find.apply(roster, id);
    }

    public void delete(OperationsRoster roster, J item) {
        _delete.accept(roster, item);
    }

    public Map<FieldSpec<J, ?, ?>, String> read(OperationsRoster roster, J item) {
        return _read.apply(roster, item);
    }

    public J create(OperationsRoster roster, String road, String number) throws OperationsRoster.RenumberCollisionException {
        return _create.create(roster, road, number);
    }

    public void write(OperationsRoster roster, J item, Map<FieldSpec<J, ?, ?>, String> values)
            throws OperationsRoster.RenumberCollisionException {
        _write.write(roster, item, values);
    }

    public List<A> listApi(RailOpsClient client) throws ApiException, InterruptedException {
        return _listApi.list(client);
    }

    /**
     * @param client the API client
     * @param ids    at most {@link RailOpsClient#MAX_FETCH_BATCH} IDs
     * @return the items found and the IDs that were not
     * @throws ApiException         if the call fails
     * @throws InterruptedException if interrupted
     */
    public SyncModels.FetchResult<A> fetch(RailOpsClient client, List<String> ids)
            throws ApiException, InterruptedException {
        return _fetch.fetch(client, ids);
    }

    public SyncModels.UpsertResult<A> upsert(RailOpsClient client, String installationId, List<U> rows)
            throws ApiException, InterruptedException {
        return _upsert.upsert(client, installationId, rows);
    }
}
