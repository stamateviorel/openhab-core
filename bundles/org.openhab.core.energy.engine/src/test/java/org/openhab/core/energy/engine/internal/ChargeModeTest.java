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
import static org.openhab.core.energy.engine.internal.EngineTestFixtures.*;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.openhab.core.energy.ChargeMode;
import org.openhab.core.energy.ControlAction;
import org.openhab.core.energy.ControllableProfile;
import org.openhab.core.energy.ControllableProfile.BelowMinimum;
import org.openhab.core.energy.ElectricalLimits;
import org.openhab.core.energy.EnergyConsumer;
import org.openhab.core.energy.EnergyLevel;
import org.openhab.core.energy.EnergyProvider;
import org.openhab.core.energy.ProviderRole;
import org.openhab.core.energy.engine.Decision;
import org.openhab.core.energy.engine.EnergyContext;
import org.openhab.core.energy.engine.ParticipantState;
import org.openhab.core.energy.engine.internal.support.PowerEstimator;
import org.openhab.core.energy.engine.internal.support.SteeringSettings;
import org.openhab.core.energy.surplus.internal.ControllableSurplusAlgorithm;
import org.openhab.core.energy.surplus.internal.DefaultSurplusAlgorithm;
import org.openhab.core.energy.surplus.internal.SurplusAllocation;
import org.openhab.core.library.types.StringType;

/**
 * What a charge mode asks of the walk, and that the electrical limits still win over every mode.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class ChargeModeTest {

    private static final Set<Integer> THREE_PHASES = Set.of(1, 2, 3);

    private final SurplusAllocation shared = new SurplusAllocation(instantSwitching());
    private final ControllableSurplusAlgorithm controllable = new ControllableSurplusAlgorithm(shared);
    private final DefaultSurplusAlgorithm onOff = new DefaultSurplusAlgorithm(shared);

    private static EnergyConsumer car(ChargeMode mode, BelowMinimum belowMinimum) {
        return EnergyConsumer
                .of("car", "Car_Current", ControllableProfile.amperes(6, 16).withBelowMinimum(belowMinimum), 10)
                .withPhases(THREE_PHASES).withChargeMode(mode, null);
    }

    private static ParticipantState idle(EnergyConsumer consumer) {
        return ParticipantState.of(consumer).withReportedState("0 A").withPhases(THREE_PHASES);
    }

    private static ParticipantState charging(EnergyConsumer consumer, double amperes) {
        return ParticipantState.of(consumer).withReportedState(amperes + " A").withPhases(THREE_PHASES)
                .withMeasuredWatts(amperes * 230 * 3);
    }

    private List<Decision> evaluate(double gridWatts, ParticipantState state) {
        return controllable.evaluate(context(EnergyLevel.NORMAL).gridWatts(gridWatts).participant(state).build());
    }

    private static double amperes(Decision decision) {
        return ((ControlAction.SetCurrent) decision.action()).current().doubleValue();
    }

    @Test
    public void offStopsARunningConsumerEvenWithPlentyOfSurplus() {
        List<Decision> decisions = evaluate(9000, charging(car(ChargeMode.OFF, BelowMinimum.HOLD), 10));

        assertThat(decisions, hasSize(1));
        assertThat(decisions.get(0).action(), is(ControlAction.stop()));
    }

    @Test
    public void offLeavesAnIdleConsumerAloneAndNeedsNoGridReading() {
        EnergyContext noGrid = context(EnergyLevel.NORMAL).participant(idle(car(ChargeMode.OFF, BelowMinimum.HOLD)))
                .build();

        assertThat(controllable.evaluate(noGrid), is(empty()));
    }

    @Test
    public void offStopsAConsumerWhoseInterlockIsNotReady() {
        ParticipantState unplugged = charging(car(ChargeMode.OFF, BelowMinimum.HOLD), 10).withReady(false);

        assertThat(evaluate(0, unplugged).get(0).action(), is(ControlAction.stop()));
    }

    @Test
    public void surplusStopsBelowTheMinimumEvenWhenTheProfileHolds() {
        EnergyConsumer consumer = car(ChargeMode.SURPLUS, BelowMinimum.HOLD);
        SurplusAllocation slow = new SurplusAllocation(SteeringSettings.fromProperties(Map.of("setpointStopDelay", 0)));
        List<Decision> decisions = new ControllableSurplusAlgorithm(slow)
                .evaluate(context(EnergyLevel.NORMAL).gridWatts(-3000).participant(charging(consumer, 8)).build());

        assertThat(decisions, hasSize(1));
        assertThat(decisions.get(0).action(), is(ControlAction.stop()));
    }

    @Test
    public void surplusDoesNotStartBelowTheMinimum() {
        assertThat(evaluate(2000, idle(car(ChargeMode.SURPLUS, BelowMinimum.HOLD))), is(empty()));
    }

    @Test
    public void minsurplusStartsAnIdleConsumerAtItsMinimumWithoutAnySurplus() {
        List<Decision> decisions = evaluate(-4000, idle(car(ChargeMode.MINSURPLUS, BelowMinimum.STOP)));

        assertThat(decisions, hasSize(1));
        assertThat(amperes(decisions.get(0)), is(6.0));
    }

    @Test
    public void minsurplusAddsTheSpareSolarOnTopOfTheMinimum() {
        List<Decision> decisions = evaluate(5000, idle(car(ChargeMode.MINSURPLUS, BelowMinimum.STOP)));

        assertThat(amperes(decisions.get(0)), is(7.0));
    }

    @Test
    public void minsurplusNeverPausesARunningConsumerTheSiteImports() {
        List<Decision> decisions = evaluate(-6000, charging(car(ChargeMode.MINSURPLUS, BelowMinimum.STOP), 12));

        assertThat(decisions, hasSize(1));
        assertThat(amperes(decisions.get(0)), is(6.0));
    }

    @Test
    public void minsurplusWaitsForItsInterlock() {
        assertThat(evaluate(0, idle(car(ChargeMode.MINSURPLUS, BelowMinimum.STOP)).withReady(false)), is(empty()));
    }

    @Test
    public void fastRunsAtTheMaximumWhateverTheSurplus() {
        List<Decision> decisions = evaluate(-8000, idle(car(ChargeMode.FAST, BelowMinimum.STOP)));

        assertThat(decisions, hasSize(1));
        assertThat(amperes(decisions.get(0)), is(16.0));
    }

    @Test
    public void fastRaisesARunningConsumerToTheMaximum() {
        assertThat(amperes(evaluate(-8000, charging(car(ChargeMode.FAST, BelowMinimum.HOLD), 6)).get(0)), is(16.0));
    }

    @Test
    public void fastRunsWithoutAGridReading() {
        EnergyContext noGrid = context(EnergyLevel.NORMAL).participant(idle(car(ChargeMode.FAST, BelowMinimum.STOP)))
                .build();

        assertThat(amperes(controllable.evaluate(noGrid).get(0)), is(16.0));
    }

    @Test
    public void fastBooksItsDrawSoALowerPriorityConsumerSeesNoSurplus() {
        EnergyConsumer fast = car(ChargeMode.FAST, BelowMinimum.STOP);
        EnergyConsumer eco = EnergyConsumer.of("eco", "Eco_Current", ControllableProfile.amperes(6, 16), 20)
                .withPhases(THREE_PHASES);
        // 16 A on three phases is 11 kW, so the 8 kW export is all spoken for
        EnergyContext context = context(EnergyLevel.NORMAL).gridWatts(8000).participant(idle(fast))
                .participant(idle(eco)).build();

        List<Decision> decisions = controllable.evaluate(context);

        assertThat(decisions, hasSize(1));
        assertThat(decisions.get(0).participantId(), is("car"));
    }

    @Test
    public void autoKeepsTheProfileBehaviour() {
        assertThat(evaluate(-4000, idle(car(ChargeMode.AUTO, BelowMinimum.HOLD))), is(empty()));
        assertThat(amperes(evaluate(-6000, charging(car(ChargeMode.AUTO, BelowMinimum.HOLD), 12)).get(0)), is(6.0));
    }

    @Test
    public void theElectricalLimitTrimsFastToTheHeadroom() {
        EnergyConsumer fast = car(ChargeMode.FAST, BelowMinimum.STOP);
        // 11 A on three phases is 7.6 kW: the budget leaves room for 11 A of the 16 A the mode asks for
        ElectricalLimits limits = ElectricalLimits.ofWatts(7600);
        EnergyContext context = context(EnergyLevel.NORMAL).limits(limits).gridWatts(0).uncontrolledWatts(0)
                .participant(idle(fast)).build();
        List<Decision> decisions = controllable.evaluate(context);
        ElectricalLimitFloor floor = new ElectricalLimitFloor(new PowerEstimator(230));

        ElectricalLimitFloor.Result result = floor.apply(context, decisions);

        assertThat(result.admitted(), hasSize(1));
        assertThat(((ControlAction.SetCurrent) result.admitted().get(0).decision().action()).current().doubleValue(),
                is(11.0));
    }

    @Test
    public void whenTheLimitFloorsARunningFastConsumerTheModeHoldsItAtTheMinimum() {
        EnergyConsumer fast = car(ChargeMode.FAST, BelowMinimum.STOP);
        EnergyContext context = context(EnergyLevel.NORMAL).limits(ElectricalLimits.ofWatts(5000)).gridWatts(0)
                .uncontrolledWatts(1000).participant(charging(fast, 12)).build();
        ElectricalLimitFloor floor = new ElectricalLimitFloor(new PowerEstimator(230));

        ElectricalLimitFloor.Result result = floor.apply(context,
                List.of(Decision.of("car", ControlAction.amperes(16), ControllableSurplusAlgorithm.ID, 10)));

        // 4000 W of headroom is 5.8 A on three phases, below the 6 A minimum: a mode that never pauses
        // is sent to its minimum, a mode that stops is stopped
        ControlAction sent = result.admitted().get(0).decision().action();
        assertThat(sent, is(ControlAction.amperes(6)));
    }

    @Test
    public void aSimpleConsumerFollowsOffAndFast() {
        EnergyConsumer relay = simple("relay", 10, 500).withChargeMode(ChargeMode.OFF, null);
        ParticipantState on = ParticipantState.of(relay).withReportedState("ON").withMeasuredWatts(2000);

        List<Decision> off = onOff.evaluate(context(EnergyLevel.NORMAL).gridWatts(9000).participant(on).build());
        assertThat(off.get(0).action(), is(ControlAction.off()));

        EnergyConsumer eager = simple("relay", 10, 500).withChargeMode(ChargeMode.FAST, null);
        List<Decision> start = onOff.evaluate(context(EnergyLevel.NORMAL).gridWatts(-5000)
                .participant(ParticipantState.of(eager).withReportedState("OFF")).build());
        assertThat(start.get(0).action(), is(ControlAction.on()));
    }

    @Test
    public void theFactoryReadsTheModeItemAndFallsBackToTheDeclaredMode() {
        MapItemStateReader reader = new MapItemStateReader();
        MutableClock clock = new MutableClock(T0);
        EnergyContextFactory factory = new EnergyContextFactory(reader, clock);
        EnergyConsumer consumer = car(ChargeMode.MINSURPLUS, BelowMinimum.STOP).withChargeMode(ChargeMode.MINSURPLUS,
                "Car_Mode");
        EnergyProvider grid = EnergyProvider.of("grid", "Grid_Power", ProviderRole.GRID);
        reader.putWatts("Grid_Power", 0);

        reader.put("Car_Mode", new StringType("FAST"));
        EnergyContext fast = factory.createSnapshot(List.of(grid, consumer), EnergyLevel.NORMAL,
                new EnergyContextFactory.SnapshotRequest(ElectricalLimits.unlimited(), Set.of(), Duration.ZERO));
        assertThat(fast.participant("car").orElseThrow().chargeMode(), is(ChargeMode.FAST));

        reader.put("Car_Mode", new StringType("turbo"));
        EnergyContext unknown = factory.createSnapshot(List.of(grid, consumer), EnergyLevel.NORMAL,
                new EnergyContextFactory.SnapshotRequest(ElectricalLimits.unlimited(), Set.of(), Duration.ZERO));
        assertThat(unknown.participant("car").orElseThrow().chargeMode(), is(ChargeMode.MINSURPLUS));
        assertThat(factory.readingGaps().get("car"), containsString("turbo"));
    }
}
