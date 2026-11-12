package jmri.jmrit.railops.swing;

import java.awt.Color;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.awt.event.KeyAdapter;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;

import javax.annotation.CheckForNull;
import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.UIManager;
import javax.swing.border.Border;

import jmri.jmrit.railops.Bundle;

/**
 * A small count with a caption that can be toggled on to filter a table. Plain borders and
 * look-and-feel colours, so it sits with the rest of JMRI.
 */
class StatCard extends JPanel {

    private static final int MIN_WIDTH = 120;

    private final JLabel _count = new JLabel("0");
    private final JLabel _caption;
    private final Color _countColor;
    private final Runnable _onClick;
    private boolean _selected;
    private boolean _clickable;

    /**
     * @param caption    what is counted
     * @param countColor the count's colour, or null for the normal text colour
     * @param onClick    called when the card is clicked, or null for a card that only shows a count
     */
    StatCard(String caption, @CheckForNull Color countColor, @CheckForNull Runnable onClick) {
        _caption = new JLabel(caption);
        _countColor = countColor;
        _onClick = onClick;
        setLayout(new BoxLayout(this, BoxLayout.Y_AXIS));
        Font base = _caption.getFont();
        _count.setFont(base.deriveFont(Font.BOLD, base.getSize2D() + 8f));
        _caption.setFont(base.deriveFont(Font.PLAIN, base.getSize2D() - 1f));
        _count.setAlignmentX(LEFT_ALIGNMENT);
        _caption.setAlignmentX(LEFT_ALIGNMENT);
        add(_count);
        add(_caption);
        setOpaque(true);
        if (onClick != null) {
            setFocusable(true);
            setToolTipText(Bundle.getMessage("ReconcileCardTip"));
            addMouseListener(new MouseAdapter() {
                @Override
                public void mouseClicked(MouseEvent e) {
                    click();
                }
            });
            addKeyListener(new KeyAdapter() {
                @Override
                public void keyPressed(KeyEvent e) {
                    if (e.getKeyCode() == KeyEvent.VK_SPACE || e.getKeyCode() == KeyEvent.VK_ENTER) {
                        click();
                    }
                }
            });
            addFocusListener(new FocusAdapter() {
                @Override
                public void focusGained(FocusEvent e) {
                    restyle();
                }

                @Override
                public void focusLost(FocusEvent e) {
                    restyle();
                }
            });
        }
        setCount(0);
    }

    private void click() {
        if (_clickable) {
            requestFocusInWindow();
            _onClick.run();
        }
    }

    void setCount(int count) {
        _count.setText(Integer.toString(count));
        _clickable = _onClick != null && count > 0;
        setCursor(_clickable ? Cursor.getPredefinedCursor(Cursor.HAND_CURSOR) : Cursor.getDefaultCursor());
        restyle();
    }

    boolean isSelected() {
        return _selected;
    }

    void setSelected(boolean selected) {
        _selected = selected;
        restyle();
    }

    private void restyle() {
        Color text = color("Label.foreground", Color.BLACK);
        Color quiet = color("Label.disabledForeground", Color.GRAY);
        Color line = color("Separator.foreground", Color.GRAY);
        // the theme's focus colour is often too pale to mark a selection, so use the link blue
        Color accent = ChangeRenderer.Highlight.CHANGE.color;
        boolean empty = "0".equals(_count.getText());
        _count.setForeground(empty ? quiet : _countColor != null ? _countColor : text);
        _caption.setForeground(empty ? quiet : text);
        setBackground(_selected ? blend(color("Panel.background", Color.WHITE), accent)
                : color("Panel.background", Color.WHITE));
        Border outer = _selected ? BorderFactory.createLineBorder(accent, 2)
                : BorderFactory.createCompoundBorder(BorderFactory.createEmptyBorder(1, 1, 1, 1),
                        BorderFactory.createLineBorder(isFocusOwner() ? accent : line, 1));
        setBorder(BorderFactory.createCompoundBorder(outer, BorderFactory.createEmptyBorder(6, 10, 6, 10)));
    }

    @Override
    public Dimension getPreferredSize() {
        Dimension d = super.getPreferredSize();
        return new Dimension(Math.max(d.width, MIN_WIDTH), d.height);
    }

    @Override
    public Dimension getMaximumSize() {
        return getPreferredSize();
    }

    private static Color color(String key, Color fallback) {
        Color c = UIManager.getColor(key);
        return c == null ? fallback : c;
    }

    /** A light tint of the accent over the background, so the selected card reads in any theme. */
    private static Color blend(Color background, Color accent) {
        float a = 0.12f;
        return new Color(
                Math.round(background.getRed() * (1 - a) + accent.getRed() * a),
                Math.round(background.getGreen() * (1 - a) + accent.getGreen() * a),
                Math.round(background.getBlue() * (1 - a) + accent.getBlue() * a));
    }
}
