/**
 * Declarative specs for each synced car and engine field.
 * <p>
 * Each {@link jmri.jmrit.railops.fields.FieldSpec} says who owns the field, how to read and
 * write it on a JMRI car or engine, how to read it from a RailOps response, how to set it on
 * an upsert row, and how to convert between the two forms. Values on both sides are
 * normalized strings: blank and {@code Unknown} become null (absent), numbers are plain
 * decimal strings, lookups (road, car type, model) are names in JMRI and IDs in RailOps.
 * <p>
 * Conversions can lose information (metric lengths, two-digit years), so the merger keeps
 * the last-synced value in both forms and compares each side in its own form. Never decide
 * that a side changed by converting it and comparing to the other side.
 */
@edu.umd.cs.findbugs.annotations.DefaultAnnotation(value={})
package jmri.jmrit.railops.fields;
