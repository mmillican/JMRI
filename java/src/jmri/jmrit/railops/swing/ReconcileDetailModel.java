package jmri.jmrit.railops.swing;

import java.util.ArrayList;
import java.util.List;

import javax.annotation.CheckForNull;
import javax.swing.table.AbstractTableModel;

import jmri.jmrit.railops.Bundle;
import jmri.jmrit.railops.engine.ReconcileItem;
import jmri.jmrit.railops.engine.Reconciler;

/**
 * The field by field table under the reconcile list, for the selected item.
 */
class ReconcileDetailModel extends AbstractTableModel {

    static final int FIELD_COLUMN = 0;
    static final int JMRI_COLUMN = 1;
    static final int RAILOPS_COLUMN = 2;
    static final int RESULT_COLUMN = 3;

    private static final String[] COLUMNS = {"ReconcileColumnField", "ReconcileColumnJmri", // NOI18N
            "ReconcileColumnRailOps", "ReconcileColumnResult"}; // NOI18N

    /** One line of the table. */
    static final class Line {
        final String field;
        final String jmri;
        final String railOps;
        final String result;
        final ChangeRenderer.Highlight highlight;

        Line(String field, @CheckForNull String jmri, @CheckForNull String railOps, String result,
                ChangeRenderer.Highlight highlight) {
            this.field = field;
            this.jmri = jmri == null ? "" : jmri;
            this.railOps = railOps == null ? "" : railOps;
            this.result = result;
            this.highlight = highlight;
        }
    }

    private List<Line> _lines = List.of();

    /**
     * @param item the selected item, or null
     */
    void setItem(@CheckForNull ReconcileItem<?, ?, ?> item) {
        _lines = item == null ? List.of() : lines(item);
        fireTableDataChanged();
    }

    static List<Line> lines(ReconcileItem<?, ?, ?> item) {
        List<Line> lines = new ArrayList<>();
        switch (item.getStatus()) {
            case MATCH:
            case LINKED:
                for (ReconcileItem.FieldDiff<?, ?, ?> d : item.getDiffs()) {
                    boolean skipped = item.getAction() == ReconcileItem.Action.SKIP;
                    lines.add(new Line(Reconciler.fieldLabel(d.getField().getName()), d.getJmriValue(),
                            d.getRailOpsLabel(), skipped ? "" : resultLabel(d.getResolution()),
                            skipped ? ChangeRenderer.Highlight.QUIET : highlight(d.getResolution())));
                }
                break;
            case JMRI_ONLY: {
                boolean create = item.getAction() == ReconcileItem.Action.CREATE_IN_RAILOPS;
                item.getJmriValues().forEach((f, v) -> lines.add(new Line(Reconciler.fieldLabel(f.getName()), v, null,
                        create && v != null ? Bundle.getMessage("ReconcileResultCreateRailOps") : "",
                        create && v != null ? ChangeRenderer.Highlight.ADD : ChangeRenderer.Highlight.QUIET)));
                break;
            }
            case RAILOPS_ONLY: {
                boolean create = item.getAction() == ReconcileItem.Action.CREATE_IN_JMRI;
                item.getJmriCreateValues().forEach((f, v) -> lines.add(new Line(Reconciler.fieldLabel(f.getName()),
                        null, v, create && v != null ? Bundle.getMessage("ReconcileResultCreateJmri") : "",
                        create && v != null ? ChangeRenderer.Highlight.ADD : ChangeRenderer.Highlight.QUIET)));
                break;
            }
            default:
                item.getJmriValues().forEach((f, v) -> lines.add(new Line(Reconciler.fieldLabel(f.getName()), v, null,
                        "", ChangeRenderer.Highlight.QUIET)));
                break;
        }
        return lines;
    }

    static String resultLabel(ReconcileItem.Resolution resolution) {
        switch (resolution) {
            case SAME:
                return Bundle.getMessage("ReconcileResultSame");
            case TO_RAILOPS:
                return Bundle.getMessage("ReconcileResultToRailOps");
            case TO_JMRI:
                return Bundle.getMessage("ReconcileResultToJmri");
            default:
                return Bundle.getMessage("ReconcileResultKeepBoth");
        }
    }

    static ChangeRenderer.Highlight highlight(ReconcileItem.Resolution resolution) {
        switch (resolution) {
            case SAME:
                return ChangeRenderer.Highlight.QUIET;
            case KEEP_BOTH:
                return ChangeRenderer.Highlight.WARN;
            default:
                return ChangeRenderer.Highlight.CHANGE;
        }
    }

    ChangeRenderer.Highlight highlight(int row) {
        return _lines.get(row).highlight;
    }

    @Override
    public int getRowCount() {
        return _lines.size();
    }

    @Override
    public int getColumnCount() {
        return COLUMNS.length;
    }

    @Override
    public String getColumnName(int column) {
        return Bundle.getMessage(COLUMNS[column]);
    }

    @Override
    public Object getValueAt(int row, int column) {
        Line l = _lines.get(row);
        switch (column) {
            case FIELD_COLUMN:
                return l.field;
            case JMRI_COLUMN:
                return l.jmri;
            case RAILOPS_COLUMN:
                return l.railOps;
            default:
                return l.result;
        }
    }
}
