package jmri.jmrit.railops.swing;

import java.util.List;

import jmri.jmrit.railops.api.model.EntityType;
import jmri.jmrit.railops.engine.LookupMapper;
import jmri.jmrit.railops.engine.LookupMappingService;
import jmri.util.JUnitUtil;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static jmri.jmrit.railops.engine.LookupFixtures.*;
import static org.junit.jupiter.api.Assertions.*;

public class LookupMappingTableModelTest {

    private static final EntityType CT = EntityType.CAR_TYPE;

    private LookupMappingTableModel model;

    @Test
    public void initialChoices() {
        assertEquals("Boxcar", choice("Box-40").toString(), "linked");
        assertEquals("Flatcar", choice("Flat Car").toString(), "proposed");
        assertTrue(choice("Hopper").isNone(), "never created without asking");
        assertEquals(List.of("Box-40", "Flat Car", "Hopper", "Old"), values());
        assertEquals(2 + 2, model.getOptions().size(), "none, create and two lookups");
    }

    @Test
    public void unchangedLinksAndAcceptedProposalsMakeChanges() {
        List<LookupMappingService.Change> changes = model.getChanges();

        assertEquals(1, changes.size(), "only the proposal is new");
        assertEquals(LookupMappingService.Action.MAP, changes.get(0).getAction());
        assertEquals("Flat Car", changes.get(0).getRow().getJmriValue());
        assertEquals(1, model.countUnmappedAfterChanges(), "Hopper");
    }

    @Test
    public void choicesBecomeChanges() {
        model.setChoice(index("Hopper"), LookupMappingTableModel.Choice.CREATE);
        model.setChoice(index("Old"), LookupMappingTableModel.Choice.NONE);
        model.setChoice(index("Flat Car"), LookupMappingTableModel.Choice.NONE);

        List<LookupMappingService.Change> changes = model.getChanges();

        assertEquals(2, changes.size());
        assertEquals(LookupMappingService.Action.CREATE, changes.get(0).getAction());
        assertEquals(LookupMappingService.Action.UNMAP, changes.get(1).getAction());
        assertEquals("Old", changes.get(1).getRow().getJmriValue());
    }

    @Test
    public void createAllUnmatchedOnlyTouchesUnchosenValuesInUse() {
        assertEquals(1, model.createAllUnmatched());
        assertTrue(choice("Hopper").isCreate());
        assertFalse(choice("Flat Car").isCreate());
        assertFalse(choice("Old").isCreate(), "unused");
    }

    @Test
    public void statusText() {
        assertEquals("Mapped (primary)", status("Box-40"));
        assertEquals("Suggested match", status("Flat Car"));
        assertEquals("Not mapped", status("Hopper"));
        assertEquals("Mapped", status("Old"));
        model.setChoice(index("Old"), LookupMappingTableModel.Choice.NONE);
        assertEquals("Will be unmapped", status("Old"));
        model.setChoice(index("Hopper"), LookupMappingTableModel.Choice.CREATE);
        assertEquals("Will be created", status("Hopper"));
    }

    @Test
    public void pendingChangesAreHighlighted() {
        assertEquals(ChangeRenderer.Highlight.NONE, model.highlight(index("Box-40")), "already mapped");
        assertEquals(ChangeRenderer.Highlight.SUGGEST, model.highlight(index("Flat Car")));
        assertEquals(ChangeRenderer.Highlight.NONE, model.highlight(index("Hopper")));
        model.setChoice(index("Hopper"), LookupMappingTableModel.Choice.CREATE);
        assertEquals(ChangeRenderer.Highlight.ADD, model.highlight(index("Hopper")));
        model.setChoice(index("Old"), LookupMappingTableModel.Choice.NONE);
        assertEquals(ChangeRenderer.Highlight.REMOVE, model.highlight(index("Old")));
        model.setChoice(index("Box-40"), model.getOptions().get(model.getOptions().size() - 1));
        assertEquals(ChangeRenderer.Highlight.CHANGE, model.highlight(index("Box-40")), "remapped");
    }

    @Test
    public void editsThroughTheTable() {
        assertTrue(model.isCellEditable(0, LookupMappingTableModel.CHOICE_COLUMN));
        assertFalse(model.isCellEditable(0, LookupMappingTableModel.VALUE_COLUMN));
        model.setValueAt(LookupMappingTableModel.Choice.CREATE, index("Hopper"), LookupMappingTableModel.CHOICE_COLUMN);
        assertTrue(choice("Hopper").isCreate());
        assertEquals(3, model.getValueAt(index("Box-40"), LookupMappingTableModel.USAGE_COLUMN));
    }

    private LookupMappingTableModel.Choice choice(String value) {
        return model.getChoice(index(value));
    }

    private String status(String value) {
        return (String) model.getValueAt(index(value), LookupMappingTableModel.STATUS_COLUMN);
    }

    private int index(String value) {
        return values().indexOf(value);
    }

    private List<String> values() {
        List<String> v = new java.util.ArrayList<>();
        for (int i = 0; i < model.getRowCount(); i++) {
            v.add(model.getRow(i).getJmriValue());
        }
        return v;
    }

    @BeforeEach
    public void setUp() {
        JUnitUtil.setUp();
        LookupMapper mapper = new LookupMapper(lookups(CT, carType("1", "Boxcar"), carType("2", "Flatcar")),
                List.of(link("L1", CT, "Box-40", "1", true), link("L2", CT, "Old", "1", false)),
                usage(CT, "Box-40", 3, "Flat Car", 1, "Hopper", 2));
        model = new LookupMappingTableModel(mapper, CT);
    }

    @AfterEach
    public void tearDown() {
        JUnitUtil.tearDown();
    }
}
