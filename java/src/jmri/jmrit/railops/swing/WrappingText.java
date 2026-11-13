package jmri.jmrit.railops.swing;

import java.awt.Color;
import java.awt.Dimension;
import java.awt.Insets;

import javax.swing.JTextPane;
import javax.swing.UIManager;
import javax.swing.text.SimpleAttributeSet;
import javax.swing.text.StyleConstants;
import javax.swing.text.StyledDocument;
import javax.swing.text.View;

/**
 * Read-only text that looks like a label and wraps to whatever width its layout gives it, so a
 * long line grows the component downwards instead of being cut off.
 * <p>
 * It asks for very little width, leaving the layout to stretch it, and reports the height the
 * text needs at its current width.
 */
class WrappingText extends JTextPane {

    private static final int MIN_WIDTH = 60;

    private final SimpleAttributeSet _paragraph = new SimpleAttributeSet();

    /**
     * @param alignment {@link StyleConstants#ALIGN_LEFT} or {@link StyleConstants#ALIGN_CENTER}
     */
    WrappingText(int alignment) {
        setEditable(false);
        setFocusable(false);
        setOpaque(false);
        setBorder(null);
        setFont(UIManager.getFont("Label.font"));
        Color fg = UIManager.getColor("Label.foreground");
        if (fg != null) {
            setForeground(fg);
        }
        StyleConstants.setAlignment(_paragraph, alignment);
    }

    @Override
    public void setText(String text) {
        super.setText(text);
        StyledDocument doc = getStyledDocument();
        doc.setParagraphAttributes(0, doc.getLength(), _paragraph, false);
        revalidate();
    }

    @Override
    public Dimension getPreferredSize() {
        Insets insets = getInsets();
        int width = getWidth() - insets.left - insets.right;
        if (width <= 0) {
            // not laid out yet: one line, until the layout gives it a width
            return new Dimension(MIN_WIDTH, super.getPreferredSize().height);
        }
        View root = getUI().getRootView(this);
        root.setSize(width, Integer.MAX_VALUE / 2);
        int height = (int) Math.ceil(root.getPreferredSpan(View.Y_AXIS)) + insets.top + insets.bottom;
        return new Dimension(MIN_WIDTH, height);
    }

    @Override
    public Dimension getMinimumSize() {
        return getPreferredSize();
    }

    @Override
    public Dimension getMaximumSize() {
        return new Dimension(Integer.MAX_VALUE, getPreferredSize().height);
    }

    @Override
    public void setBounds(int x, int y, int width, int height) {
        int old = getWidth();
        super.setBounds(x, y, width, height);
        if (width != old) {
            // the wrapped height depends on the width, so lay out again with the new height
            revalidate();
        }
    }
}
