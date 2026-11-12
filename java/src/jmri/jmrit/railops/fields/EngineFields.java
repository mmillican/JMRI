package jmri.jmrit.railops.fields;

import java.util.List;

import jmri.InstanceManager;
import jmri.jmrit.operations.rollingstock.cars.CarRoads;
import jmri.jmrit.operations.rollingstock.engines.Engine;
import jmri.jmrit.operations.rollingstock.engines.EngineLengths;
import jmri.jmrit.operations.rollingstock.engines.EngineModels;
import jmri.jmrit.railops.api.Patch;
import jmri.jmrit.railops.api.model.EntityType;
import jmri.jmrit.railops.api.model.RosterModels;
import jmri.jmrit.railops.api.model.SyncRequests.LocomotiveUpsertRow;

/**
 * The engine fields synced in Phase 1.
 * <p>
 * Checked against JMRI 5.x source and a real profile (2026-11-12):
 * <ul>
 * <li>JMRI keeps length and horsepower on the engine <em>model</em> ({@code EngineModels}),
 * not the engine. Writing either changes every engine of that model, and an engine with no
 * model ignores the write. RailOps keeps both per locomotive. Both are marked
 * {@link FieldSpec#isOnModel()} so the engine can treat them with care.</li>
 * <li>Model is written before length and horsepower, so they land on the right model.</li>
 * <li>Engines share the {@code CarRoads} list with cars.</li>
 * <li>RailOps {@code weight} is prototype weight and JMRI's is model weight: not synced.
 * JMRI {@code built} has no RailOps field yet: not synced.</li>
 * </ul>
 */
public final class EngineFields {

    public static final FieldSpec<Engine, RosterModels.Locomotive, LocomotiveUpsertRow> ROAD =
            FieldSpec.<Engine, RosterModels.Locomotive, LocomotiveUpsertRow>builder("road", Owner.RAILOPS)
                    .identity()
                    .lookup(EntityType.RAILROAD)
                    .jmri(Engine::getRoadName, Engine::setRoadName)
                    .register(n -> InstanceManager.getDefault(CarRoads.class).addName(n))
                    .api(l -> l.railroad == null ? null : l.railroad.id, (r, v) -> {
                        if (v != null) {
                            r.railroadId = v;
                        }
                    })
                    .build();

    public static final FieldSpec<Engine, RosterModels.Locomotive, LocomotiveUpsertRow> NUMBER =
            FieldSpec.<Engine, RosterModels.Locomotive, LocomotiveUpsertRow>builder("number", Owner.RAILOPS)
                    .identity()
                    .jmri(Engine::getNumber, Engine::setNumber)
                    .api(l -> l.roadNumber, (r, v) -> {
                        if (v != null) {
                            r.roadNumber = v;
                        }
                    })
                    .convert(FieldSpec.TEXT, FieldSpec.TEXT)
                    .build();

    public static final FieldSpec<Engine, RosterModels.Locomotive, LocomotiveUpsertRow> MODEL =
            FieldSpec.<Engine, RosterModels.Locomotive, LocomotiveUpsertRow>builder("model", Owner.RAILOPS)
                    .lookup(EntityType.LOCOMOTIVE_MODEL)
                    .jmri(Engine::getModel, Engine::setModel)
                    .register(n -> InstanceManager.getDefault(EngineModels.class).addName(n))
                    .api(l -> l.model == null ? null : l.model.id, (r, v) -> {
                        if (v != null) {
                            r.locomotiveModelId = Patch.of(v);
                        }
                    })
                    .build();

    public static final FieldSpec<Engine, RosterModels.Locomotive, LocomotiveUpsertRow> LENGTH =
            FieldSpec.<Engine, RosterModels.Locomotive, LocomotiveUpsertRow>builder("length", Owner.RAILOPS)
                    .onModel()
                    .neverClearInJmri()
                    .jmri(Engine::getLength, Engine::setLength)
                    .register(n -> InstanceManager.getDefault(EngineLengths.class).addName(n))
                    .api(l -> l.length == null ? null : l.length.toString(),
                            (r, v) -> r.length = v == null ? Patch.clear() : Patch.of(Integer.valueOf(v)))
                    .convert((v, c) -> Values.lengthToApi("length", v, c.isMetric()),
                            (v, c) -> Values.lengthToJmri("length", v, c.isMetric()))
                    .build();

    public static final FieldSpec<Engine, RosterModels.Locomotive, LocomotiveUpsertRow> HP =
            FieldSpec.<Engine, RosterModels.Locomotive, LocomotiveUpsertRow>builder("hp", Owner.RAILOPS)
                    .onModel()
                    .jmri(Engine::getHp, Engine::setHp)
                    .api(l -> l.horsePower == null ? null : l.horsePower.toString(),
                            (r, v) -> r.horsePower = v == null ? Patch.clear() : Patch.of(Integer.valueOf(v)))
                    .convert((v, c) -> Values.positiveInt("hp", v), (v, c) -> Values.positiveInt("hp", v))
                    .build();

    public static final FieldSpec<Engine, RosterModels.Locomotive, LocomotiveUpsertRow> COMMENT =
            FieldSpec.<Engine, RosterModels.Locomotive, LocomotiveUpsertRow>builder("comment", Owner.NEGOTIATED)
                    .comment()
                    .jmri(Engine::getComment, Engine::setComment)
                    .api(l -> l.notes, (r, v) -> r.notes = v == null ? Patch.clear() : Patch.of(v))
                    .convert(FieldSpec.TEXT, FieldSpec.TEXT)
                    .build();

    /** Every synced engine field, in the order they are written. */
    public static final List<FieldSpec<Engine, RosterModels.Locomotive, LocomotiveUpsertRow>> ALL =
            List.of(ROAD, NUMBER, MODEL, LENGTH, HP, COMMENT);

    private EngineFields() {
    }
}
