/*
 * Copyright (c) 2010-2026 Contributors to the openHAB project
 *
 * See the NOTICE file(s) distributed with this work for additional
 * information.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License 2.0 which is available at
 * http://www.eclipse.org/legal/epl-2.0
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.openhab.core.energy.engine.internal;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.openhab.core.energy.engine.internal.EngineTestFixtures.*;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ScheduledExecutorService;

import javax.measure.quantity.Power;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.openhab.core.energy.ControlAction;
import org.openhab.core.energy.EnergyConsumer;
import org.openhab.core.energy.EnergyLevel;
import org.openhab.core.energy.EnergyParticipant;
import org.openhab.core.energy.EnergyProvider;
import org.openhab.core.energy.LevelGate;
import org.openhab.core.energy.ProviderRole;
import org.openhab.core.energy.SimpleProfile;
import org.openhab.core.energy.engine.Decision;
import org.openhab.core.energy.engine.DecisionKind;
import org.openhab.core.energy.engine.OverrideInfo;
import org.openhab.core.library.types.OnOffType;
import org.openhab.core.library.types.QuantityType;
import org.openhab.core.library.unit.Units;

/**
 * What a rule can and cannot do to the engine through an override: it replaces the engine's own decision for a
 * participant until it expires or is released, but the electrical limits and a device protection still win.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class OverrideAlgorithmTest {

    private final MutableClock clock = new MutableClock(T0);
    private final MapItemStateReader reader = new MapItemStateReader();
    private final RecordingSink sink = new RecordingSink();
    private final ScheduledExecutorService scheduler = mock(ScheduledExecutorService.class);
    private final OverrideAlgorithm overrides = new OverrideAlgorithm(clock);

    private final EnergyProvider grid = EnergyProvider.of("grid", "Grid_Power", ProviderRole.GRID);

    private EnergyEngine engine(Map<String, Object> configuration, EnergyParticipant... participants) {
        EnergyEngine engine = new EnergyEngine(scheduler, clock, reader, withRecordingSink(configuration));
        engine.setParticipantSnapshotSource(new FixedParticipants(participants));
        engine.addActuationSink(sink);
        engine.addAlgorithm(new DeviceProtectionAlgorithm());
        engine.addAlgorithm(overrides);
        return engine;
    }

    private static Decision optimizer(String participant, ControlAction action) {
        return Decision.of(participant, action, "optimizer", 5, "its own idea");
    }

    @Test
    public void anOverrideTakesThePlaceOfTheEnginesOwnDecision() {
        EnergyConsumer wallbox = wallbox("wallbox", 1, 6, 32);
        EnergyEngine engine = engine(Map.of("shadow", false), wallbox);
        engine.registerAlgorithm("optimizer", 5, context -> List.of(optimizer("wallbox", ControlAction.amperes(10))));
        overrides.override("wallbox", ControlAction.amperes(16), Duration.ofHours(2), "early departure");

        CycleOutcome outcome = engine.runCycleNow();

        assertThat(outcome.applied(), hasSize(1));
        Decision applied = outcome.applied().get(0);
        assertThat(applied.action(), is(ControlAction.amperes(16)));
        assertThat(applied.algorithmId(), is(OverrideAlgorithm.ID));
        assertThat(applied.reason(), is("override by rule: early departure"));
        assertThat(outcome.withStatus(DecisionStatus.SUPERSEDED), hasSize(1));
    }

    @Test
    public void theOverrideIsListedInTheEngineStatus() {
        EnergyEngine engine = engine(Map.of(), wallbox("wallbox", 1, 6, 32));
        OverrideInfo info = overrides.override("wallbox", ControlAction.amperes(16), Duration.ofHours(2), "why");

        assertThat(engine.getOverrides(), contains(info));
        assertThat(info.expiresAt(), is(T0.plus(Duration.ofHours(2))));
        assertThat(engine.getAlgorithms().stream().map(algorithm -> algorithm.id()).toList(), hasItem("override"));
    }

    @Test
    public void anOverrideLapsesAfterItsDuration() {
        EnergyConsumer wallbox = wallbox("wallbox", 1, 6, 32);
        EnergyEngine engine = engine(Map.of("shadow", false), wallbox);
        engine.registerAlgorithm("optimizer", 5, context -> List.of(optimizer("wallbox", ControlAction.amperes(10))));
        overrides.override("wallbox", ControlAction.amperes(16), Duration.ofMinutes(30), "");

        assertThat(engine.runCycleNow().applied().get(0).action(), is(ControlAction.amperes(16)));

        clock.advance(Duration.ofMinutes(30));
        CycleOutcome later = engine.runCycleNow();

        assertThat(later.applied().get(0).action(), is(ControlAction.amperes(10)));
        assertThat(engine.getOverrides(), is(empty()));
    }

    @Test
    public void aReleasedOverrideHandsTheParticipantBackAtOnce() {
        EnergyConsumer wallbox = wallbox("wallbox", 1, 6, 32);
        EnergyEngine engine = engine(Map.of("shadow", false), wallbox);
        engine.registerAlgorithm("optimizer", 5, context -> List.of(optimizer("wallbox", ControlAction.amperes(10))));
        overrides.override("wallbox", ControlAction.amperes(16), Duration.ofHours(2), "");

        assertThat(overrides.release("wallbox"), is(true));
        assertThat(overrides.release("wallbox"), is(false));

        assertThat(engine.runCycleNow().applied().get(0).action(), is(ControlAction.amperes(10)));
    }

    @Test
    public void aNewOverrideReplacesTheOldOneForTheSameParticipant() {
        overrides.override("wallbox", ControlAction.amperes(16), Duration.ofHours(2), "first");
        overrides.override("wallbox", ControlAction.amperes(8), Duration.ofHours(1), "second");

        assertThat(overrides.overrides(), hasSize(1));
        assertThat(overrides.overrides().get(0).action(), is(ControlAction.amperes(8)));
    }

    @Test
    public void aDeviceProtectionStillOutranksAnOverride() {
        EnergyConsumer compressor = EnergyConsumer.of("compressor", "compressor",
                new SimpleProfile(new QuantityType<Power>(200, Units.WATT), null, null, null, Duration.ofMinutes(10),
                        null, LevelGate.always()),
                1);
        reader.put("compressor", OnOffType.OFF);
        reader.putLastChange("compressor", T0.minus(Duration.ofMinutes(4)));
        EnergyEngine engine = engine(Map.of("shadow", false), compressor);
        overrides.override("compressor", ControlAction.on(), Duration.ofHours(1), "sauna is hot");

        CycleOutcome outcome = engine.runCycleNow();

        assertThat(outcome.applied(), hasSize(1));
        assertThat(outcome.applied().get(0).action(), is(ControlAction.off()));
        assertThat(outcome.applied().get(0).kind(), is(DecisionKind.DEVICE_PROTECTION));

        // once the cooldown is over the override has its way
        clock.advance(Duration.ofMinutes(7));
        reader.putLastChange("compressor", T0.minus(Duration.ofMinutes(11)).plus(Duration.ofMinutes(7)));
        CycleOutcome after = engine.runCycleNow();
        assertThat(after.applied().get(0).action(), is(ControlAction.on()));
        assertThat(after.applied().get(0).algorithmId(), is(OverrideAlgorithm.ID));
    }

    @Test
    public void anOverrideCannotPushTheSitePastItsBudget() {
        EnergyConsumer ev = wallbox("ev", 1, 6, 32).withPhases(Set.of(1, 2, 3));
        reader.putWatts("Grid_Power", -9000).put("ev_Current", new QuantityType<>(10, Units.AMPERE));
        EnergyEngine engine = engine(Map.of("shadow", false, "budget", 10000), grid, ev);
        overrides.override("ev", ControlAction.amperes(32), Duration.ofHours(2), "full power");

        CycleOutcome outcome = engine.runCycleNow();

        assertThat(outcome.applied(), hasSize(1));
        Decision trimmed = outcome.applied().get(0);
        assertThat(trimmed.algorithmId(), is(ElectricalLimitFloor.ID));
        assertThat(trimmed.action(), is(not(ControlAction.amperes(32))));
    }

    @Test
    public void anOverrideAboveTheDeclaredMaximumIsClampedToIt() {
        EnergyEngine engine = engine(Map.of("shadow", false), wallbox("wallbox", 1, 6, 32));
        overrides.override("wallbox", ControlAction.amperes(63), Duration.ofHours(2), "full power");

        CycleOutcome outcome = engine.runCycleNow();

        assertThat(outcome.applied(), hasSize(1));
        Decision applied = outcome.applied().get(0);
        assertThat(applied.algorithmId(), is(OverrideAlgorithm.ID));
        assertThat(applied.action(), is(ControlAction.amperes(32)));
        assertThat(applied.reason(), containsString("above the declared maximum"));
    }

    @Test
    public void anOverrideGivenAsAPowerReachesACurrentSteeredDeviceInAmperes() {
        EnergyEngine engine = engine(Map.of("shadow", false), wallbox("wallbox", 1, 6, 32).withPhases(Set.of(1)));
        overrides.override("wallbox", ControlAction.watts(3680), Duration.ofHours(2), "");

        assertThat(engine.runCycleNow().applied().get(0).action(), is(ControlAction.amperes(16)));
    }

    @Test
    public void aNegativeOverrideIsRejectedAndTheDeviceStaysWithTheOtherAlgorithms() {
        EnergyEngine engine = engine(Map.of("shadow", false), wallbox("wallbox", 1, 6, 32));
        engine.registerAlgorithm("optimizer", 5, context -> List.of(optimizer("wallbox", ControlAction.amperes(10))));
        overrides.override("wallbox", ControlAction.amperes(-16), Duration.ofHours(2), "");

        CycleOutcome outcome = engine.runCycleNow();

        assertThat(outcome.withStatus(DecisionStatus.REJECTED), hasSize(1));
        assertThat(outcome.withStatus(DecisionStatus.SUPERSEDED), is(empty()));
        assertThat(outcome.applied(), hasSize(1));
        assertThat(outcome.applied().get(0).algorithmId(), is("optimizer"));
        assertThat(outcome.applied().get(0).action(), is(ControlAction.amperes(10)));
    }

    @Test
    public void aSetpointOverrideOfASwitchedLoadIsRejected() {
        EnergyEngine engine = engine(Map.of("shadow", false), simple("boiler", 1, 2000));
        overrides.override("boiler", ControlAction.watts(1500), Duration.ofHours(2), "");

        CycleOutcome outcome = engine.runCycleNow();

        assertThat(outcome.applied(), is(empty()));
        assertThat(outcome.withStatus(DecisionStatus.REJECTED), hasSize(1));
    }

    @Test
    public void anOverrideIsNotStoppedByAClosedLevelGate() {
        EnergyConsumer heater = gated("heater", 1, 2000, LevelGate.atLeast(EnergyLevel.OVERCAPACITY));
        reader.put("heater_Switch", OnOffType.OFF);
        EnergyEngine engine = engine(Map.of("shadow", false), heater);
        overrides.override("heater", ControlAction.on(), Duration.ofHours(1), "sauna");

        CycleOutcome outcome = engine.runCycleNow();

        assertThat(outcome.applied(), hasSize(1));
        assertThat(outcome.applied().get(0).action(), is(ControlAction.on()));
    }

    @Test
    public void aHandsOffParticipantIsStillLeftAlone() {
        EnergyConsumer heater = handsOff("heater", 1, 2000);
        EnergyEngine engine = engine(Map.of("shadow", false), heater);
        overrides.override("heater", ControlAction.on(), Duration.ofHours(1), "");

        CycleOutcome outcome = engine.runCycleNow();

        assertThat(outcome.applied(), is(empty()));
        assertThat(outcome.withStatus(DecisionStatus.WITHHELD), hasSize(1));
    }

    @Test
    public void shadowModeHoldsAnOverrideBackLikeAnyDecision() {
        EnergyEngine engine = engine(Map.of(), wallbox("wallbox", 1, 6, 32));
        overrides.override("wallbox", ControlAction.amperes(16), Duration.ofHours(2), "");

        CycleOutcome outcome = engine.runCycleNow();

        assertThat(outcome.shadowed(), hasSize(1));
        assertThat(sink.dispatched(), is(empty()));
    }

    @Test
    public void anOverrideForAnUnknownParticipantDoesNothing() {
        EnergyEngine engine = engine(Map.of("shadow", false), wallbox("wallbox", 1, 6, 32));
        overrides.override("nobody", ControlAction.on(), Duration.ofHours(2), "");

        assertThat(engine.runCycleNow().outcomes(), is(empty()));
    }

    @Test
    public void aDurationOutsideTheRangeIsRefused() {
        assertThrows(IllegalArgumentException.class,
                () -> overrides.override("wallbox", ControlAction.on(), Duration.ZERO, ""));
        assertThrows(IllegalArgumentException.class,
                () -> overrides.override("wallbox", ControlAction.on(), Duration.ofHours(25), ""));
        assertThrows(IllegalArgumentException.class,
                () -> overrides.override(" ", ControlAction.on(), Duration.ofHours(1), ""));
    }
}
