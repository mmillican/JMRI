package jmri.jmrit.railops.fields;

import javax.annotation.CheckForNull;

/**
 * A value that cannot be converted for the other side. The row holding it is held back
 * rather than sent with the field dropped.
 */
public class FieldValueException extends Exception {

    public enum Reason {
        /** A road, car type or model with no lookup mapping yet. */
        UNMAPPED_LOOKUP,
        /** A value the other side cannot store, such as a free-text built date. */
        INVALID_VALUE
    }

    private final Reason _reason;
    private final String _field;
    private final String _value;

    public FieldValueException(Reason reason, String field, @CheckForNull String value) {
        super(reason + " for " + field + ": " + value);
        _reason = reason;
        _field = field;
        _value = value;
    }

    public Reason getReason() {
        return _reason;
    }

    /**
     * @return the field's name, as in {@link FieldSpec#getName()}
     */
    public String getField() {
        return _field;
    }

    @CheckForNull
    public String getValue() {
        return _value;
    }
}
