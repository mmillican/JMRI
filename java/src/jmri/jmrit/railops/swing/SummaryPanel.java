package jmri.jmrit.railops.swing;

import java.awt.Color;
import java.awt.Font;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.UIManager;

/**
 * The top of the mapping and reconcile windows: what was found and what will happen, in bold,
 * then the help text and a status line in plain type.
 */
class SummaryPanel extends JPanel {

    private final JLabel _found = new JLabel(" ");
    private final JLabel _pending = new JLabel(" ");
    private final JLabel _status = new JLabel(" ");

    /**
     * @param help the help text, which may be HTML
     */
    SummaryPanel(String help) {
        setLayout(new BoxLayout(this, BoxLayout.Y_AXIS));
        Color line = UIManager.getColor("Separator.foreground");
        setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(0, 0, 1, 0, line == null ? Color.GRAY : line),
                BorderFactory.createEmptyBorder(8, 8, 8, 8)));

        Font base = _found.getFont();
        _found.setFont(base.deriveFont(Font.BOLD, base.getSize2D() + 2f));
        _pending.setFont(base.deriveFont(Font.BOLD, base.getSize2D() + 2f));
        JLabel helpLabel = new JLabel(help);
        helpLabel.setFont(base.deriveFont(Font.PLAIN, base.getSize2D() - 1f));
        helpLabel.setForeground(ChangeRenderer.Highlight.QUIET.color);

        add(_found);
        add(_pending);
        add(Box.createVerticalStrut(6));
        add(helpLabel);
        add(Box.createVerticalStrut(4));
        add(_status);
    }

    /**
     * Show a component, such as a row of count cards, in place of the found line.
     *
     * @param top the component
     */
    void setTop(JComponent top) {
        remove(_found);
        top.setAlignmentX(LEFT_ALIGNMENT);
        add(top, 0);
        add(Box.createVerticalStrut(6), 1);
    }

    void setFound(String text) {
        _found.setText(text);
    }

    /**
     * @param text    what will happen
     * @param changes true when anything will change, which shows the line in colour
     */
    void setPending(String text, boolean changes) {
        _pending.setText(text);
        _pending.setForeground(changes ? ChangeRenderer.Highlight.CHANGE.color : ChangeRenderer.Highlight.QUIET.color);
    }

    void setStatus(String text) {
        _status.setText(text == null || text.isEmpty() ? " " : text);
    }
}
