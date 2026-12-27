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
package org.openhab.core.energy.level.internal;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;
import static org.mockito.Mockito.mock;
import static org.openhab.core.energy.engine.internal.EngineTestFixtures.*;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ScheduledExecutorService;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.openhab.core.energy.ChargeMode;
import org.openhab.core.energy.ControlAction;
import org.openhab.core.energy.EnergyConsumer;
import org.openhab.core.energy.EnergyLevel;
import org.openhab.core.energy.EnergyProvider;
import org.openhab.core.energy.ModeControllableProfile;
import org.openhab.core.energy.ProviderRole;
import org.openhab.core.energy.engine.Decision;
import org.openhab.core.energy.engine.EnergyContext;
import org.openhab.core.energy.engine.ParticipantState;
import org.openhab.core.energy.engine.internal.CycleOutcome;
import org.openhab.core.energy.engine.internal.EnergyEngine;
import org.openhab.core.energy.engine.support.ReasonCodes;
import org.openhab.core.energy.surplus.internal.DefaultSurplusAlgorithm;
import org.openhab.core.energy.surplus.internal.SurplusAllocation;
import org.openhab.core.library.types.QuantityType;
import org.openhab.core.library.types.StringType;
import org.openhab.core.library.unit.Units;

/**
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class ModeLevelAlgorithmTest {

    private static final ModeControllableProfile SG_READY = ModeControllableProfile.of("blocked", "normal",
            "encouraged", "forced");

    private final ModeLevelAlgorithm algorithm = new ModeLevelAlgorithm();
    private final EnergyConsumer heatPump = EnergyConsumer.of("hp", "HeatPump_Mode", SG_READY, 20);

    private List<Decision> evaluate(EnergyLevel level, ParticipantState state) {
        return algorithm.evaluate(context(level).gridWatts(0).participant(state).build());
    }

    private static ParticipantState settled(EnergyConsumer consumer, String mode) {
        return ParticipantState.of(consumer).withReportedState(mode).withLastChangedAt(T0.minus(Duration.ofHours(1)));
    }

    @Test
    public void fourModesFollowTheSgReadyMapping() {
        assertThat(ModeLevelAlgorithm.modeFor(SG_READY, EnergyLevel.BLOCKED), is("blocked"));
        assertThat(ModeLevelAlgorithm.modeFor(SG_READY, EnergyLevel.NORMAL), is("normal"));
        assertThat(ModeLevelAlgorithm.modeFor(SG_READY, EnergyLevel.ENCOURAGED), is("encouraged"));
        assertThat(ModeLevelAlgorithm.modeFor(SG_READY, EnergyLevel.OVERCAPACITY), is("forced"));
    }

    @Test
    public void otherModeCountsAreSpreadOverTheLevelScale() {
        ModeControllableProfile two = ModeControllableProfile.of("off", "on");
        assertThat(List.of(EnergyLevel.values()).stream().map(level -> ModeLevelAlgorithm.modeFor(two, level)).toList(),
                is(List.of("off", "off", "on", "on")));

        ModeControllableProfile three = ModeControllableProfile.of("eco", "normal", "boost");
        assertThat(
                List.of(EnergyLevel.values()).stream().map(level -> ModeLevelAlgorithm.modeFor(three, level)).toList(),
                is(List.of("eco", "normal", "normal", "boost")));

        ModeControllableProfile five = ModeControllableProfile.of("m1", "m2", "m3", "m4", "m5");
        assertThat(
                List.of(EnergyLevel.values()).stream().map(level -> ModeLevelAlgorithm.modeFor(five, level)).toList(),
                is(List.of("m1", "m2", "m4", "m5")));
    }

    @Test
    public void aLevelChangeSelectsTheMatchingMode() {
        List<Decision> decisions = evaluate(EnergyLevel.OVERCAPACITY, settled(heatPump, "normal"));

        assertThat(decisions, hasSize(1));
        assertThat(decisions.get(0).action(), is(ControlAction.mode("forced")));
        assertThat(decisions.get(0).algorithmId(), is(ModeLevelAlgorithm.ID));
    }

    @Test
    public void aConsumerInOffIsHeldAtItsMostRestrictedModeWhateverTheLevel() {
        for (EnergyLevel level : EnergyLevel.values()) {
            List<Decision> decisions = evaluate(level, settled(heatPump, "normal").withChargeMode(ChargeMode.OFF));

            assertThat(decisions, hasSize(1));
            assertThat(decisions.get(0).action(), is(ControlAction.mode("blocked")));
            assertThat(decisions.get(0).reasonCode(), is(ReasonCodes.MODE_OFF));
        }
    }

    @Test
    public void aConsumerInOffThatIsAlreadyRestrictedGetsNoDecision() {
        assertThat(evaluate(EnergyLevel.OVERCAPACITY, settled(heatPump, "blocked").withChargeMode(ChargeMode.OFF)),
                is(empty()));
    }

    @Test
    public void offDoesNotWaitForTheReadinessInterlock() {
        List<Decision> decisions = evaluate(EnergyLevel.OVERCAPACITY,
                settled(heatPump, "forced").withChargeMode(ChargeMode.OFF).withReady(false));

        assertThat(decisions.get(0).action(), is(ControlAction.mode("blocked")));
    }

    @Test
    public void aConsumerAlreadyInTheModeGetsNoDecision() {
        assertThat(evaluate(EnergyLevel.NORMAL, settled(heatPump, "normal")), is(empty()));
        assertThat(evaluate(EnergyLevel.NORMAL, settled(heatPump, "NORMAL")), is(empty()));
    }

    @Test
    public void numericModesAreComparedAsTheItemReportsThem() {
        EnergyConsumer numeric = EnergyConsumer.of("hp", "HeatPump_Mode",
                ModeControllableProfile.of("1", "2", "3", "4"), 20);

        assertThat(evaluate(EnergyLevel.ENCOURAGED, settled(numeric, "3")), is(empty()));
        assertThat(evaluate(EnergyLevel.BLOCKED, settled(numeric, "3")).get(0).action(), is(ControlAction.mode("1")));
    }

    @Test
    public void aModeIsHeldForTheDwellTime() {
        ParticipantState recent = ParticipantState.of(heatPump).withReportedState("normal")
                .withLastChangedAt(T0.minus(Duration.ofMinutes(5)));
        assertThat(evaluate(EnergyLevel.OVERCAPACITY, recent), is(empty()));

        ParticipantState dwelt = ParticipantState.of(heatPump).withReportedState("normal")
                .withLastChangedAt(T0.minus(Duration.ofMinutes(16)));
        assertThat(evaluate(EnergyLevel.OVERCAPACITY, dwelt), hasSize(1));
    }

    @Test
    public void withoutHistoryTheDwellRunsFromTheFirstObservation() {
        ParticipantState justSeen = ParticipantState.of(heatPump).withReportedState("normal")
                .withFirstObservedAt(T0.minus(Duration.ofMinutes(1)));

        assertThat(evaluate(EnergyLevel.OVERCAPACITY, justSeen), is(empty()));
    }

    @Test
    public void anUnknownModeIsSetAtOnce() {
        assertThat(evaluate(EnergyLevel.BLOCKED, ParticipantState.of(heatPump)).get(0).action(),
                is(ControlAction.mode("blocked")));
    }

    @Test
    public void theDwellIsConfigurable() {
        ModeLevelAlgorithm impatient = new ModeLevelAlgorithm(Map.<String, Object> of("modeDwell", 0));
        ParticipantState recent = ParticipantState.of(heatPump).withReportedState("normal")
                .withLastChangedAt(T0.minusSeconds(10));

        assertThat(impatient.evaluate(context(EnergyLevel.OVERCAPACITY).participant(recent).build()), hasSize(1));
    }

    @Test
    public void aConsumerThatIsHandsOffNotReadyOrAwaitingAnAcknowledgementIsLeftAlone() {
        assertThat(evaluate(EnergyLevel.BLOCKED, settled(heatPump.withHandsOff(), "normal")), is(empty()));
        assertThat(evaluate(EnergyLevel.BLOCKED, settled(heatPump, "normal").withReady(false)), is(empty()));
        assertThat(evaluate(EnergyLevel.BLOCKED, settled(heatPump, "normal").withCommandPending(true)), is(empty()));
    }

    @Test
    public void inTheEngineTheAlgorithmCanBeKeptInShadow() {
        MapItemStateReader reader = new MapItemStateReader();
        RecordingSink sink = new RecordingSink();
        reader.putWatts("Grid_Power", 0);
        reader.put("HeatPump_Mode", new StringType("normal"));
        reader.putLastChange("HeatPump_Mode", T0.minus(Duration.ofHours(1)));
        EnergyEngine engine = EnergyEngine.create(mock(ScheduledExecutorService.class), new MutableClock(T0), reader,
                withRecordingSink(Map.of("shadow", false, "shadowedAlgorithms", ModeLevelAlgorithm.ID)));
        engine.setParticipantSnapshotSource(
                new FixedParticipants(EnergyProvider.of("grid", "Grid_Power", ProviderRole.GRID), heatPump));
        engine.setCurrentLevelFunction(new FixedLevel(EnergyLevel.BLOCKED));
        engine.addActuationSink(sink);
        engine.addAlgorithm(algorithm);

        CycleOutcome outcome = engine.runCycleNow();

        assertThat(outcome.shadowed(), hasSize(1));
        assertThat(outcome.shadowed().get(0).action(), is(ControlAction.mode("blocked")));
        assertThat(sink.dispatched(), is(empty()));
    }

    @Test
    public void inTheEngineTheModeIsSentWhenTheAlgorithmIsLive() {
        MapItemStateReader reader = new MapItemStateReader();
        RecordingSink sink = new RecordingSink();
        reader.putWatts("Grid_Power", 0);
        reader.put("HeatPump_Mode", new StringType("normal"));
        reader.putLastChange("HeatPump_Mode", T0.minus(Duration.ofHours(1)));
        EnergyEngine engine = EnergyEngine.create(mock(ScheduledExecutorService.class), new MutableClock(T0), reader,
                withRecordingSink(Map.of("shadow", false)));
        engine.setParticipantSnapshotSource(
                new FixedParticipants(EnergyProvider.of("grid", "Grid_Power", ProviderRole.GRID), heatPump));
        engine.setCurrentLevelFunction(new FixedLevel(EnergyLevel.ENCOURAGED));
        engine.addActuationSink(sink);
        engine.addAlgorithm(algorithm);

        engine.runCycleNow();

        assertThat(sink.dispatched(), hasSize(1));
        assertThat(sink.dispatched().get(0).action(), is(ControlAction.mode("encouraged")));
    }

    @Test
    public void aDeclaredModeDrawIsNotOfferedAgainToALowerPriorityConsumer() {
        EnergyConsumer boiler = simple("boiler", 30, 1500);
        EnergyConsumer declared = EnergyConsumer.of("hp", "HeatPump_Mode",
                SG_READY.withModeDraws(Map.of("forced", new QuantityType<>(2400, Units.WATT))), 20);
        SurplusAllocation shared = SurplusAllocation.withSettings(instantSwitching());
        shared.join(DefaultSurplusAlgorithm.ID);
        DefaultSurplusAlgorithm onOff = new DefaultSurplusAlgorithm(shared);

        EnergyContext without = context(EnergyLevel.OVERCAPACITY).gridWatts(3000)
                .participant(settled(heatPump, "normal")).participant(ParticipantState.of(boiler)).build();
        EnergyContext with = context(EnergyLevel.OVERCAPACITY).gridWatts(3000).participant(settled(declared, "normal"))
                .participant(ParticipantState.of(boiler)).build();

        assertThat("undeclared modes stay exempt", onOff.evaluate(without), hasSize(1));
        assertThat("600 W are left once the heat pump has its 2400 W", onOff.evaluate(with), is(empty()));
    }

    @Test
    public void aHeatPumpAlreadyDrawingItsModeBooksNothingMore() {
        EnergyConsumer boiler = simple("boiler", 30, 1500);
        EnergyConsumer declared = EnergyConsumer.of("hp", "HeatPump_Mode",
                SG_READY.withModeDraws(Map.of("forced", new QuantityType<>(2400, Units.WATT))), 20);
        SurplusAllocation shared = SurplusAllocation.withSettings(instantSwitching());
        shared.join(DefaultSurplusAlgorithm.ID);
        DefaultSurplusAlgorithm onOff = new DefaultSurplusAlgorithm(shared);

        EnergyContext context = context(EnergyLevel.OVERCAPACITY).gridWatts(3000)
                .participant(settled(declared, "forced").withMeasuredWatts(2400))
                .participant(ParticipantState.of(boiler)).build();

        assertThat(onOff.evaluate(context), hasSize(1));
    }
}
