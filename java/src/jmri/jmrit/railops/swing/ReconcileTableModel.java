package jmri.jmrit.railops.swing;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.StringJoiner;

import javax.swing.table.AbstractTableModel;

import jmri.jmrit.operations.rollingstock.RollingStock;
import jmri.jmrit.railops.Bundle;
import jmri.jmrit.railops.api.model.SyncRequests;
import jmri.jmrit.railops.engine.ReconcileItem;
import jmri.jmrit.railops.engine.Reconciler;

/**
 * The reconcile table for one kind. Already linked items are counted but not listed.
 *
 * @param <J> the JMRI item
 * @param <A> the RailOps response
 * @param <U> the RailOps upsert row
 */
public class ReconcileTableModel<J extends RollingStock, A, U extends SyncRequests.UpsertRow> extends AbstractTableModel {

    static final int JMRI_COLUMN = 0;
    static final int RAILOPS_COLUMN = 1;
    static final int STATUS_COLUMN = 2;
    static final int ACTION_COLUMN = 3;
    static final int DETAILS_COLUMN = 4;

    private static final String[] COLUMNS = {"ReconcileColumnJmri", "ReconcileColumnRailOps", // NOI18N
            "ReconcileColumnStatus", "ReconcileColumnAction", "ReconcileColumnDetails"}; // NOI18N

    /** An action as the combo box shows it. */
    public static final class Choice {
        private final ReconcileItem.Action _action;

        Choice(ReconcileItem.Action action) {
            _action = action;
        }

        public ReconcileItem.Action getAction() {
            return _action;
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof Choice && ((Choice) o)._action == _action;
        }

        @Override
        public int hashCode() {
            return Objects.hashCode(_action);
        }

        @Override
        public String toString() {
            return actionLabel(_action);
        }
    }

    private final List<ReconcileItem<J, A, U>> _rows = new ArrayList<>();
    private final Map<ReconcileItem.Status, Integer> _counts = new EnumMap<>(ReconcileItem.Status.class);

    public ReconcileTableModel(List<ReconcileItem<J, A, U>> items) {
        for (ReconcileItem.Status s : ReconcileItem.Status.values()) {
            _counts.put(s, 0);
        }
        for (ReconcileItem<J, A, U> item : items) {
            _counts.merge(item.getStatus(), 1, Integer::sum);
            if (item.getStatus() != ReconcileItem.Status.LINKED) {
                _rows.add(item);
            }
        }
        _rows.sort(Comparator.comparing((ReconcileItem<J, A, U> i) -> i.getStatus())
                .thenComparing(i -> i.getLabel() == null ? "" : i.getLabel(), String.CASE_INSENSITIVE_ORDER));
    }

    /**
     * @param status a status
     * @return how many items have it, including linked items
     */
    public int count(ReconcileItem.Status status) {
        return _counts.get(status);
    }

    /**
     * @return items that are not yet linked
     */
    public int countOpen() {
        return _rows.size();
    }

    public ReconcileItem<J, A, U> getItem(int row) {
        return _rows.get(row);
    }

    /**
     * @param row a model row
     * @return the choices for that row
     */
    public List<Choice> getChoices(int row) {
        List<Choice> choices = new ArrayList<>();
        getItem(row).getAllowedActions().forEach(a -> choices.add(new Choice(a)));
        return choices;
    }

    /**
     * Set every item of one status that allows the action.
     *
     * @param status the status
     * @param action the action
     * @return how many items changed
     */
    public int setAll(ReconcileItem.Status status, ReconcileItem.Action action) {
        int n = 0;
        for (int i = 0; i < _rows.size(); i++) {
            ReconcileItem<J, A, U> item = _rows.get(i);
            if (item.getStatus() == status && item.getAllowedActions().contains(action) && item.getAction() != action) {
                item.setAction(action);
                fireTableCellUpdated(i, ACTION_COLUMN);
                n++;
            }
        }
        return n;
    }

    /**
     * @param action an action
     * @return how many listed items are set to it
     */
    public int countAction(ReconcileItem.Action action) {
        int n = 0;
        for (ReconcileItem<J, A, U> item : _rows) {
            if (item.getStatus() != ReconcileItem.Status.HELD && item.getAction() == action) {
                n++;
            }
        }
        return n;
    }

    @Override
    public int getRowCount() {
        return _rows.size();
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
    public Class<?> getColumnClass(int column) {
        return column == ACTION_COLUMN ? Choice.class : String.class;
    }

    @Override
    public boolean isCellEditable(int row, int column) {
        return column == ACTION_COLUMN && getItem(row).getAllowedActions().size() > 1;
    }

    @Override
    public Object getValueAt(int row, int column) {
        ReconcileItem<J, A, U> item = getItem(row);
        switch (column) {
            case JMRI_COLUMN:
                return item.getJmriId() == null ? "" : item.getJmriId();
            case RAILOPS_COLUMN:
                return item.getApiLabel() == null ? "" : item.getApiLabel();
            case STATUS_COLUMN:
                return statusLabel(item.getStatus());
            case ACTION_COLUMN:
                return new Choice(item.getAction());
            case DETAILS_COLUMN:
                return summary(item);
            default:
                return null;
        }
    }

    @Override
    public void setValueAt(Object value, int row, int column) {
        if (column == ACTION_COLUMN && value instanceof Choice) {
            getItem(row).setAction(((Choice) value).getAction());
            fireTableCellUpdated(row, column);
        }
    }

    static String summary(ReconcileItem<?, ?, ?> item) {
        switch (item.getStatus()) {
            case HELD:
                return String.join(" ", item.getHoldReasons());
            case MATCH: {
                StringJoiner fields = new StringJoiner(", ");
                for (ReconcileItem.FieldDiff<?, ?, ?> d : item.getDiffs()) {
                    if (d.getResolution() != ReconcileItem.Resolution.SAME) {
                        fields.add(Reconciler.fieldLabel(d.getField().getName()));
                    }
                }
                return fields.length() == 0 ? Bundle.getMessage("ReconcileIdentical")
                        : Bundle.getMessage("ReconcileDiffers", fields.toString());
            }
            default:
                return String.join(" ", item.getNotes());
        }
    }

    /**
     * @param item an item
     * @return HTML for the line above the field table: status, choice, and any reasons or notes
     */
    static String header(ReconcileItem<?, ?, ?> item) {
        StringBuilder sb = new StringBuilder("<html><b>").append(escape(item.getLabel())).append("</b> &nbsp; ")
                .append(escape(statusLabel(item.getStatus())));
        if (item.getStatus() != ReconcileItem.Status.HELD) {
            sb.append(" &nbsp; <b>").append(escape(actionLabel(item.getAction()))).append("</b>");
        }
        for (String r : item.getHoldReasons()) {
            sb.append("<br>").append(escape(r));
        }
        for (String n : item.getNotes()) {
            sb.append("<br>").append(escape(n));
        }
        return sb.append("</html>").toString();
    }

    private static String escape(String s) {
        return s == null ? "" : s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    /**
     * @param row a model row
     * @return how the row's action is highlighted
     */
    ChangeRenderer.Highlight actionHighlight(int row) {
        ReconcileItem<J, A, U> item = getItem(row);
        if (item.getStatus() == ReconcileItem.Status.HELD) {
            return ChangeRenderer.Highlight.QUIET;
        }
        switch (item.getAction()) {
            case MATCH:
                return ChangeRenderer.Highlight.CHANGE;
            case CREATE_IN_RAILOPS:
            case CREATE_IN_JMRI:
                return ChangeRenderer.Highlight.ADD;
            default:
                return ChangeRenderer.Highlight.QUIET;
        }
    }

    static String statusLabel(ReconcileItem.Status status) {
        switch (status) {
            case LINKED:
                return Bundle.getMessage("ReconcileStatusLinked");
            case MATCH:
                return Bundle.getMessage("ReconcileStatusMatch");
            case JMRI_ONLY:
                return Bundle.getMessage("ReconcileStatusJmriOnly");
            case RAILOPS_ONLY:
                return Bundle.getMessage("ReconcileStatusRailOpsOnly");
            default:
                return Bundle.getMessage("ReconcileStatusHeld");
        }
    }

    static String actionLabel(ReconcileItem.Action action) {
        switch (action) {
            case MATCH:
                return Bundle.getMessage("ReconcileActionMatch");
            case CREATE_IN_RAILOPS:
                return Bundle.getMessage("ReconcileActionCreateRailOps");
            case CREATE_IN_JMRI:
                return Bundle.getMessage("ReconcileActionCreateJmri");
            default:
                return Bundle.getMessage("ReconcileActionSkip");
        }
    }
}
