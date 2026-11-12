package jmri.jmrit.railops.engine;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import jmri.jmrit.railops.api.ApiException;
import jmri.jmrit.railops.api.ProblemDetails;
import jmri.jmrit.railops.api.model.EntityType;
import jmri.jmrit.railops.api.model.SyncRequests;
import jmri.util.JUnitUtil;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static jmri.jmrit.railops.engine.LookupFixtures.*;
import static org.junit.jupiter.api.Assertions.*;

public class LookupMappingServiceTest {

    /** Records calls; can be told to fail. */
    private static final class FakeApi implements LookupMappingService.Api {
        final List<String> calls = new ArrayList<>();
        final List<List<SyncRequests.LinkUpsertItem>> linkBatches = new ArrayList<>();
        final List<String> deleted = new ArrayList<>();
        String lastModelType;
        Integer lastModelHp;
        boolean failCreates;
        boolean failLinks;
        int nextId = 1;

        @Override
        public String createCarType(String name) throws ApiException {
            calls.add("carType:" + name);
            return created();
        }

        @Override
        public String createLocomotiveModel(String name, String type, Integer horsepower) throws ApiException {
            calls.add("model:" + name);
            lastModelType = type;
            lastModelHp = horsepower;
            return created();
        }

        @Override
        public String createRailroad(String name, String reportingMark) throws ApiException {
            calls.add("railroad:" + name + "/" + reportingMark);
            return created();
        }

        private String created() throws ApiException {
            if (failCreates) {
                ProblemDetails p = new ProblemDetails();
                p.code = "CarType.AlreadyExists";
                p.name = "A car type with that name already exists.";
                throw new ApiException("400", 400, p, null);
            }
            return "new-" + nextId++;
        }

        @Override
        public void upsertLinks(String installationId, List<SyncRequests.LinkUpsertItem> items) throws ApiException {
            assertEquals("install-1", installationId);
            if (failLinks) {
                throw new ApiException("503", 503, null, null);
            }
            linkBatches.add(items);
        }

        @Override
        public void deleteLink(String linkId) {
            deleted.add(linkId);
        }
    }

    private FakeApi api;
    private final Map<String, String[]> modelInfo = new HashMap<>();
    private LookupMappingService service;

    @Test
    public void mapsCreatesAndUnmaps() throws Exception {
        EntityType ct = EntityType.CAR_TYPE;
        LookupMapper m = new LookupMapper(lookups(ct, carType("1", "Boxcar")),
                List.of(link("L9", ct, "Old", "1", false)), usage(ct, "Box", 2, "Hopper", 1, "Hopper ", 1));
        LookupMapper.Row box = row(m, ct, "Box");
        LookupMapper.Row old = row(m, ct, "Old");

        List<LookupMappingService.Failure> failures = service.apply("install-1", List.of(
                LookupMappingService.Change.map(box, "1"),
                LookupMappingService.Change.create(row(m, ct, "Hopper")),
                LookupMappingService.Change.create(row(m, ct, "Hopper ")),
                LookupMappingService.Change.unmap(old)));

        assertTrue(failures.isEmpty());
        assertEquals(List.of("carType:Hopper"), api.calls, "same normalized name is created once");
        assertEquals(1, api.linkBatches.size());
        List<SyncRequests.LinkUpsertItem> items = api.linkBatches.get(0);
        assertEquals(3, items.size());
        assertEquals("Hopper", items.get(0).externalId);
        assertEquals("new-1", items.get(0).entityId);
        assertEquals("new-1", items.get(1).entityId);
        assertEquals("Box", items.get(2).externalId);
        assertEquals("1", items.get(2).entityId);
        assertEquals(EntityType.CAR_TYPE, items.get(2).entityType);
        assertNull(items.get(2).isPrimary, "server decides the primary");
        assertEquals(List.of("L9"), api.deleted);
    }

    @Test
    public void failedCreateIsReportedAndNotLinked() throws Exception {
        api.failCreates = true;
        EntityType ct = EntityType.CAR_TYPE;
        LookupMapper m = new LookupMapper(lookups(ct, carType("1", "Boxcar")), List.of(), usage(ct, "Hopper", 1, "Box", 1));

        List<LookupMappingService.Failure> failures = service.apply("install-1", List.of(
                LookupMappingService.Change.create(row(m, ct, "Hopper")),
                LookupMappingService.Change.map(row(m, ct, "Box"), "1")));

        assertEquals(1, failures.size());
        assertEquals("Hopper", failures.get(0).getRow().getJmriValue());
        assertEquals("A car type with that name already exists.", failures.get(0).getMessage());
        assertEquals(1, api.linkBatches.get(0).size(), "the map still goes");
    }

    @Test
    public void failedLinkBatchFailsItsRows() throws Exception {
        api.failLinks = true;
        EntityType ct = EntityType.CAR_TYPE;
        LookupMapper m = new LookupMapper(lookups(ct, carType("1", "Boxcar")), List.of(), usage(ct, "Box", 1));

        List<LookupMappingService.Failure> failures = service.apply("install-1",
                List.of(LookupMappingService.Change.map(row(m, ct, "Box"), "1")));

        assertEquals(1, failures.size());
    }

    @Test
    public void linksAreBatched() throws Exception {
        EntityType ct = EntityType.CAR_TYPE;
        Object[] pairs = new Object[1001 * 2];
        for (int i = 0; i < 1001; i++) {
            pairs[i * 2] = "T" + i;
            pairs[i * 2 + 1] = 1;
        }
        LookupMapper m = new LookupMapper(lookups(ct, carType("1", "Boxcar")), List.of(), usage(ct, pairs));
        List<LookupMappingService.Change> changes = new ArrayList<>();
        m.getRows(ct).forEach(r -> changes.add(LookupMappingService.Change.map(r, "1")));

        service.apply("install-1", changes);

        assertEquals(List.of(500, 500, 1), api.linkBatches.stream().map(List::size).collect(java.util.stream.Collectors.toList()));
    }

    @Test
    public void railroadUsesTheRoadAsMarkAndName() throws Exception {
        EntityType rr = EntityType.RAILROAD;
        LookupMapper m = new LookupMapper(Map.of(), List.of(), usage(rr, "MVL", 3, "MillValleyLines", 1));

        List<LookupMappingService.Failure> failures = service.apply("install-1", List.of(
                LookupMappingService.Change.create(row(m, rr, "MVL")),
                LookupMappingService.Change.create(row(m, rr, "MillValleyLines"))));

        assertEquals(List.of("railroad:MVL/MVL"), api.calls);
        assertEquals(1, failures.size(), "marks over 10 characters are refused before calling");
        assertTrue(failures.get(0).getMessage().contains("10"), failures.get(0).getMessage());
    }

    @Test
    public void modelsCarryJmriTypeAndHp() throws Exception {
        EntityType lm = EntityType.LOCOMOTIVE_MODEL;
        modelInfo.put("SD40-2", new String[]{"diesel", "3000"});
        modelInfo.put("Big Boy", new String[]{"Steam Articulated", ""});
        LookupMapper m = new LookupMapper(Map.of(), List.of(), usage(lm, "SD40-2", 9, "Big Boy", 1));

        service.apply("install-1", List.of(LookupMappingService.Change.create(row(m, lm, "SD40-2"))));
        assertEquals("Diesel", api.lastModelType);
        assertEquals(3000, api.lastModelHp);

        service.apply("install-1", List.of(LookupMappingService.Change.create(row(m, lm, "Big Boy"))));
        assertEquals("Unknown", api.lastModelType);
        assertNull(api.lastModelHp);
    }

    @Test
    public void unmapNeedsALink() {
        EntityType ct = EntityType.CAR_TYPE;
        LookupMapper m = new LookupMapper(Map.of(), List.of(), usage(ct, "Box", 1));
        assertThrows(IllegalArgumentException.class, () -> LookupMappingService.Change.unmap(row(m, ct, "Box")));
    }

    private static LookupMapper.Row row(LookupMapper m, EntityType type, String value) {
        return m.getRows(type).stream().filter(r -> r.getJmriValue().equals(value)).findFirst()
                .orElseThrow(() -> new AssertionError("no row " + value));
    }

    @BeforeEach
    public void setUp() {
        JUnitUtil.setUp();
        api = new FakeApi();
        service = new LookupMappingService(api, new LookupMappingService.ModelInfo() {
            @Override
            public String type(String model) {
                return modelInfo.containsKey(model) ? modelInfo.get(model)[0] : null;
            }

            @Override
            public String horsepower(String model) {
                return modelInfo.containsKey(model) ? modelInfo.get(model)[1] : null;
            }
        });
    }

    @AfterEach
    public void tearDown() {
        JUnitUtil.tearDown();
    }
}
