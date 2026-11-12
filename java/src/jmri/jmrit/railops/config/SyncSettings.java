package jmri.jmrit.railops.config;

import jmri.InstanceManager;
import jmri.InstanceManagerAutoDefault;
import jmri.beans.PropertyChangeSupport;
import org.jdom2.Element;

/**
 * How the add-on syncs: the background interval and whether comments sync.
 * Persisted by {@link RailOpsXml}.
 */
public class SyncSettings extends PropertyChangeSupport implements InstanceManagerAutoDefault {

    public static final int DEFAULT_INTERVAL_MINUTES = 15;
    public static final int MIN_INTERVAL_MINUTES = 5;
    public static final int MAX_INTERVAL_MINUTES = 24 * 60;

    public static final String INTERVAL_PROPERTY_CHANGE = "syncIntervalChange"; // NOI18N
    public static final String COMMENT_SYNC_PROPERTY_CHANGE = "commentSyncChange"; // NOI18N

    static final String ELEMENT_SYNC = "sync"; // NOI18N
    static final String ATTR_INTERVAL = "intervalMinutes"; // NOI18N
    static final String ATTR_COMMENT_SYNC = "commentSync"; // NOI18N

    private int _intervalMinutes = DEFAULT_INTERVAL_MINUTES;
    private boolean _commentSync = false;

    public static SyncSettings getDefault() {
        return InstanceManager.getDefault(SyncSettings.class);
    }

    /**
     * @return minutes between background syncs
     */
    public int getIntervalMinutes() {
        return _intervalMinutes;
    }

    /**
     * @param minutes minutes between background syncs, clamped to
     *                {@link #MIN_INTERVAL_MINUTES} and {@link #MAX_INTERVAL_MINUTES}
     */
    public void setIntervalMinutes(int minutes) {
        int old = _intervalMinutes;
        _intervalMinutes = clamp(minutes);
        firePropertyChange(INTERVAL_PROPERTY_CHANGE, old, _intervalMinutes);
    }

    /**
     * @return true when car and engine comments sync with RailOps notes
     */
    public boolean isCommentSync() {
        return _commentSync;
    }

    public void setCommentSync(boolean commentSync) {
        boolean old = _commentSync;
        _commentSync = commentSync;
        firePropertyChange(COMMENT_SYNC_PROPERTY_CHANGE, old, commentSync);
    }

    public Element store() {
        Element e = new Element(ELEMENT_SYNC);
        e.setAttribute(ATTR_INTERVAL, Integer.toString(_intervalMinutes));
        e.setAttribute(ATTR_COMMENT_SYNC, Boolean.toString(_commentSync));
        return e;
    }

    /**
     * Read settings from the file's root element. Missing or unreadable values keep their defaults.
     *
     * @param root the {@code rail-ops} element
     */
    public void load(Element root) {
        Element e = root.getChild(ELEMENT_SYNC);
        if (e == null) {
            return;
        }
        String interval = e.getAttributeValue(ATTR_INTERVAL);
        if (interval != null) {
            try {
                _intervalMinutes = clamp(Integer.parseInt(interval.trim()));
            } catch (NumberFormatException ex) {
                _intervalMinutes = DEFAULT_INTERVAL_MINUTES;
            }
        }
        String comments = e.getAttributeValue(ATTR_COMMENT_SYNC);
        if (comments != null) {
            _commentSync = Boolean.parseBoolean(comments.trim());
        }
    }

    private static int clamp(int minutes) {
        return Math.max(MIN_INTERVAL_MINUTES, Math.min(MAX_INTERVAL_MINUTES, minutes));
    }
}
