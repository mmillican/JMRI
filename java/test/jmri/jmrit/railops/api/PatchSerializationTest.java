package jmri.jmrit.railops.api;

import com.fasterxml.jackson.databind.JsonNode;

import java.math.BigDecimal;

import jmri.jmrit.railops.api.model.EntityType;
import jmri.jmrit.railops.api.model.SyncRequests;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The upsert wire format: absent fields are omitted, cleared fields are an explicit
 * null, set fields are plain values (not the {@code {value, isSet}} shape in the OpenAPI).
 */
public class PatchSerializationTest {

    @Test
    public void absentClearedAndSetFields() throws Exception {
        SyncRequests.CarUpsertRow row = new SyncRequests.CarUpsertRow();
        row.clientRowId = "r1";
        row.externalId = "MVL1234";
        row.railroadId = "rr";
        row.roadNumber = "1234";
        row.color = Patch.of("Red");
        row.length = Patch.of(40);
        row.capacity = Patch.of(new BigDecimal("70.5"));
        row.notes = Patch.clear();

        JsonNode json = Json.mapper().valueToTree(row);

        assertEquals("Red", json.get("color").asText());
        assertTrue(json.get("length").isInt());
        assertEquals(40, json.get("length").asInt());
        assertEquals("70.5", json.get("capacity").asText());
        assertTrue(json.has("notes"), "cleared field is sent");
        assertTrue(json.get("notes").isNull(), "cleared field is null");
        assertFalse(json.has("carTypeId"), "absent field is omitted");
        assertFalse(json.has("buildDate"), "absent field is omitted");
        assertEquals("1234", json.get("roadNumber").asText());
        assertFalse(json.get("matchNaturalKey").asBoolean());
        assertTrue(json.has("id") && json.get("id").isNull(), "identity fields are always sent");
    }

    @Test
    public void entityTypeUsesApiNames() throws Exception {
        SyncRequests.LinkUpsertItem item = new SyncRequests.LinkUpsertItem();
        item.entityType = EntityType.LOCOMOTIVE_MODEL;
        item.isPrimary = Boolean.TRUE;

        JsonNode json = Json.mapper().valueToTree(item);

        assertEquals("LocomotiveModel", json.get("entityType").asText());
        assertTrue(json.get("isPrimary").asBoolean());
    }

    @Test
    public void patchStates() {
        assertFalse(Patch.absent().isSet());
        assertTrue(Patch.clear().isSet());
        assertNull(Patch.clear().getValue());
        assertEquals(Patch.of("a"), Patch.of("a"));
        assertNotEquals(Patch.absent(), Patch.clear());
    }
}
