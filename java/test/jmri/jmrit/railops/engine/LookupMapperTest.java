package jmri.jmrit.railops.engine;

import java.util.List;
import java.util.Map;

import jmri.jmrit.railops.api.model.EntityType;
import jmri.jmrit.railops.api.model.SyncModels;

import org.junit.jupiter.api.Test;

import static jmri.jmrit.railops.engine.LookupFixtures.*;
import static org.junit.jupiter.api.Assertions.*;

public class LookupMapperTest {

    private static final EntityType CT = EntityType.CAR_TYPE;

    @Test
    public void normalizeIgnoresCaseSpacesAndPunctuation() {
        assertEquals("boxcar40", LookupMapper.normalize(" Box-Car 40 "));
        assertEquals("gp382", LookupMapper.normalize("GP38-2"));
        assertEquals("", LookupMapper.normalize(null));
        assertEquals(LookupMapper.normalize("Tank, Oil"), LookupMapper.normalize("tank oil"));
    }

    @Test
    public void proposesUniqueNormalizedMatch() {
        LookupMapper m = new LookupMapper(lookups(CT, carType("1", "Box Car"), carType("2", "Flatcar")),
                List.of(), usage(CT, "BoxCar", 5, "Hopper", 2));

        LookupMapper.Row box = row(m, CT, "BoxCar");
        assertNull(box.getMapped());
        assertEquals("1", box.getProposed().getId());
        LookupMapper.Row hopper = row(m, CT, "Hopper");
        assertNull(hopper.getProposed());
        assertFalse(hopper.isAmbiguous());
        assertEquals(2, m.countUnmapped(CT));
    }

    @Test
    public void severalMatchesAreNotProposed() {
        LookupMapper m = new LookupMapper(lookups(CT, carType("1", "Box Car"), carType("2", "Boxcar")),
                List.of(), usage(CT, "BOXCAR", 1));

        LookupMapper.Row r = row(m, CT, "BOXCAR");
        assertNull(r.getProposed());
        assertTrue(r.isAmbiguous());
    }

    @Test
    public void railroadsMatchOnMarkOrName() {
        EntityType rr = EntityType.RAILROAD;
        LookupMapper m = new LookupMapper(lookups(rr, railroad("1", "UP", "Union Pacific"), railroad("2", "ATSF", "Santa Fe")),
                List.of(), usage(rr, "UP", 4, "Santa Fe", 1));

        assertEquals("1", row(m, rr, "UP").getProposed().getId());
        assertEquals("2", row(m, rr, "Santa Fe").getProposed().getId());
        assertEquals("UP (Union Pacific)", m.getLookup(rr, "1").getLabel());
        assertEquals("UP", m.getLookup(rr, "1").getJmriName(), "JMRI gets the mark");
    }

    @Test
    public void linkedValuesAreMappedAndUnusedLinksStillShow() {
        List<SyncModels.Link> links = List.of(
                link("L1", CT, "Boxcar-40", "1", true),
                link("L2", CT, "Boxcar-50", "1", false),
                link("L3", CT, "Old", "1", false));
        LookupMapper m = new LookupMapper(lookups(CT, carType("1", "Boxcar")), links,
                usage(CT, "Boxcar-40", 3, "Boxcar-50", 2));

        assertEquals(List.of("Boxcar-40", "Boxcar-50", "Old"),
                m.getRows(CT).stream().map(LookupMapper.Row::getJmriValue).collect(java.util.stream.Collectors.toList()));
        assertTrue(row(m, CT, "Boxcar-40").isPrimary());
        assertFalse(row(m, CT, "Boxcar-50").isPrimary());
        assertEquals(0, row(m, CT, "Old").getUsage());
        assertEquals(0, m.countUnmapped(CT));
    }

    @Test
    public void linkToDeletedLookupIsUnmappedAndProposed() {
        LookupMapper m = new LookupMapper(lookups(CT, carType("2", "Gondola")),
                List.of(link("L1", CT, "Gondola", "gone", true)), usage(CT, "Gondola", 1));

        LookupMapper.Row r = row(m, CT, "Gondola");
        assertTrue(r.isLinkedToDeleted());
        assertNull(r.getMapped());
        assertEquals("2", r.getProposed().getId());
        assertNull(m.railOpsId(CT, "Gondola"), "a deleted lookup does not resolve");
    }

    @Test
    public void resolvesBothWays() {
        List<SyncModels.Link> links = List.of(
                link("L1", CT, "Boxcar-50", "1", false),
                link("L2", CT, "Boxcar-40", "1", true),
                link("L3", CT, "Flat", "2", false),
                link("L4", CT, "Flat A", "2", false));
        LookupMapper m = new LookupMapper(lookups(CT, carType("1", "Boxcar"), carType("2", "Flatcar")), links, Map.of());

        assertEquals("1", m.railOpsId(CT, "Boxcar-50"));
        assertNull(m.railOpsId(CT, "boxcar-50"), "JMRI values are exact");
        assertEquals("Boxcar-40", m.jmriName(CT, "1"), "primary");
        assertEquals("Flat", m.jmriName(CT, "2"), "no primary: first in sort order");
        assertNull(m.jmriName(CT, "3"));
        assertNull(m.railOpsId(EntityType.RAILROAD, "Boxcar-50"), "kinds are separate");
    }

    @Test
    public void mappedValueIsLeftAlone() {
        List<SyncModels.Link> links = List.of(
                link("L1", CT, "Boxcar-40", "1", true),
                link("L2", CT, "Boxcar-50", "1", false),
                link("L3", CT, "Flat", "2", true));
        LookupMapper m = new LookupMapper(lookups(CT, carType("1", "Boxcar"), carType("2", "Flatcar"),
                carType("3", "Tank")), links, Map.of());

        assertEquals("Boxcar-50", m.chooseJmriValue(CT, "Boxcar-50", "1"), "already maps to Boxcar: not collapsed");
        assertEquals("Boxcar-40", m.chooseJmriValue(CT, "Flat", "1"), "lookup changed: primary");
        assertEquals("Boxcar-40", m.chooseJmriValue(CT, null, "1"));
        assertNull(m.chooseJmriValue(CT, "Flat", "3"), "no link: caller registers and links");
    }

    @Test
    public void ignoresRosterLinks() {
        LookupMapper m = new LookupMapper(Map.of(),
                List.of(link("L1", EntityType.CAR, "MVL1", "car-1", true)), Map.of());

        for (EntityType t : LookupMapper.TYPES) {
            assertTrue(m.getRows(t).isEmpty());
        }
    }

    private static LookupMapper.Row row(LookupMapper m, EntityType type, String value) {
        return m.getRows(type).stream().filter(r -> r.getJmriValue().equals(value)).findFirst()
                .orElseThrow(() -> new AssertionError("no row " + value));
    }
}
