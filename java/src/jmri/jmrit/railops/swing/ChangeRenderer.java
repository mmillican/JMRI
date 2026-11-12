package jmri.jmrit.railops.swing;

import java.awt.Color;
import java.awt.Component;
import java.awt.Font;
import java.util.function.IntFunction;

import javax.swing.JTable;
import javax.swing.table.DefaultTableCellRenderer;

/**
 * Renders a cell in the colour and weight of the change it describes, so pending changes stand
 * out from rows that stay as they are.
 */
class ChangeRenderer extends DefaultTableCellRenderer {

    /** How a cell is highlighted. */
    enum Highlight {
        /** Nothing will change. */
        NONE(null, false),
        /** Shown dimmed: skipped, or the same on both sides. */
        QUIET(new Color(110, 110, 110), false),
        /** A suggestion that is saved unless changed. */
        SUGGEST(new Color(0, 70, 170), false),
        /** A link or a value copied across. */
        CHANGE(new Color(0, 70, 170), true),
        /** Something created. */
        ADD(new Color(0, 120, 0), true),
        /** Something removed or unlinked. */
        REMOVE(new Color(180, 0, 0), true),
        /** Left as it is for a later decision. */
        WARN(new Color(170, 90, 0), true);

        final Color color;
        final boolean bold;

        Highlight(Color color, boolean bold) {
            this.color = color;
            this.bold = bold;
        }
    }

    private final IntFunction<Highlight> _highlight;

    /**
     * @param highlight the highlight for a model row
     */
    ChangeRenderer(IntFunction<Highlight> highlight) {
        _highlight = highlight;
    }

    @Override
    public Component getTableCellRendererComponent(JTable table, Object value, boolean isSelected, boolean hasFocus,
            int row, int column) {
        Component c = super.getTableCellRendererComponent(table, value, isSelected, hasFocus, row, column);
        Highlight h = _highlight.apply(table.convertRowIndexToModel(row));
        c.setFont(table.getFont().deriveFont(h.bold ? Font.BOLD : Font.PLAIN));
        if (!isSelected) {
            c.setForeground(h.color == null ? table.getForeground() : h.color);
        }
        return c;
    }
}
