package jmri.jmrit.railops.engine;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import javax.annotation.CheckForNull;

import jmri.jmrit.railops.Bundle;
import jmri.jmrit.railops.api.ApiException;
import jmri.jmrit.railops.api.RailOpsClient;
import jmri.jmrit.railops.api.model.EntityType;
import jmri.jmrit.railops.api.model.SyncRequests;

/**
 * Applies the user's lookup mapping choices: creates approved RailOps lookups, then writes
 * and removes lookup links. Blocks, so call it off the EDT.
 */
public final class LookupMappingService {

    /** RailOps limits reporting marks to this many characters. */
    static final int MAX_REPORTING_MARK = 10;

    /** RailOps' locomotive model types; anything else is sent as Unknown. */
    static final List<String> LOCOMOTIVE_TYPES = List.of("Diesel", "Electric", "Steam"); // NOI18N
    static final String UNKNOWN_TYPE = "Unknown"; // NOI18N

    /** The API calls this needs. */
    public interface Api {
        /** @return the new car type's ID */
        String createCarType(String name) throws ApiException, InterruptedException;

        /** @return the new model's ID */
        String createLocomotiveModel(String name, String type, @CheckForNull Integer horsepower)
                throws ApiException, InterruptedException;

        /** @return the new railroad's ID */
        String createRailroad(String name, String reportingMark) throws ApiException, InterruptedException;

        void upsertLinks(String installationId, List<SyncRequests.LinkUpsertItem> items)
                throws ApiException, InterruptedException;

        void deleteLink(String linkId) throws ApiException, InterruptedException;

        static Api of(RailOpsClient client) {
            return new Api() {
                @Override
                public String createCarType(String name) throws ApiException, InterruptedException {
                    SyncRequests.CreateCarTypeRequest r = new SyncRequests.CreateCarTypeRequest();
                    r.name = name;
                    return client.createCarType(r).id;
                }

                @Override
                public String createLocomotiveModel(String name, String type, Integer horsepower)
                        throws ApiException, InterruptedException {
                    SyncRequests.CreateLocomotiveModelRequest r = new SyncRequests.CreateLocomotiveModelRequest();
                    r.name = name;
                    r.type = type;
                    r.horsepower = horsepower;
                    return client.createLocomotiveModel(r).id;
                }

                @Override
                public String createRailroad(String name, String reportingMark) throws ApiException, InterruptedException {
                    SyncRequests.CreateRailroadRequest r = new SyncRequests.CreateRailroadRequest();
                    r.name = name;
                    r.reportingMark = reportingMark;
                    return client.createRailroad(r).id;
                }

                @Override
                public void upsertLinks(String installationId, List<SyncRequests.LinkUpsertItem> items)
                        throws ApiException, InterruptedException {
                    client.upsertLinks(installationId, items);
                }

                @Override
                public void deleteLink(String linkId) throws ApiException, InterruptedException {
                    client.deleteLink(linkId);
                }
            };
        }
    }

    /** JMRI's details for an engine model, used when creating it in RailOps. */
    public interface ModelInfo {
        @CheckForNull
        String type(String model);

        @CheckForNull
        String horsepower(String model);
    }

    public enum Action {
        /** Link the value to an existing RailOps lookup. */
        MAP,
        /** Create a RailOps lookup named after the value, then link it. */
        CREATE,
        /** Remove the value's link. */
        UNMAP
    }

    /** One choice from the mapping dialog. */
    public static final class Change {
        private final LookupMapper.Row _row;
        private final Action _action;
        private final String _lookupId;

        private Change(LookupMapper.Row row, Action action, @CheckForNull String lookupId) {
            _row = Objects.requireNonNull(row);
            _action = action;
            _lookupId = lookupId;
        }

        public static Change map(LookupMapper.Row row, String lookupId) {
            return new Change(row, Action.MAP, Objects.requireNonNull(lookupId));
        }

        public static Change create(LookupMapper.Row row) {
            return new Change(row, Action.CREATE, null);
        }

        public static Change unmap(LookupMapper.Row row) {
            if (row.getLink() == null) {
                throw new IllegalArgumentException("not linked: " + row.getJmriValue());
            }
            return new Change(row, Action.UNMAP, null);
        }

        public LookupMapper.Row getRow() {
            return _row;
        }

        public Action getAction() {
            return _action;
        }

        @CheckForNull
        public String getLookupId() {
            return _lookupId;
        }
    }

    /** A change that did not apply, with a message for the user. */
    public static final class Failure {
        private final LookupMapper.Row _row;
        private final String _message;

        Failure(LookupMapper.Row row, String message) {
            _row = row;
            _message = message;
        }

        public LookupMapper.Row getRow() {
            return _row;
        }

        public String getMessage() {
            return _message;
        }
    }

    private final Api _api;
    private final ModelInfo _models;

    public LookupMappingService(Api api, ModelInfo models) {
        _api = api;
        _models = models;
    }

    /**
     * Apply the changes: creates first (values with the same normalized name share one new
     * lookup), then link writes in batches, then unlinks.
     *
     * @param installationId this profile's installation ID
     * @param changes        the user's choices
     * @return the changes that failed; empty when all applied
     * @throws InterruptedException if interrupted while waiting for the server
     */
    public List<Failure> apply(String installationId, List<Change> changes) throws InterruptedException {
        List<Failure> failures = new ArrayList<>();
        List<LookupMapper.Row> linkRows = new ArrayList<>();
        List<SyncRequests.LinkUpsertItem> linkItems = new ArrayList<>();

        Map<String, List<LookupMapper.Row>> creates = new LinkedHashMap<>();
        for (Change c : changes) {
            if (c.getAction() == Action.CREATE) {
                LookupMapper.Row r = c.getRow();
                creates.computeIfAbsent(r.getType() + "|" + LookupMapper.normalize(r.getJmriValue()),
                        k -> new ArrayList<>()).add(r);
            }
        }
        for (List<LookupMapper.Row> group : creates.values()) {
            LookupMapper.Row first = group.get(0);
            String id;
            try {
                id = create(first);
            } catch (ApiException e) {
                for (LookupMapper.Row r : group) {
                    failures.add(new Failure(r, message(e)));
                }
                continue;
            } catch (IllegalArgumentException e) {
                for (LookupMapper.Row r : group) {
                    failures.add(new Failure(r, e.getMessage()));
                }
                continue;
            }
            for (LookupMapper.Row r : group) {
                linkRows.add(r);
                linkItems.add(linkItem(r, id));
            }
        }

        for (Change c : changes) {
            if (c.getAction() == Action.MAP) {
                linkRows.add(c.getRow());
                linkItems.add(linkItem(c.getRow(), c.getLookupId()));
            }
        }
        for (int start = 0; start < linkItems.size(); start += RailOpsClient.MAX_FETCH_BATCH) {
            int end = Math.min(linkItems.size(), start + RailOpsClient.MAX_FETCH_BATCH);
            try {
                _api.upsertLinks(installationId, new ArrayList<>(linkItems.subList(start, end)));
            } catch (ApiException e) {
                for (LookupMapper.Row r : linkRows.subList(start, end)) {
                    failures.add(new Failure(r, message(e)));
                }
            }
        }

        for (Change c : changes) {
            if (c.getAction() == Action.UNMAP) {
                try {
                    _api.deleteLink(c.getRow().getLink().id);
                } catch (ApiException e) {
                    failures.add(new Failure(c.getRow(), message(e)));
                }
            }
        }
        return failures;
    }

    private String create(LookupMapper.Row row) throws ApiException, InterruptedException {
        String value = row.getJmriValue();
        switch (row.getType()) {
            case CAR_TYPE:
                return _api.createCarType(value);
            case LOCOMOTIVE_MODEL:
                return _api.createLocomotiveModel(value, railOpsType(_models.type(value)),
                        horsepower(_models.horsepower(value)));
            case RAILROAD:
                if (value.length() > MAX_REPORTING_MARK) {
                    throw new IllegalArgumentException(Bundle.getMessage("MappingMarkTooLong", value, MAX_REPORTING_MARK));
                }
                return _api.createRailroad(value, value);
            default:
                throw new IllegalArgumentException("not a lookup: " + row.getType());
        }
    }

    private static SyncRequests.LinkUpsertItem linkItem(LookupMapper.Row row, String lookupId) {
        SyncRequests.LinkUpsertItem item = new SyncRequests.LinkUpsertItem();
        item.entityType = row.getType();
        item.entityId = lookupId;
        item.externalId = row.getJmriValue();
        // null: the server makes the first link for a lookup primary and keeps existing flags
        item.isPrimary = null;
        return item;
    }

    /**
     * @param jmriType a JMRI engine model type
     * @return Diesel, Electric or Steam when JMRI's type is one of those, otherwise Unknown
     */
    static String railOpsType(@CheckForNull String jmriType) {
        if (jmriType != null) {
            for (String t : LOCOMOTIVE_TYPES) {
                if (t.equalsIgnoreCase(jmriType.trim())) {
                    return t;
                }
            }
        }
        return UNKNOWN_TYPE;
    }

    @CheckForNull
    static Integer horsepower(@CheckForNull String hp) {
        if (hp == null) {
            return null;
        }
        try {
            int n = Integer.parseInt(hp.trim());
            return n > 0 ? n : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String message(ApiException e) {
        String detail = e.getProblem() == null ? null : e.getProblem().describe();
        return detail == null ? e.getMessage() : detail;
    }

    /**
     * @param type a lookup kind
     * @return the kind's name for messages
     */
    public static String typeName(EntityType type) {
        switch (type) {
            case RAILROAD:
                return Bundle.getMessage("MappingRoads");
            case CAR_TYPE:
                return Bundle.getMessage("MappingCarTypes");
            case LOCOMOTIVE_MODEL:
                return Bundle.getMessage("MappingModels");
            default:
                return type.name();
        }
    }
}
