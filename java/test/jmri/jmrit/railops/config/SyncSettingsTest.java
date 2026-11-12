package jmri.jmrit.railops.config;

import jmri.util.JUnitUtil;

import org.jdom2.Element;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

public class SyncSettingsTest {

    @Test
    public void defaults() {
        SyncSettings s = new SyncSettings();
        assertEquals(15, s.getIntervalMinutes());
        assertFalse(s.isCommentSync());
    }

    @Test
    public void intervalIsClamped() {
        SyncSettings s = new SyncSettings();
        s.setIntervalMinutes(1);
        assertEquals(SyncSettings.MIN_INTERVAL_MINUTES, s.getIntervalMinutes());
        s.setIntervalMinutes(100_000);
        assertEquals(SyncSettings.MAX_INTERVAL_MINUTES, s.getIntervalMinutes());
    }

    @Test
    public void storeAndLoad() {
        SyncSettings s = new SyncSettings();
        s.setIntervalMinutes(45);
        s.setCommentSync(true);
        Element root = new Element("rail-ops").addContent(s.store());

        SyncSettings loaded = new SyncSettings();
        loaded.load(root);

        assertEquals(45, loaded.getIntervalMinutes());
        assertTrue(loaded.isCommentSync());
    }

    @Test
    public void badValuesFallBack() {
        Element root = new Element("rail-ops").addContent(new Element("sync")
                .setAttribute("intervalMinutes", "soon")
                .setAttribute("commentSync", "maybe"));

        SyncSettings loaded = new SyncSettings();
        loaded.load(root);

        assertEquals(SyncSettings.DEFAULT_INTERVAL_MINUTES, loaded.getIntervalMinutes());
        assertFalse(loaded.isCommentSync());
    }

    @Test
    public void tooShortSavedIntervalIsClamped() {
        Element root = new Element("rail-ops").addContent(new Element("sync").setAttribute("intervalMinutes", "0"));

        SyncSettings loaded = new SyncSettings();
        loaded.load(root);

        assertEquals(SyncSettings.MIN_INTERVAL_MINUTES, loaded.getIntervalMinutes());
    }

    @BeforeEach
    public void setUp() {
        JUnitUtil.setUp();
    }

    @AfterEach
    public void tearDown() {
        JUnitUtil.tearDown();
    }
}
