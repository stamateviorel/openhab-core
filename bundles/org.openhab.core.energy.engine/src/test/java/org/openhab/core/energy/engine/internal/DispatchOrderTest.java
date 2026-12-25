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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.openhab.core.energy.engine.internal.EngineTestFixtures.*;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.openhab.core.energy.ControlAction;
import org.openhab.core.energy.EnergyConsumer;
import org.openhab.core.energy.EnergyLevel;
import org.openhab.core.energy.EnergyParticipant;
import org.openhab.core.energy.EnergyProvider;
import org.openhab.core.energy.ProviderRole;
import org.openhab.core.energy.engine.ActuationSink;
import org.openhab.core.energy.engine.Decision;
import org.openhab.core.energy.engine.DecisionKind;
import org.openhab.core.energy.engine.EnergyContext;
import org.openhab.core.energy.engine.ParticipantState;
import org.openhab.core.library.types.OnOffType;
import org.openhab.core.library.types.QuantityType;
import org.openhab.core.library.unit.Units;

/**
 * What reaches a device: what will not be sent is decided before anything is booked, readiness only
 * holds back a start, and the safe state outranks whatever an algorithm decided.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class DispatchOrderTest {

    private final MutableClock clock = new MutableClock(T0);
    private final MapItemStateReader reader = new MapItemStateReader();
    private final RecordingSink sink = new RecordingSink();
    private final ScheduledExecutorService scheduler = mock(ScheduledExecutorService.class);

    private final EnergyProvider grid = EnergyProvider.of("grid", "Grid_Power", ProviderRole.GRID);

    private EnergyEngine engine(Map<String, Object> configuration, EnergyParticipant... participants) {
        EnergyEngine engine = new EnergyEngine(scheduler, clock, reader, withRecordingSink(configuration));
        engine.setParticipantSnapshotSource(new FixedParticipants(participants));
        engine.addActuationSink(sink);
        return engine;
    }

    @Test
    public void aShadowedSwitchOffFreesNoHeadroomForALiveSwitchOn() {
        EnergyConsumer boiler = simple("boiler", 1, 3000).withMeasurement("Boiler_Power");
        EnergyConsumer heating = simple("heating", 2, 1500);
        reader.putWatts("Grid_Power", -5000).putWatts("Boiler_Power", 3000).put("boiler_Switch", OnOffType.ON)
                .put("heating_Switch", OnOffType.OFF);
        // the site is over its budget; the floor switches the boiler off, but only in shadow
        EnergyEngine engine = engine(Map.of("shadow", false, "budget", 4500, "shadowedParticipants", "boiler"), grid,
                boiler, heating);
        engine.registerAlgorithm("keep", 1, context -> List.of(Decision.of("boiler", ControlAction.on(), "keep", 1),
                Decision.of("heating", ControlAction.on(), "keep", 2)));

        CycleOutcome outcome = engine.runCycleNow();

        assertThat(outcome.withStatus(DecisionStatus.SHADOWED).get(0).action(), is(ControlAction.off()));
        assertThat(outcome.applied(), is(empty()));
        assertThat(outcome.withStatus(DecisionStatus.DEFERRED).stream().map(Decision::participantId).toList(),
                hasItem("heating"));
    }

    @Test
    public void theFloorsStopForAShadowedAlgorithmIsShadowedToo() {
        EnergyConsumer ev = wallbox("ev", 1, 6, 32).withPhases(Set.of(1, 2, 3));
        reader.putWatts("Grid_Power", -12000).put("ev_Current", new QuantityType<>(16, Units.AMPERE));
        EnergyEngine engine = engine(Map.of("shadow", false, "budget", 10000, "shadowedAlgorithms", "trial"), grid, ev);
        engine.registerAlgorithm("trial", 1,
                context -> List.of(Decision.of("ev", ControlAction.amperes(32), "trial", 1)));

        CycleOutcome outcome = engine.runCycleNow();

        assertThat(outcome.withStatus(DecisionStatus.SHADOWED), hasSize(1));
        assertThat(outcome.withStatus(DecisionStatus.SHADOWED).get(0).action(), is(ControlAction.stop()));
        assertThat(sink.dispatched(), is(empty()));
    }

    @Test
    public void aReductionReachesADeviceWhoseReadinessIsOpen() {
        EnergyConsumer ev = wallbox("ev", 1, 6, 32).withPhases(Set.of(1, 2, 3)).withReadiness("EV_Ready");
        reader.putWatts("Grid_Power", -11000).put("ev_Current", new QuantityType<>(16, Units.AMPERE)).put("EV_Ready",
                OnOffType.OFF);
        EnergyEngine engine = engine(Map.of("shadow", false), grid, ev);
        engine.registerAlgorithm("throttle", 1,
                context -> List.of(Decision.of("ev", ControlAction.amperes(8), "throttle", 1)));

        CycleOutcome outcome = engine.runCycleNow();

        assertThat(outcome.withStatus(DecisionStatus.WITHHELD), is(empty()));
        assertThat(sink.dispatched().get(0).action(), is(ControlAction.amperes(8)));
    }

    @Test
    public void theSafeStateReachesADeviceWhoseReadinessIsOpen() {
        EnergyConsumer ev = wallbox("ev", 1, 6, 32).withPhases(Set.of(1, 2, 3)).withReadiness("EV_Ready");
        reader.put("ev_Current", new QuantityType<>(16, Units.AMPERE)).put("EV_Ready", OnOffType.OFF);
        // the grid reading is missing, so the site is floored
        EnergyEngine engine = engine(Map.of("shadow", false), grid, ev);

        CycleOutcome outcome = engine.runCycleNow();

        assertThat(outcome.withStatus(DecisionStatus.WITHHELD), is(empty()));
        assertThat(sink.dispatched().get(0).action(), is(ControlAction.amperes(6)));
    }

    @Test
    public void aStartIsStillHeldBackWhileTheReadinessIsOpen() {
        EnergyConsumer ev = wallbox("ev", 1, 6, 32).withPhases(Set.of(1, 2, 3)).withReadiness("EV_Ready");
        reader.putWatts("Grid_Power", 0).put("ev_Current", new QuantityType<>(0, Units.AMPERE)).put("EV_Ready",
                OnOffType.OFF);
        EnergyEngine engine = engine(Map.of("shadow", false), grid, ev);
        engine.registerAlgorithm("eager", 1,
                context -> List.of(Decision.of("ev", ControlAction.amperes(8), "eager", 1)));

        assertThat(engine.runCycleNow().withStatus(DecisionStatus.WITHHELD), hasSize(1));
    }

    @Test
    public void whileStaleTheFloorReplacesADecisionThatKeepsADeviceAboveIt() {
        ParticipantState state = ParticipantState.of(wallbox("ev", 1, 6, 32)).withPhases(Set.of(1, 2, 3))
                .withReportedState("16 A");
        EnergyContext context = context(EnergyLevel.NORMAL).measurementsStale(true).participant(state).build();
        Decision keep = Decision.of("ev", ControlAction.amperes(16), "test", 1);

        List<ElectricalLimitFloor.Admission> result = new SafeStatePass().apply(context,
                List.of(new ElectricalLimitFloor.Admission(keep, null, "")));

        assertThat(result, hasSize(1));
        assertThat(result.get(0).decision().action(), is(ControlAction.amperes(6)));
        assertThat(result.get(0).decision().kind(), is(DecisionKind.ELECTRICAL_LIMIT));
        assertThat(result.get(0).original(), is(keep));
    }

    @Test
    public void anElectricalStopIsNotHeldBackBehindAnUnacknowledgedCommand() {
        EngineAcknowledgementTracker tracker = new EngineAcknowledgementTracker(Duration.ofMinutes(1), true);
        EnergyContext context = context(EnergyLevel.NORMAL).build();
        tracker.recordDispatch(Decision.of("ev", ControlAction.amperes(16), "test", 1), T0);

        assertThat(tracker.isSuppressed(Decision.of("ev", ControlAction.amperes(10), "test", 1), context), is(true));
        assertThat(tracker.isSuppressed(new Decision("ev", ControlAction.stop(), ElectricalLimitFloor.ID, 1,
                DecisionKind.ELECTRICAL_LIMIT, "overload"), context), is(false));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void deactivationCancelsTheCyclesStillQueued() {
        ScheduledFuture<Object> deferred = mock(ScheduledFuture.class);
        Future<Object> submitted = mock(Future.class);
        doReturn(deferred).when(scheduler).schedule(any(Runnable.class), anyLong(), any(TimeUnit.class));
        doReturn(submitted).when(scheduler).submit(any(Runnable.class));
        reader.putWatts("Grid_Power", 0);
        EnergyEngine engine = engine(Map.of(), grid);
        engine.activate();

        engine.triggerEvaluation();
        engine.triggerEvaluation();
        ArgumentCaptor<Runnable> queued = ArgumentCaptor.forClass(Runnable.class);
        verify(scheduler).submit(queued.capture());
        engine.deactivate();

        verify(deferred).cancel(false);
        verify(submitted).cancel(false);
        queued.getValue().run();
        assertThat("a cycle that slipped through after deactivation does nothing", engine.lastCycle(), is(nullValue()));
    }

    /** Refuses every decision while told to, the way a sink does whose control Item is missing. */
    private static final class RefusingSink implements ActuationSink {

        private final List<Decision> delivered = new ArrayList<>();
        private volatile boolean refusing = true;

        @Override
        public String getId() {
            return "recording";
        }

        @Override
        public void dispatch(Decision decision, EnergyContext context) {
            if (refusing) {
                throw new IllegalStateException("Item 'Battery_Setpoint' does not exist");
            }
            delivered.add(decision);
        }
    }

    @Test
    public void aDecisionTheSinkCannotDeliverIsRejectedAndNotAwaited() {
        EnergyProvider battery = EnergyProvider.controllable("battery", "Battery_Power", ProviderRole.BATTERY,
                "Battery_Setpoint", -3000, 3000, null);
        reader.putWatts("Grid_Power", 0).putWatts("Battery_Power", 0).putWatts("Battery_Setpoint", 0);
        RefusingSink refusing = new RefusingSink();
        EnergyEngine engine = new EnergyEngine(scheduler, clock, reader, withRecordingSink(Map.of("shadow", false)));
        engine.setParticipantSnapshotSource(new FixedParticipants(grid, battery));
        engine.addActuationSink(refusing);
        engine.registerAlgorithm("steer", 1,
                context -> List.of(Decision.of("battery", ControlAction.watts(2000), "steer", 1)));

        DecisionOutcome first = engine.runCycleNow().forParticipant("battery").orElseThrow();
        clock.advance(Duration.ofSeconds(15));
        CycleOutcome second = engine.runCycleNow();

        assertThat(first.status(), is(DecisionStatus.REJECTED));
        assertThat(first.detail(), is("actuation failed: Item 'Battery_Setpoint' does not exist"));
        assertThat(second.forParticipant("battery").orElseThrow().status(), is(DecisionStatus.REJECTED));
        assertThat(second.context().participant("battery").orElseThrow().commandPending(), is(false));
        assertThat(engine.rejectedDecisionCount(), is(2L));

        refusing.refusing = false;
        clock.advance(Duration.ofSeconds(15));
        assertThat(engine.runCycleNow().forParticipant("battery").orElseThrow().status(), is(DecisionStatus.APPLIED));
        clock.advance(Duration.ofSeconds(15));
        assertThat(engine.runCycleNow().forParticipant("battery").orElseThrow().status(),
                is(DecisionStatus.SUPPRESSED));
        assertThat(refusing.delivered, hasSize(1));
    }
}
