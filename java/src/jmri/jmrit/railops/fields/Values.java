package jmri.jmrit.railops.fields;

import java.time.Year;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.annotation.CheckForNull;

/**
 * Normalizers and conversions shared by the field specs.
 */
public final class Values {

    /** RailOps' sentinel for unknown text values such as color. */
    static final String UNKNOWN = "Unknown"; // NOI18N

    static final double METERS_PER_FOOT = 0.3048;

    /** RailOps rejects build years below this (it stores them as unknown). */
    static final int MIN_YEAR = 1800;

    private static final Pattern YEAR = Pattern.compile("(\\d{4})");
    private static final Pattern JMRI_MONTH_YEAR = Pattern.compile("(\\d{1,2})-(\\d{2}|\\d{4})");
    private static final Pattern API_MONTH_YEAR = Pattern.compile("(\\d{1,2})/(\\d{4})");

    private Values() {
    }

    /**
     * Trim; blank and {@code Unknown} (any case) become null.
     *
     * @param s a value from either side
     * @return the normalized text, or null for absent
     */
    @CheckForNull
    public static String text(@CheckForNull String s) {
        if (s == null) {
            return null;
        }
        String t = s.trim();
        if (t.isEmpty() || t.equalsIgnoreCase(UNKNOWN)) {
            return null;
        }
        return t;
    }

    /**
     * A positive whole number. Blank, {@code Unknown} and 0 are absent (RailOps stores
     * unknown lengths and horsepower as 0).
     *
     * @param field the field name, for errors
     * @param s     the value
     * @return the number as a plain decimal string, or null for absent
     * @throws FieldValueException if the value is not a whole number or is negative
     */
    @CheckForNull
    public static String positiveInt(String field, @CheckForNull String s) throws FieldValueException {
        String t = text(s);
        if (t == null) {
            return null;
        }
        int n;
        try {
            n = Integer.parseInt(t);
        } catch (NumberFormatException e) {
            throw new FieldValueException(FieldValueException.Reason.INVALID_VALUE, field, s);
        }
        if (n < 0) {
            throw new FieldValueException(FieldValueException.Reason.INVALID_VALUE, field, s);
        }
        return n == 0 ? null : Integer.toString(n);
    }

    /**
     * JMRI length to RailOps scale feet.
     *
     * @param field  the field name, for errors
     * @param jmri   the JMRI length
     * @param metric true when JMRI lengths are meters
     * @return feet, or null for absent
     * @throws FieldValueException if the length is not a whole number
     */
    @CheckForNull
    public static String lengthToApi(String field, @CheckForNull String jmri, boolean metric) throws FieldValueException {
        String n = positiveInt(field, jmri);
        if (n == null || !metric) {
            return n;
        }
        return Long.toString(Math.max(1, Math.round(Integer.parseInt(n) / METERS_PER_FOOT)));
    }

    /**
     * RailOps scale feet to a JMRI length.
     *
     * @param field  the field name, for errors
     * @param feet   the RailOps length
     * @param metric true when JMRI lengths are meters
     * @return the JMRI length, or null for absent
     * @throws FieldValueException if the length is not a whole number
     */
    @CheckForNull
    public static String lengthToJmri(String field, @CheckForNull String feet, boolean metric) throws FieldValueException {
        String n = positiveInt(field, feet);
        if (n == null || !metric) {
            return n;
        }
        return Long.toString(Math.max(1, Math.round(Integer.parseInt(n) * METERS_PER_FOOT)));
    }

    /**
     * JMRI's built date to RailOps' build date.
     * <p>
     * JMRI documents {@code YYYY}, {@code MM-YY} (1900s) and {@code MM-YYYY}. RailOps accepts
     * {@code YYYY} and {@code MM/YYYY} and silently stores anything else as unknown, so other
     * text is rejected here rather than sent.
     *
     * @param field the field name, for errors
     * @param jmri  the JMRI built value
     * @return {@code YYYY} or {@code MM/YYYY}, or null for absent
     * @throws FieldValueException if the value is in none of JMRI's documented forms or out of range
     */
    @CheckForNull
    public static String builtToApi(String field, @CheckForNull String jmri) throws FieldValueException {
        String t = text(jmri);
        if (t == null) {
            return null;
        }
        Matcher m = YEAR.matcher(t);
        if (m.matches()) {
            return year(field, jmri, Integer.parseInt(m.group(1)));
        }
        m = JMRI_MONTH_YEAR.matcher(t);
        if (m.matches()) {
            int month = month(field, jmri, m.group(1));
            int y = Integer.parseInt(m.group(2));
            if (m.group(2).length() == 2) {
                y += 1900;
            }
            return String.format("%02d/%s", month, year(field, jmri, y)); // NOI18N
        }
        throw new FieldValueException(FieldValueException.Reason.INVALID_VALUE, field, jmri);
    }

    /**
     * RailOps' build date to JMRI's built date, following JMRI's convention: {@code MM-YY} for
     * the 1900s, {@code MM-YYYY} otherwise.
     *
     * @param field the field name, for errors
     * @param api   {@code YYYY} or {@code MM/YYYY}
     * @return the JMRI value, or null for absent
     * @throws FieldValueException if the value is in neither form
     */
    @CheckForNull
    public static String builtToJmri(String field, @CheckForNull String api) throws FieldValueException {
        String t = text(api);
        if (t == null) {
            return null;
        }
        Matcher m = YEAR.matcher(t);
        if (m.matches()) {
            return t;
        }
        m = API_MONTH_YEAR.matcher(t);
        if (m.matches()) {
            int month = month(field, api, m.group(1));
            int y = Integer.parseInt(m.group(2));
            String year = y >= 1900 && y <= 1999 ? m.group(2).substring(2) : m.group(2);
            return String.format("%02d-%s", month, year); // NOI18N
        }
        throw new FieldValueException(FieldValueException.Reason.INVALID_VALUE, field, api);
    }

    private static int month(String field, String original, String s) throws FieldValueException {
        int month = Integer.parseInt(s);
        if (month < 1 || month > 12) {
            throw new FieldValueException(FieldValueException.Reason.INVALID_VALUE, field, original);
        }
        return month;
    }

    private static String year(String field, String original, int year) throws FieldValueException {
        if (year < MIN_YEAR || year > Year.now().getValue() + 10) {
            throw new FieldValueException(FieldValueException.Reason.INVALID_VALUE, field, original);
        }
        return Integer.toString(year);
    }
}
