package jmri.jmrit.railops.engine;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

import javax.annotation.CheckForNull;

import jmri.jmrit.railops.api.ApiException;
import jmri.jmrit.railops.api.RailOpsClient;
import jmri.jmrit.railops.api.model.EntityType;
import jmri.jmrit.railops.api.model.RosterModels;
import jmri.jmrit.railops.api.model.SyncModels;
import jmri.jmrit.railops.fields.LookupResolver;

/**
 * Maps JMRI lookup text (roads, car types, engine models) to RailOps lookups through lookup
 * links, and proposes matches for unmapped values.
 * <p>
 * Rules, from the backend contract's "Lookup mapping":
 * <ul>
 * <li>Many JMRI values may map to one RailOps lookup; each JMRI value maps to one lookup.</li>
 * <li>When RailOps assigns a lookup, JMRI gets the lookup's primary value, unless the item's
 * current JMRI value already maps to that lookup ({@link #chooseJmriValue}).</li>
 * <li>Matches are proposed by normalized name (case, spaces and punctuation ignored) and are
 * only proposals: the user confirms them.</li>
 * </ul>
 */
public final class LookupMapper implements LookupResolver {

    /** The lookup kinds that are mapped, in the order they are shown. */
    public static final List<EntityType> TYPES =
            List.of(EntityType.RAILROAD, EntityType.CAR_TYPE, EntityType.LOCOMOTIVE_MODEL);

    /** A RailOps lookup, reduced to what mapping needs. */
    public static final class Lookup {
        private final EntityType _type;
        private final String _id;
        private final String _label;
        private final String _jmriName;
        private final List<String> _matchNames;

        public Lookup(EntityType type, String id, String label, String jmriName, List<String> matchNames) {
            _type = type;
            _id = Objects.requireNonNull(id);
            _label = label;
            _jmriName = jmriName;
            _matchNames = List.copyOf(matchNames);
        }

        public static Lookup of(RosterModels.Railroad r) {
            String mark = r.reportingMark == null ? "" : r.reportingMark.trim();
            String name = r.name == null ? "" : r.name.trim();
            String label = name.isEmpty() || name.equalsIgnoreCase(mark) ? mark : mark + " (" + name + ")";
            return new Lookup(EntityType.RAILROAD, r.id, label, mark.isEmpty() ? name : mark, names(mark, name));
        }

        public static Lookup of(RosterModels.CarType t) {
            String name = t.name == null ? "" : t.name.trim();
            return new Lookup(EntityType.CAR_TYPE, t.id, name, name, names(name));
        }

        public static Lookup of(RosterModels.LocomotiveModel m) {
            String name = m.name == null ? "" : m.name.trim();
            return new Lookup(EntityType.LOCOMOTIVE_MODEL, m.id, name, name, names(name));
        }

        private static List<String> names(String... names) {
            List<String> list = new ArrayList<>();
            for (String n : names) {
                if (!n.isEmpty()) {
                    list.add(n);
                }
            }
            return list;
        }

        public EntityType getType() {
            return _type;
        }

        public String getId() {
            return _id;
        }

        /**
         * @return how the lookup is shown to the user
         */
        public String getLabel() {
            return _label;
        }

        /**
         * @return the text to register in JMRI when no JMRI value is linked yet (a railroad's
         *         reporting mark, otherwise the name)
         */
        public String getJmriName() {
            return _jmriName;
        }

        /**
         * @return the names a JMRI value is matched against (a railroad's mark and name)
         */
        public List<String> getMatchNames() {
            return _matchNames;
        }

        @Override
        public String toString() {
            return _label;
        }
    }

    /** One JMRI value and where it stands. */
    public static final class Row {
        private final EntityType _type;
        private final String _jmriValue;
        private final int _usage;
        private final SyncModels.Link _link;
        private final Lookup _mapped;
        private final Lookup _proposed;
        private final boolean _ambiguous;

        Row(EntityType type, String jmriValue, int usage, @CheckForNull SyncModels.Link link,
                @CheckForNull Lookup mapped, @CheckForNull Lookup proposed, boolean ambiguous) {
            _type = type;
            _jmriValue = jmriValue;
            _usage = usage;
            _link = link;
            _mapped = mapped;
            _proposed = proposed;
            _ambiguous = ambiguous;
        }

        public EntityType getType() {
            return _type;
        }

        public String getJmriValue() {
            return _jmriValue;
        }

        /**
         * @return how many JMRI cars or engines use the value; 0 for a link no item uses any more
         */
        public int getUsage() {
            return _usage;
        }

        /**
         * @return the value's lookup link, or null when it has none
         */
        @CheckForNull
        public SyncModels.Link getLink() {
            return _link;
        }

        /**
         * @return the lookup the value is linked to, or null when unlinked or linked to a
         *         lookup that no longer exists
         */
        @CheckForNull
        public Lookup getMapped() {
            return _mapped;
        }

        /**
         * @return a lookup whose name matches, when the value is not mapped and exactly one matches
         */
        @CheckForNull
        public Lookup getProposed() {
            return _proposed;
        }

        /**
         * @return true when the value is not mapped and several lookups match its name
         */
        public boolean isAmbiguous() {
            return _ambiguous;
        }

        public boolean isPrimary() {
            return _link != null && _link.isPrimary && _mapped != null;
        }

        /**
         * @return true when the value has a link but its lookup was deleted in RailOps
         */
        public boolean isLinkedToDeleted() {
            return _link != null && _mapped == null;
        }
    }

    private final Map<EntityType, Map<String, Lookup>> _lookups = new EnumMap<>(EntityType.class);
    private final Map<EntityType, Map<String, SyncModels.Link>> _linksByValue = new EnumMap<>(EntityType.class);
    private final Map<EntityType, List<Row>> _rows = new EnumMap<>(EntityType.class);

    /**
     * @param lookups RailOps lookups by kind
     * @param links   this installation's links; links that are not lookup links are ignored
     * @param usage   JMRI value use counts by kind, from the JMRI roster
     */
    public LookupMapper(Map<EntityType, List<Lookup>> lookups, List<SyncModels.Link> links,
            Map<EntityType, Map<String, Integer>> usage) {
        for (EntityType type : TYPES) {
            Map<String, Lookup> byId = new LinkedHashMap<>();
            List<Lookup> sorted = new ArrayList<>(lookups.getOrDefault(type, List.of()));
            sorted.sort(Comparator.comparing(Lookup::getLabel, String.CASE_INSENSITIVE_ORDER));
            for (Lookup l : sorted) {
                byId.put(l.getId(), l);
            }
            _lookups.put(type, byId);
            _linksByValue.put(type, new HashMap<>());
        }
        for (SyncModels.Link link : links) {
            if (link.entityType != null && _linksByValue.containsKey(link.entityType) && link.externalId != null) {
                _linksByValue.get(link.entityType).put(link.externalId, link);
            }
        }
        for (EntityType type : TYPES) {
            _rows.put(type, buildRows(type, usage.getOrDefault(type, Map.of())));
        }
    }

    /**
     * Load every RailOps lookup and this installation's lookup links. Blocks, so call it off
     * the EDT.
     *
     * @param client         the API client
     * @param installationId this profile's installation ID
     * @param usage          JMRI value use counts by kind, from the JMRI roster
     * @return the mapper
     * @throws ApiException         if a call fails
     * @throws InterruptedException if interrupted
     */
    public static LookupMapper fetch(RailOpsClient client, String installationId,
            Map<EntityType, Map<String, Integer>> usage) throws ApiException, InterruptedException {
        Map<EntityType, List<Lookup>> lookups = new EnumMap<>(EntityType.class);
        List<Lookup> railroads = new ArrayList<>();
        client.getAllRailroads().forEach(r -> railroads.add(Lookup.of(r)));
        lookups.put(EntityType.RAILROAD, railroads);
        List<Lookup> types = new ArrayList<>();
        client.getAllCarTypes().forEach(t -> types.add(Lookup.of(t)));
        lookups.put(EntityType.CAR_TYPE, types);
        List<Lookup> models = new ArrayList<>();
        client.getAllLocomotiveModels().forEach(m -> models.add(Lookup.of(m)));
        lookups.put(EntityType.LOCOMOTIVE_MODEL, models);
        List<SyncModels.Link> links = new ArrayList<>();
        for (EntityType type : TYPES) {
            links.addAll(client.getAllLinks(installationId, type));
        }
        return new LookupMapper(lookups, links, usage);
    }

    private List<Row> buildRows(EntityType type, Map<String, Integer> usage) {
        Map<String, Integer> values = new TreeMap<>(String.CASE_INSENSITIVE_ORDER.thenComparing(Comparator.naturalOrder()));
        values.putAll(usage);
        for (String linked : _linksByValue.get(type).keySet()) {
            values.putIfAbsent(linked, 0);
        }
        Map<String, List<Lookup>> byKey = new HashMap<>();
        for (Lookup l : _lookups.get(type).values()) {
            for (String n : l.getMatchNames()) {
                List<Lookup> list = byKey.computeIfAbsent(normalize(n), k -> new ArrayList<>());
                if (!list.contains(l)) {
                    list.add(l);
                }
            }
        }
        List<Row> rows = new ArrayList<>();
        for (Map.Entry<String, Integer> e : values.entrySet()) {
            SyncModels.Link link = _linksByValue.get(type).get(e.getKey());
            Lookup mapped = link == null ? null : _lookups.get(type).get(link.entityId);
            Lookup proposed = null;
            boolean ambiguous = false;
            if (mapped == null) {
                List<Lookup> candidates = byKey.getOrDefault(normalize(e.getKey()), List.of());
                if (candidates.size() == 1) {
                    proposed = candidates.get(0);
                } else {
                    ambiguous = candidates.size() > 1;
                }
            }
            rows.add(new Row(type, e.getKey(), e.getValue(), link, mapped, proposed, ambiguous));
        }
        return Collections.unmodifiableList(rows);
    }

    /**
     * @param type a lookup kind
     * @return every JMRI value in use or linked, sorted
     */
    public List<Row> getRows(EntityType type) {
        return _rows.getOrDefault(type, List.of());
    }

    /**
     * @param type a lookup kind
     * @return the RailOps lookups, sorted by label
     */
    public List<Lookup> getLookups(EntityType type) {
        return List.copyOf(_lookups.getOrDefault(type, Map.of()).values());
    }

    @CheckForNull
    public Lookup getLookup(EntityType type, String id) {
        return _lookups.getOrDefault(type, Map.of()).get(id);
    }

    /**
     * @param type a lookup kind
     * @return how many JMRI values in use have no usable mapping
     */
    public int countUnmapped(EntityType type) {
        int n = 0;
        for (Row r : getRows(type)) {
            if (r.getMapped() == null && r.getUsage() > 0) {
                n++;
            }
        }
        return n;
    }

    @Override
    @CheckForNull
    public String railOpsId(EntityType type, String jmriName) {
        SyncModels.Link link = _linksByValue.getOrDefault(type, Map.of()).get(jmriName);
        if (link == null || getLookup(type, link.entityId) == null) {
            return null;
        }
        return link.entityId;
    }

    /**
     * The JMRI value for a lookup: its primary link, or failing that the first linked value in
     * sort order (a lookup can lose its primary when that link is deleted).
     */
    @Override
    @CheckForNull
    public String jmriName(EntityType type, String railOpsId) {
        String fallback = null;
        for (SyncModels.Link link : _linksByValue.getOrDefault(type, Map.of()).values()) {
            if (railOpsId.equals(link.entityId)) {
                if (link.isPrimary) {
                    return link.externalId;
                }
                if (fallback == null || link.externalId.compareTo(fallback) < 0) {
                    fallback = link.externalId;
                }
            }
        }
        return fallback;
    }

    /**
     * What to write into JMRI when RailOps assigns a lookup to an item. A current value that
     * already maps to the lookup is left alone, so {@code Boxcar-50} is not rewritten to a
     * primary {@code Boxcar-40}.
     *
     * @param type      a lookup kind
     * @param current   the item's current normalized JMRI value, or null
     * @param railOpsId the lookup RailOps assigned
     * @return the JMRI value to write, or null when the lookup has no link (register
     *         {@link Lookup#getJmriName()} and link it as primary)
     */
    @CheckForNull
    public String chooseJmriValue(EntityType type, @CheckForNull String current, String railOpsId) {
        if (current != null && railOpsId.equals(railOpsId(type, current))) {
            return current;
        }
        return jmriName(type, railOpsId);
    }

    /**
     * @param s a name
     * @return the name lower-cased with everything but letters and digits removed
     */
    public static String normalize(@CheckForNull String s) {
        if (s == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder(s.length());
        s.toLowerCase(Locale.ROOT).codePoints()
                .filter(Character::isLetterOrDigit)
                .forEach(sb::appendCodePoint);
        return sb.toString();
    }
}
