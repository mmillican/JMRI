package jmri.jmrit.railops.swing;

import java.time.Duration;
import java.util.Map;

import jmri.jmrit.operations.OperationsTestCase;
import jmri.jmrit.railops.api.RailOpsClient;
import jmri.jmrit.railops.api.model.EntityType;
import jmri.jmrit.railops.api.model.WinningSide;
import jmri.jmrit.railops.config.ApiSettings;
import jmri.jmrit.railops.engine.SyncEngine;
import jmri.jmrit.railops.engine.SyncService;
import jmri.jmrit.railops.engine.SyncStatus;
import jmri.jmrit.railops.jmri.OperationsRoster;
import jmri.jmrit.railops.state.ConflictRecord;
import jmri.jmrit.railops.state.SyncStateStore;
import jmri.jmrit.railops.state.TrackedItem;
import jmri.util.JUnitUtil;
import jmri.util.ThreadingUtil;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

public class RailOpsSyncPanelTest extends OperationsTestCase {

    private SyncStateStore store;
    private SyncService service;
    private RailOpsSyncPanel panel;

    @Test
    public void openConflictCanBeResolvedFromTheList() throws Exception {
        store.getState().setCursor(5L);
        store.getState().getCars().put("car-1", new TrackedItem("MVL1", Map.of()));
        ConflictRecord c = new ConflictRecord();
        c.setId("c1");
        c.setEntityType(EntityType.CAR);
        c.setEntityId("car-1");
        c.setExternalId("MVL1");
        c.setFieldName("comment");
        c.setKind(ConflictRecord.Kind.NEGOTIATED);
        c.setJmriDisplay("from JMRI");
        c.setRailOpsDisplay("from RailOps");
        c.setDetectedUtc("2026-11-12T10:00:00Z");
        store.getState().getConflicts().add(c);

        open();
        JUnitUtil.waitFor(() -> panel.attentionModel.getRowCount() == 1, "the conflict is listed");
        assertEquals(SyncStatus.Issue.CONFLICT, panel.attentionModel.get(0).getIssue());
        assertFalse(panel.keepJmriButton.isEnabled(), "nothing selected");
        assertTrue(panel.syncNowButton.isEnabled());

        ThreadingUtil.runOnGUI(() -> panel.attentionTable.setRowSelectionInterval(0, 0));
        assertTrue(panel.keepJmriButton.isEnabled());
        assertFalse(panel.unlinkButton.isEnabled(), "only for items deleted in RailOps");

        ThreadingUtil.runOnGUI(() -> panel.keepJmriButton.doClick());
        JUnitUtil.waitFor(() -> panel.attentionModel.getRowCount() == 0, "resolved");
        assertEquals(WinningSide.EXTERNAL, c.getWinningSide());
        assertEquals(1, panel.recentModel.getRowCount());
    }

    @Test
    public void syncNowWaitsForTheFirstMatch() throws Exception {
        open();
        JUnitUtil.waitFor(() -> panel.mapLookupsButton.isEnabled(), "status read");
        JUnitUtil.waitFor(50);
        assertFalse(panel.syncNowButton.isEnabled());
    }

    @Test
    public void windowHasAMinimumSizeBelowItsDefault() {
        open();
        java.awt.Dimension min = panel.getMinimumDimension();
        assertEquals(new java.awt.Dimension(640, 420), min);
        assertTrue(min.width < panel.getPreferredSize().width && min.height < panel.getPreferredSize().height,
                "room to shrink from the default size");
    }

    private void open() {
        ThreadingUtil.runOnGUI(() -> panel = new RailOpsSyncPanel(service));
    }

    @BeforeEach
    @Override
    public void setUp() {
        super.setUp();
        ApiSettings.setApiKey("key");
        store = new SyncStateStore();
        OperationsRoster roster = new OperationsRoster();
        RailOpsClient client = new RailOpsClient("http://localhost:1/", "key", Duration.ofSeconds(1),
                Duration.ofSeconds(1));
        service = new SyncService(store, roster, () -> new SyncEngine(client, roster, store, false, null));
    }

    @AfterEach
    @Override
    public void tearDown() {
        if (panel != null) {
            ThreadingUtil.runOnGUI(panel::dispose);
        }
        service.shutdown();
        super.tearDown();
    }
}
