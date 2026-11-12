package jmri.jmrit.railops.fields;

import java.util.HashMap;
import java.util.Map;

import jmri.jmrit.railops.api.model.EntityType;

/**
 * A lookup resolver backed by maps, for tests.
 */
public class MapLookupResolver implements LookupResolver {

    private final Map<String, String> _toId = new HashMap<>();
    private final Map<String, String> _toName = new HashMap<>();

    /**
     * Map a JMRI name to a RailOps ID both ways.
     *
     * @param type the lookup kind
     * @param name the JMRI name
     * @param id   the RailOps ID
     * @return this
     */
    public MapLookupResolver map(EntityType type, String name, String id) {
        _toId.put(type + "|" + name, id);
        _toName.putIfAbsent(type + "|" + id, name);
        return this;
    }

    @Override
    public String railOpsId(EntityType type, String jmriName) {
        return _toId.get(type + "|" + jmriName);
    }

    @Override
    public String jmriName(EntityType type, String railOpsId) {
        return _toName.get(type + "|" + railOpsId);
    }
}
