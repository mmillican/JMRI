package jmri.jmrit.railops.engine;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import jmri.jmrit.railops.api.model.EntityType;
import jmri.jmrit.railops.api.model.SyncModels;

/**
 * Builders for lookup mapping tests.
 */
public final class LookupFixtures {

    private LookupFixtures() {
    }

    public static LookupMapper.Lookup carType(String id, String name) {
        return new LookupMapper.Lookup(EntityType.CAR_TYPE, id, name, name, List.of(name));
    }

    public static LookupMapper.Lookup model(String id, String name) {
        return new LookupMapper.Lookup(EntityType.LOCOMOTIVE_MODEL, id, name, name, List.of(name));
    }

    public static LookupMapper.Lookup railroad(String id, String mark, String name) {
        jmri.jmrit.railops.api.model.RosterModels.Railroad r = new jmri.jmrit.railops.api.model.RosterModels.Railroad();
        r.id = id;
        r.reportingMark = mark;
        r.name = name;
        return LookupMapper.Lookup.of(r);
    }

    public static SyncModels.Link link(String linkId, EntityType type, String externalId, String entityId, boolean primary) {
        SyncModels.Link l = new SyncModels.Link();
        l.id = linkId;
        l.entityType = type;
        l.externalId = externalId;
        l.entityId = entityId;
        l.isPrimary = primary;
        return l;
    }

    public static Map<EntityType, Map<String, Integer>> usage(EntityType type, Object... valueCountPairs) {
        Map<EntityType, Map<String, Integer>> usage = new EnumMap<>(EntityType.class);
        Map<String, Integer> counts = new TreeMap<>();
        for (int i = 0; i < valueCountPairs.length; i += 2) {
            counts.put((String) valueCountPairs[i], (Integer) valueCountPairs[i + 1]);
        }
        usage.put(type, counts);
        return usage;
    }

    public static Map<EntityType, List<LookupMapper.Lookup>> lookups(EntityType type, LookupMapper.Lookup... lookups) {
        Map<EntityType, List<LookupMapper.Lookup>> map = new EnumMap<>(EntityType.class);
        map.put(type, List.of(lookups));
        return map;
    }
}
