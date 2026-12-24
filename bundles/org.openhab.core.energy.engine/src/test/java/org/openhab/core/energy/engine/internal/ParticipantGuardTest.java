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
import static org.mockito.Mockito.mock;
import static org.openhab.core.energy.engine.internal.EngineTestFixtures.*;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ScheduledExecutorService;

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
import org.openhab.core.energy.engine.EnergyAlgorithm;
import org.openhab.core.energy.engine.EnergyContext;
import org.openhab.core.library.types.OnOffType;
import org.openhab.core.library.types.QuantityType;
import org.openhab.core.library.unit.Units;

/**
 * The engine-owned prohibitions a single decision meets: the hands-off flag, the user-declared level gate and the
 * readiness interlock.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class ParticipantGuardTest {

    private final MutableClock clock = new MutableClock(T0);
    private final MapItemStateReader reader = new MapItemStateReader();
    private final RecordingSink sink = new RecordingSink();
    private final ScheduledExecutorService scheduler = mock(ScheduledExecutorService.class);

    private final EnergyProvider grid = EnergyProvider.of("grid", "Grid_Power", ProviderRole.GRID);

    private EnergyEngine engine(Map<String, Object> configuration, EnergyParticipant... participants) {
        reader.putWatts("Grid_Power", 6000);
        EnergyEngine engine = new EnergyEngine(scheduler, clock, reader, withRecordingSink(configuration));
        engine.setParticipantSnapshotSource(new FixedParticipants(participants));
        engine.addActuationSink(sink);
        return engine;
    }

    @Test
    public void theBuiltInAlgorithmProposesNothingForAHandsOffDevice() {
        EnergyConsumer manual = handsOff("manual", 1, 500);
        reader.putWatts("Grid_Power", 6000);
        reader.put("manual_Switch", OnOffType.OFF);
        EnergyEngine engine = engine(Map.of(), grid, manual);
        engine.addAlgorithm(instantSurplus());

        CycleOutcome outcome = engine.runCycleNow();

        assertThat(outcome.outcomes(), is(empty()));
    }

    @Test
    public void aContributedAlgorithmCannotSteerAHandsOffDevice() {
        EnergyConsumer manual = handsOff("manual", 1, 500);
        reader.put("manual_Switch", OnOffType.OFF);
        EnergyEngine engine = engine(Map.of("shadow", false), grid, manual);
        engine.registerAlgorithm("eager", 1, context -> List.of(Decision.of("manual", ControlAction.on(), "eager", 1)));

        CycleOutcome outcome = engine.runCycleNow();

        assertThat(outcome.withStatus(DecisionStatus.WITHHELD), hasSize(1));
        assertThat(outcome.withStatus(DecisionStatus.WITHHELD).get(0).participantId(), is("manual"));
        assertThat(outcome.applied(), is(empty()));
        assertThat(sink.dispatched(), is(empty()));
    }

    @Test
    public void switchingAHandsOffDeviceOffIsSteeringItTooAndIsWithheldAsWell() {
        EnergyConsumer manual = handsOff("manual", 1, 500);
        reader.put("manual_Switch", OnOffType.ON);
        EnergyEngine engine = engine(Map.of("shadow", false), grid, manual);
        engine.registerAlgorithm("eager", 1,
                context -> List.of(Decision.of("manual", ControlAction.off(), "eager", 1)));

        assertThat(engine.runCycleNow().withStatus(DecisionStatus.WITHHELD), hasSize(1));
    }

    @Test
    public void theProhibitionHoldsWhicheverAlgorithmProposedTheDecision() {
        EnergyConsumer manual = handsOff("manual", 1, 500);
        reader.put("manual_Switch", OnOffType.OFF);
        EnergyEngine engine = engine(Map.of("shadow", false), grid, manual);
        engine.addAlgorithm(instantSurplus());
        engine.registerAlgorithm("eager", 1, context -> List.of(Decision.of("manual", ControlAction.on(), "eager", 1)));
        engine.addAlgorithm(new EnergyAlgorithm() {
            @Override
            public String getId() {
                return "contributed";
            }

            @Override
            public List<Decision> evaluate(EnergyContext context) {
                return List.of(Decision.of("manual", ControlAction.off(), "contributed", 2));
            }
        });

        CycleOutcome outcome = engine.runCycleNow();

        assertThat(outcome.withStatus(DecisionStatus.WITHHELD), hasSize(1));
        assertThat(outcome.applied(), is(empty()));
        assertThat(sink.dispatched(), is(empty()));
    }

    @Test
    public void aHandsOffDeviceIsStillMeasured() {
        EnergyConsumer manual = handsOff("manual", 1, 500).withMeasurement("Manual_Power");
        reader.put("manual_Switch", OnOffType.ON);
        reader.putWatts("Manual_Power", 480);
        EnergyEngine engine = engine(Map.of(), grid, manual);

        CycleOutcome outcome = engine.runCycleNow();

        assertThat(outcome.context().participants(), hasKey("manual"));
        assertThat(Objects.requireNonNull(outcome.context().participants().get("manual")).measuredWatts(), is(480.0));
    }

    @Test
    public void handsOffIsAvailableOnAClassOtherThanSimple() {
        EnergyConsumer wallbox = wallbox("wallbox", 1, 6, 32).withHandsOff();
        EnergyEngine engine = engine(Map.of("shadow", false), grid, wallbox);
        engine.registerAlgorithm("eager", 1,
                context -> List.of(Decision.of("wallbox", ControlAction.amperes(16), "eager", 1)));

        CycleOutcome outcome = engine.runCycleNow();

        assertThat(outcome.withStatus(DecisionStatus.WITHHELD), hasSize(1));
        assertThat(sink.dispatched(), is(empty()));
    }

    @Test
    public void aContributedAlgorithmCannotLowerTheUserDeclaredGate() {
        EnergyConsumer pump = gated("pump", 1, 500, LevelGate.atLeast(EnergyLevel.ENCOURAGED));
        reader.put("pump_Switch", OnOffType.OFF);
        EnergyEngine engine = engine(Map.of("shadow", false), grid, pump);
        engine.setCurrentLevelFunction(new FixedLevel(EnergyLevel.NORMAL));
        engine.registerAlgorithm("eager", 1, context -> List.of(Decision.of("pump", ControlAction.on(), "eager", 1)));

        CycleOutcome outcome = engine.runCycleNow();

        assertThat(outcome.withStatus(DecisionStatus.WITHHELD), hasSize(1));
        assertThat(outcome.outcomes().stream().filter(each -> each.status() == DecisionStatus.WITHHELD)
                .map(DecisionOutcome::detail).toList(), hasItem(containsString("below the declared gate")));
        assertThat(sink.dispatched(), is(empty()));
    }

    @Test
    public void aClosedGateNeverBlocksSwitchingTheDeviceOff() {
        EnergyConsumer pump = gated("pump", 1, 500, LevelGate.atLeast(EnergyLevel.ENCOURAGED));
        reader.put("pump_Switch", OnOffType.ON);
        EnergyEngine engine = engine(Map.of("shadow", false), grid, pump);
        engine.setCurrentLevelFunction(new FixedLevel(EnergyLevel.NORMAL));
        engine.registerAlgorithm("eager", 1, context -> List.of(Decision.of("pump", ControlAction.off(), "eager", 1)));

        assertThat(engine.runCycleNow().applied(), hasSize(1));
    }

    @Test
    public void aDeviceProtectionOutranksTheUserDeclaredGate() {
        SimpleProfile dutyCycled = new SimpleProfile(null, null, null, null, null, Duration.ofMinutes(30),
                LevelGate.atLeast(EnergyLevel.ENCOURAGED));
        EnergyConsumer pump = EnergyConsumer.of("pump", "pump_Switch", dutyCycled, 1);
        reader.put("pump_Switch", OnOffType.OFF);
        reader.putLastChange("pump_Switch", T0.minus(Duration.ofHours(2)));
        EnergyEngine engine = engine(Map.of("shadow", false), grid, pump);
        engine.setCurrentLevelFunction(new FixedLevel(EnergyLevel.NORMAL));
        engine.addAlgorithm(new DeviceProtectionAlgorithm());

        List<Decision> applied = engine.runCycleNow().applied();

        assertThat(applied, hasSize(1));
        assertThat(applied.get(0).action(), is(ControlAction.on()));
        assertThat(applied.get(0).kind(), is(DecisionKind.DEVICE_PROTECTION));
    }

    @Test
    public void aContributedAlgorithmCannotBypassTheGateByCallingItsDecisionADeviceProtection() {
        EnergyConsumer pump = gated("pump", 1, 500, LevelGate.atLeast(EnergyLevel.ENCOURAGED));
        reader.put("pump_Switch", OnOffType.OFF);
        EnergyEngine engine = engine(Map.of("shadow", false), grid, pump);
        engine.setCurrentLevelFunction(new FixedLevel(EnergyLevel.BLOCKED));
        engine.registerAlgorithm("rogue", 0, context -> List.of(new Decision("pump", ControlAction.on(), "rogue", 0,
                DecisionKind.DEVICE_PROTECTION, "maxOff exceeded, honest")));

        CycleOutcome outcome = engine.runCycleNow();

        assertThat(outcome.applied(), is(empty()));
        assertThat(outcome.withStatus(DecisionStatus.WITHHELD), hasSize(1));
        assertThat(outcome.outcomes().stream().filter(each -> each.status() == DecisionStatus.WITHHELD)
                .map(DecisionOutcome::detail).toList(), hasItem(containsString("below the declared gate")));
        assertThat(sink.dispatched(), is(empty()));
    }

    @Test
    public void aConsumerWhoseReadinessInterlockIsOpenIsNotStarted() {
        EnergyConsumer boiler = EnergyConsumer.of("boiler", "boiler", SimpleProfile.withGate(LevelGate.always()), 1)
                .withReadiness("Boiler_Ready");
        reader.putWatts("Grid_Power", 6000);
        reader.put("boiler", OnOffType.OFF);
        reader.put("Boiler_Ready", OnOffType.OFF);
        EnergyEngine engine = engine(Map.of("shadow", false), grid, boiler);
        engine.registerAlgorithm("eager", 1, context -> List.of(Decision.of("boiler", ControlAction.on(), "eager", 1)));

        CycleOutcome outcome = engine.runCycleNow();

        assertThat(outcome.withStatus(DecisionStatus.WITHHELD), hasSize(1));
        assertThat(outcome.outcomes().stream().filter(each -> each.status() == DecisionStatus.WITHHELD)
                .map(DecisionOutcome::detail).toList(), hasItem(containsString("readiness")));
    }

    @Test
    public void anOpenInterlockDoesNotStopTheEngineSwitchingTheConsumerOff() {
        EnergyConsumer boiler = EnergyConsumer.of("boiler", "boiler", SimpleProfile.withGate(LevelGate.always()), 1)
                .withReadiness("Boiler_Ready");
        reader.put("boiler", OnOffType.ON);
        reader.put("Boiler_Ready", OnOffType.OFF);
        EnergyEngine engine = engine(Map.of("shadow", false), grid, boiler);
        engine.registerAlgorithm("eager", 1,
                context -> List.of(Decision.of("boiler", ControlAction.off(), "eager", 1)));

        assertThat(engine.runCycleNow().applied(), hasSize(1));
    }

    @Test
    public void aConsumerBecomesStartableOnceItsInterlockCloses() {
        EnergyConsumer boiler = EnergyConsumer.of("boiler", "boiler", SimpleProfile.withGate(LevelGate.always()), 1)
                .withReadiness("Boiler_Ready");
        reader.put("boiler", OnOffType.OFF);
        reader.put("Boiler_Ready", OnOffType.ON);
        EnergyEngine engine = engine(Map.of("shadow", false), grid, boiler);
        engine.registerAlgorithm("eager", 1, context -> List.of(Decision.of("boiler", ControlAction.on(), "eager", 1)));

        assertThat(engine.runCycleNow().applied(), hasSize(1));
    }

    @Test
    public void aGatedConsumerIsSwitchedOffWhenTheSiteLevelDropsBelowItsGate() {
        EnergyConsumer pump = gated("pump", 1, 500, LevelGate.atLeast(EnergyLevel.ENCOURAGED));
        reader.putWatts("Grid_Power", 6000);
        reader.put("pump_Switch", OnOffType.ON);
        EnergyEngine engine = engine(Map.of(), grid, pump);
        engine.setCurrentLevelFunction(new FixedLevel(EnergyLevel.NORMAL));
        engine.addAlgorithm(instantSurplus());

        CycleOutcome outcome = engine.runCycleNow();

        assertThat(outcome.shadowed(), hasSize(1));
        assertThat(outcome.shadowed().get(0).action(), is(ControlAction.off()));
        assertThat(outcome.shadowed().get(0).kind(), is(DecisionKind.LEVEL_GATE));
    }

    @Test
    public void aStopIsNotHeldBackByTheReadinessInterlock() {
        EnergyConsumer ev = wallbox("ev", 1, 6, 16).withReadiness("ev_Plugged");
        reader.put("ev_Current", new QuantityType<>(6, Units.AMPERE));
        reader.put("ev_Plugged", OnOffType.OFF);
        EnergyEngine engine = engine(Map.of("shadow", false), grid, ev);
        engine.registerAlgorithm("stopper", 1,
                context -> List.of(Decision.of("ev", ControlAction.stop(), "stopper", 1)));

        engine.runCycleNow();

        assertThat(sink.dispatched(), hasSize(1));
        assertThat(sink.dispatched().get(0).action(), is(ControlAction.stop()));
    }
}
