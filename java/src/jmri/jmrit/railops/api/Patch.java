package jmri.jmrit.railops.api;

import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.databind.JsonSerializer;
import com.fasterxml.jackson.databind.SerializerProvider;
import com.fasterxml.jackson.databind.annotation.JsonSerialize;

import java.io.IOException;
import java.util.Objects;

/**
 * A field in a partial update with three states, matching the API's {@code Optional<T>}:
 * absent (leave unchanged), set to null (clear), or set to a value.
 * <p>
 * On the wire an absent field is omitted and a set field is its plain value. The
 * OpenAPI export describes these as {@code {value, isSet}} objects, which is not
 * what the server reads. {@link Json#mapper()} is configured to omit absent fields.
 *
 * @param <T> the value type
 */
@JsonSerialize(using = Patch.Serializer.class)
public final class Patch<T> {

    private static final Patch<?> ABSENT = new Patch<>(false, null);

    private final boolean _set;
    private final T _value;

    private Patch(boolean set, T value) {
        _set = set;
        _value = value;
    }

    /**
     * @param <T> the value type
     * @return a patch that leaves the field unchanged
     */
    @SuppressWarnings("unchecked")
    public static <T> Patch<T> absent() {
        return (Patch<T>) ABSENT;
    }

    /**
     * @param <T>   the value type
     * @param value the new value, or null to clear the field
     * @return a patch that sets the field
     */
    public static <T> Patch<T> of(T value) {
        return new Patch<>(true, value);
    }

    /**
     * @param <T> the value type
     * @return a patch that clears the field
     */
    public static <T> Patch<T> clear() {
        return new Patch<>(true, null);
    }

    public boolean isSet() {
        return _set;
    }

    public T getValue() {
        return _value;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof Patch)) {
            return false;
        }
        Patch<?> other = (Patch<?>) o;
        return _set == other._set && Objects.equals(_value, other._value);
    }

    @Override
    public int hashCode() {
        return Objects.hash(_set, _value);
    }

    @Override
    public String toString() {
        return _set ? "Patch[" + _value + "]" : "Patch[absent]";
    }

    /**
     * Writes a set patch as its plain value. Absent patches report themselves as
     * empty, so a {@code NON_EMPTY} inclusion rule drops them.
     */
    static final class Serializer extends JsonSerializer<Patch<?>> {
        @Override
        public void serialize(Patch<?> value, JsonGenerator gen, SerializerProvider provider) throws IOException {
            if (value.getValue() == null) {
                gen.writeNull();
            } else {
                provider.defaultSerializeValue(value.getValue(), gen);
            }
        }

        @Override
        public boolean isEmpty(SerializerProvider provider, Patch<?> value) {
            return value == null || !value.isSet();
        }
    }
}
