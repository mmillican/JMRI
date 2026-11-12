package jmri.jmrit.railops.fields;

import com.fasterxml.jackson.databind.JsonNode;

import jmri.InstanceManager;
import jmri.jmrit.operations.OperationsTestCase;
import jmri.jmrit.operations.rollingstock.engines.Engine;
import jmri.jmrit.operations.rollingstock.engines.EngineManager;
import jmri.jmrit.operations.rollingstock.engines.EngineModels;
import jmri.jmrit.railops.api.Json;
import jmri.jmrit.railops.api.model.EntityType;
import jmri.jmrit.railops.api.model.RosterModels;
import jmri.jmrit.railops.api.model.SyncRequests.LocomotiveUpsertRow;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

public class EngineFieldsTest extends OperationsTestCase {

    private Engine engine;
    private Engine sibling;

    @Test
    public void readsJmriValues() {
        assertEquals("MVL", EngineFields.ROAD.readJmri(engine));
        assertEquals("3001", EngineFields.NUMBER.readJmri(engine));
        assertEquals("RailOps Test Model", EngineFields.MODEL.readJmri(engine));
        assertEquals("68", EngineFields.LENGTH.readJmri(engine));
        assertEquals("3000", EngineFields.HP.readJmri(engine));
        assertEquals("Needs sound", EngineFields.COMMENT.readJmri(engine));
    }

    @Test
    public void lengthAndHpLiveOnTheModel() {
        assertTrue(EngineFields.LENGTH.isOnModel());
        assertTrue(EngineFields.HP.isOnModel());

        EngineFields.HP.writeJmri(engine, "3600");
        EngineFields.LENGTH.writeJmri(engine, "70");

        assertEquals("3600", sibling.getHp(), "every engine of the model changes");
        assertEquals("70", sibling.getLength());
    }

    @Test
    public void modelIsWrittenBeforeHp() {
        assertTrue(EngineFields.ALL.indexOf(EngineFields.MODEL) < EngineFields.ALL.indexOf(EngineFields.HP));
        assertTrue(EngineFields.ALL.indexOf(EngineFields.MODEL) < EngineFields.ALL.indexOf(EngineFields.LENGTH));

        EngineFields.MODEL.writeJmri(engine, "RailOps New Model");
        EngineFields.HP.writeJmri(engine, "1500");

        assertTrue(InstanceManager.getDefault(EngineModels.class).containsName("RailOps New Model"));
        assertEquals("1500", InstanceManager.getDefault(EngineModels.class).getModelHorsepower("RailOps New Model"));
        assertEquals("3000", sibling.getHp(), "old model unchanged");
    }

    @Test
    public void weightAndBuiltAreNotSynced() {
        engine.setWeightTons("180");
        engine.setBuilt("1978");
        for (FieldSpec<Engine, RosterModels.Locomotive, LocomotiveUpsertRow> f : EngineFields.ALL) {
            assertNotEquals("weight", f.getName());
            assertNotEquals("built", f.getName());
        }
        EngineFields.COMMENT.writeJmri(engine, "x");
        assertEquals("180", engine.getWeightTons());
        assertEquals("1978", engine.getBuilt());
    }

    @Test
    public void apiValues() throws Exception {
        RosterModels.Locomotive l = new RosterModels.Locomotive();
        l.railroad = new RosterModels.Railroad();
        l.railroad.id = "rr-1";
        l.roadNumber = "3001";
        l.model = new RosterModels.LocomotiveModel();
        l.model.id = "lm-1";
        l.horsePower = 3000;
        l.length = null;
        l.weight = 400000;

        assertEquals("lm-1", EngineFields.MODEL.readApi(l));
        assertEquals("3000", EngineFields.HP.readApi(l));
        assertNull(EngineFields.LENGTH.readApi(l));

        LocomotiveUpsertRow row = new LocomotiveUpsertRow();
        EngineFields.MODEL.writeApi(row, "lm-1");
        EngineFields.HP.writeApi(row, "3000");
        EngineFields.LENGTH.writeApi(row, null);
        JsonNode json = Json.mapper().valueToTree(row);
        assertEquals("lm-1", json.get("locomotiveModelId").asText());
        assertEquals(3000, json.get("horsePower").asInt());
        assertTrue(json.get("length").isNull());
        assertFalse(json.has("weight"), "prototype weight is never sent");

        FieldContext context = new FieldContext(new MapLookupResolver()
                .map(EntityType.LOCOMOTIVE_MODEL, "RailOps Test Model", "lm-1"), false);
        assertEquals("lm-1", EngineFields.MODEL.toApi("RailOps Test Model", context));
        assertEquals("RailOps Test Model", EngineFields.MODEL.toJmri("lm-1", context));
        assertNull(EngineFields.HP.toApi("0", context));
    }

    @BeforeEach
    @Override
    public void setUp() {
        super.setUp();
        EngineManager manager = InstanceManager.getDefault(EngineManager.class);
        InstanceManager.getDefault(EngineModels.class).addName("RailOps Test Model");
        engine = manager.newRS("MVL", "3001");
        engine.setModel("RailOps Test Model");
        engine.setHp("3000");
        engine.setLength("68");
        engine.setComment("Needs sound");
        sibling = manager.newRS("MVL", "3002");
        sibling.setModel("RailOps Test Model");
    }
}
