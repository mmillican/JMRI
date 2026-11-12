package jmri.jmrit.railops.fields;

/**
 * What conversions need beyond the value itself.
 */
public final class FieldContext {

    private final LookupResolver _lookups;
    private final boolean _metric;

    /**
     * @param lookups lookup mappings
     * @param metric  true when JMRI operations lengths are in meters rather than feet
     */
    public FieldContext(LookupResolver lookups, boolean metric) {
        _lookups = lookups;
        _metric = metric;
    }

    public LookupResolver getLookups() {
        return _lookups;
    }

    /**
     * @return true when JMRI lengths are scale meters; RailOps lengths are always scale feet
     */
    public boolean isMetric() {
        return _metric;
    }
}
