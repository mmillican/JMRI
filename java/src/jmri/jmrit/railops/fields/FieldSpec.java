package jmri.jmrit.railops.fields;

import java.util.Objects;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;

import javax.annotation.CheckForNull;

import jmri.jmrit.operations.rollingstock.RollingStock;
import jmri.jmrit.railops.api.model.EntityType;
import jmri.jmrit.railops.api.model.SyncRequests;

/**
 * One synced field: owner, JMRI accessors, RailOps accessors and the conversions between them.
 *
 * @param <J> the JMRI item (car or engine)
 * @param <A> the RailOps response (car or locomotive)
 * @param <U> the RailOps upsert row
 */
public final class FieldSpec<J extends RollingStock, A, U extends SyncRequests.UpsertRow> {

    /** Converts a normalized value from one side's form to the other's. */
    @FunctionalInterface
    public interface Converter {
        @CheckForNull
        String convert(@CheckForNull String value, FieldContext context) throws FieldValueException;
    }

    private final String _name;
    private final Owner _owner;
    private final boolean _identity;
    private final EntityType _lookupType;
    private final boolean _onModel;
    private final boolean _comment;
    private final boolean _clearsInJmri;
    private final Function<J, String> _jmriGet;
    private final BiConsumer<J, String> _jmriSet;
    private final Consumer<String> _register;
    private final Function<A, String> _apiGet;
    private final BiConsumer<U, String> _apiSet;
    private final Converter _toApi;
    private final Converter _toJmri;

    private FieldSpec(Builder<J, A, U> b) {
        _name = Objects.requireNonNull(b.name);
        _owner = Objects.requireNonNull(b.owner);
        _identity = b.identity;
        _lookupType = b.lookupType;
        _onModel = b.onModel;
        _comment = b.comment;
        _clearsInJmri = b.clearsInJmri;
        _jmriGet = Objects.requireNonNull(b.jmriGet);
        _jmriSet = Objects.requireNonNull(b.jmriSet);
        _register = b.register;
        _apiGet = Objects.requireNonNull(b.apiGet);
        _apiSet = Objects.requireNonNull(b.apiSet);
        _toApi = Objects.requireNonNull(b.toApi);
        _toJmri = Objects.requireNonNull(b.toJmri);
    }

    /**
     * @return a stable name, used in the state file and the conflict log
     */
    public String getName() {
        return _name;
    }

    public Owner getOwner() {
        return _owner;
    }

    /**
     * @return true for road and number, which form JMRI's ID and RailOps' natural key
     */
    public boolean isIdentity() {
        return _identity;
    }

    /**
     * @return the lookup kind when the value is mapped through lookup links, else null
     */
    @CheckForNull
    public EntityType getLookupType() {
        return _lookupType;
    }

    /**
     * @return true when JMRI stores the value on the engine model, so writing it changes
     *         every engine of that model
     */
    public boolean isOnModel() {
        return _onModel;
    }

    /**
     * @return true for the comment field, which syncs only when comment sync is on
     */
    public boolean isComment() {
        return _comment;
    }

    /**
     * @param item a JMRI car or engine
     * @return the normalized JMRI value, or null when absent
     */
    @CheckForNull
    public String readJmri(J item) {
        return Values.text(_jmriGet.apply(item));
    }

    /**
     * Set the value on a JMRI item, registering it in JMRI's name list first. Road, number,
     * lookups and lengths are never cleared in JMRI: a null leaves them as they are.
     *
     * @param item      the JMRI car or engine
     * @param jmriValue the value in JMRI form, or null to clear
     */
    public void writeJmri(J item, @CheckForNull String jmriValue) {
        if (jmriValue == null) {
            if (_clearsInJmri) {
                _jmriSet.accept(item, RollingStock.NONE);
            }
            return;
        }
        if (_register != null) {
            _register.accept(jmriValue);
        }
        _jmriSet.accept(item, jmriValue);
    }

    /**
     * @param response a RailOps car or locomotive
     * @return the normalized RailOps value (an ID for lookups), or null when absent
     */
    @CheckForNull
    public String readApi(A response) {
        return Values.text(_apiGet.apply(response));
    }

    /**
     * Put the value on an upsert row. A null clears a plain field in RailOps; for road,
     * number and lookups a null leaves the row's field unset.
     *
     * @param row      the upsert row
     * @param apiValue the value in RailOps form, or null
     */
    public void writeApi(U row, @CheckForNull String apiValue) {
        _apiSet.accept(row, apiValue);
    }

    /**
     * @param jmriValue a normalized JMRI value
     * @param context   lookups and units
     * @return the value in RailOps form, or null when absent
     * @throws FieldValueException if the value is unmapped or cannot be stored in RailOps
     */
    @CheckForNull
    public String toApi(@CheckForNull String jmriValue, FieldContext context) throws FieldValueException {
        return _toApi.convert(jmriValue, context);
    }

    /**
     * @param apiValue a normalized RailOps value
     * @param context  lookups and units
     * @return the value in JMRI form, or null when absent
     * @throws FieldValueException if the value is unmapped or cannot be stored in JMRI
     */
    @CheckForNull
    public String toJmri(@CheckForNull String apiValue, FieldContext context) throws FieldValueException {
        return _toJmri.convert(apiValue, context);
    }

    @Override
    public String toString() {
        return _name;
    }

    static <J extends RollingStock, A, U extends SyncRequests.UpsertRow> Builder<J, A, U> builder(String name, Owner owner) {
        return new Builder<>(name, owner);
    }

    /** Converter for plain text that needs no change between the sides. */
    static final Converter TEXT = (v, c) -> Values.text(v);

    /**
     * Converter for lookups, from JMRI name to RailOps ID.
     *
     * @param field the field name
     * @param type  the lookup kind
     * @return the converter
     */
    static Converter lookupToApi(String field, EntityType type) {
        return (v, c) -> {
            String name = Values.text(v);
            if (name == null) {
                return null;
            }
            String id = c.getLookups().railOpsId(type, name);
            if (id == null) {
                throw new FieldValueException(FieldValueException.Reason.UNMAPPED_LOOKUP, field, name);
            }
            return id;
        };
    }

    /**
     * Converter for lookups, from RailOps ID to JMRI name.
     *
     * @param field the field name
     * @param type  the lookup kind
     * @return the converter
     */
    static Converter lookupToJmri(String field, EntityType type) {
        return (v, c) -> {
            String id = Values.text(v);
            if (id == null) {
                return null;
            }
            String name = c.getLookups().jmriName(type, id);
            if (name == null) {
                throw new FieldValueException(FieldValueException.Reason.UNMAPPED_LOOKUP, field, id);
            }
            return name;
        };
    }

    static final class Builder<J extends RollingStock, A, U extends SyncRequests.UpsertRow> {
        private final String name;
        private final Owner owner;
        private boolean identity;
        private EntityType lookupType;
        private boolean onModel;
        private boolean comment;
        private boolean clearsInJmri = true;
        private Function<J, String> jmriGet;
        private BiConsumer<J, String> jmriSet;
        private Consumer<String> register;
        private Function<A, String> apiGet;
        private BiConsumer<U, String> apiSet;
        private Converter toApi;
        private Converter toJmri;

        private Builder(String name, Owner owner) {
            this.name = name;
            this.owner = owner;
        }

        Builder<J, A, U> identity() {
            identity = true;
            clearsInJmri = false;
            return this;
        }

        Builder<J, A, U> lookup(EntityType type) {
            lookupType = type;
            clearsInJmri = false;
            toApi = lookupToApi(name, type);
            toJmri = lookupToJmri(name, type);
            return this;
        }

        Builder<J, A, U> onModel() {
            onModel = true;
            return this;
        }

        Builder<J, A, U> comment() {
            comment = true;
            return this;
        }

        Builder<J, A, U> neverClearInJmri() {
            clearsInJmri = false;
            return this;
        }

        Builder<J, A, U> jmri(Function<J, String> get, BiConsumer<J, String> set) {
            jmriGet = get;
            jmriSet = set;
            return this;
        }

        Builder<J, A, U> register(Consumer<String> r) {
            register = r;
            return this;
        }

        Builder<J, A, U> api(Function<A, String> get, BiConsumer<U, String> set) {
            apiGet = get;
            apiSet = set;
            return this;
        }

        Builder<J, A, U> convert(Converter toApiConverter, Converter toJmriConverter) {
            toApi = toApiConverter;
            toJmri = toJmriConverter;
            return this;
        }

        FieldSpec<J, A, U> build() {
            return new FieldSpec<>(this);
        }
    }
}
