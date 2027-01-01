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

import java.util.List;
import java.util.Map;
import java.util.Set;

import javax.measure.quantity.Power;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.openhab.core.energy.ControlAction;
import org.openhab.core.energy.ElectricalLimits;
import org.openhab.core.energy.EnergyConsumer;
import org.openhab.core.energy.EnergyLevel;
import org.openhab.core.energy.EnergyProvider;
import org.openhab.core.energy.ModeControllableProfile;
import org.openhab.core.energy.ProviderRole;
import org.openhab.core.energy.engine.Decision;
import org.openhab.core.energy.engine.DecisionKind;
import org.openhab.core.energy.engine.EnergyContext;
import org.openhab.core.energy.engine.ParticipantState;
import org.openhab.core.energy.engine.support.PowerEstimator;
import org.openhab.core.library.types.QuantityType;
import org.openhab.core.library.unit.Units;

/**
 * What the electrical-limit floor books before the first decision, and what it sends when a decision
 * does not fit.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class ElectricalLimitLedgerTest {

    private static final String TEST_ALGORITHM = "test";

    private final ElectricalLimitFloor floor = new ElectricalLimitFloor(new PowerEstimator(230));

    private static ParticipantState chargingAt16Amps() {
        // 16 A on three phases is 11040 W, which the snapshot subtracted from the uncontrolled load
        return ParticipantState.of(wallbox("ev", 1, 6, 32).withMeasurement("EV_Power")).withPhases(Set.of(1, 2, 3))
                .withReportedState("16 A").withMeasuredWatts(11040);
    }

    private static EnergyConsumer heatPump() {
        return EnergyConsumer
                .of("heatpump", "HeatPump_Mode",
                        ModeControllableProfile.of("blocked", "normal", "forced")
                                .withModeDraws(Map.of("blocked", new QuantityType<Power>(0, Units.WATT), "normal",
                                        new QuantityType<Power>(2000, Units.WATT), "forced",
                                        new QuantityType<Power>(5000, Units.WATT))),
                        1)
                .withMeasurement("HeatPump_Power");
    }

    @Test
    public void aChargingWallboxIsBookedAlthoughItDoesNotReportOn() {
        EnergyConsumer boiler = simple("boiler", 2, 3000);
        EnergyContext context = context(EnergyLevel.NORMAL).limits(ElectricalLimits.ofWatts(14000))
                .uncontrolledWatts(2000).participant(chargingAt16Amps()).participant(ParticipantState.of(boiler))
                .build();

        ElectricalLimitFloor.Result result = floor.apply(context,
                List.of(Decision.of("boiler", ControlAction.on(), TEST_ALGORITHM, 2)));

        // 2000 W of house load, 11040 W charging, 3000 W of boiler is more than 14000 W
        assertThat(result.admitted(), is(empty()));
        assertThat(result.rejected().get(0).status(), is(DecisionStatus.DEFERRED));
    }

    @Test
    public void aRunningModeConsumerIsBookedAlthoughItDoesNotReportOn() {
        EnergyConsumer boiler = simple("boiler", 2, 3000);
        EnergyContext context = context(EnergyLevel.NORMAL).limits(ElectricalLimits.ofWatts(6000))
                .uncontrolledWatts(1000)
                .participant(ParticipantState.of(heatPump()).withReportedState("normal").withMeasuredWatts(2500))
                .participant(ParticipantState.of(boiler)).build();

        ElectricalLimitFloor.Result result = floor.apply(context,
                List.of(Decision.of("boiler", ControlAction.on(), TEST_ALGORITHM, 2)));

        assertThat(result.admitted(), is(empty()));
    }

    @Test
    public void aBatteryChargingFromTheGridIsBookedUntilItsOwnDecisionReplacesIt() {
        EnergyProvider battery = EnergyProvider.controllable("battery", "Battery_Power", ProviderRole.BATTERY,
                "Battery_Setpoint", -5000, 5000, null);
        EnergyConsumer boiler = simple("boiler", 2, 4000);
        EnergyContext context = context(EnergyLevel.NORMAL).limits(ElectricalLimits.ofWatts(10000))
                .uncontrolledWatts(3000).participant(ParticipantState.of(battery).withMeasuredWatts(4000))
                .participant(ParticipantState.of(boiler)).build();
        Decision boilerOn = Decision.of("boiler", ControlAction.on(), TEST_ALGORITHM, 2);

        assertThat(floor.apply(context, List.of(boilerOn)).admitted(), is(empty()));

        ElectricalLimitFloor.Result throttled = floor.apply(context,
                List.of(Decision.of("battery", ControlAction.watts(1000), TEST_ALGORITHM, 1), boilerOn));
        assertThat(throttled.admitted(), hasSize(2));
    }

    private static EnergyProvider steeredBattery() {
        return EnergyProvider.controllable("battery", "Battery_Power", ProviderRole.BATTERY, "Battery_Setpoint", -5000,
                5000, null);
    }

    @Test
    public void aDischargeThatIsOnlyCommandedFreesNoTotalHeadroom() {
        EnergyContext context = context(EnergyLevel.NORMAL).limits(ElectricalLimits.ofWatts(10000))
                .uncontrolledWatts(8000).participant(ParticipantState.of(steeredBattery()).withMeasuredWatts(0))
                .participant(ParticipantState.of(simple("heater", 2, 3000))).build();

        ElectricalLimitFloor.Result result = floor.apply(context,
                List.of(Decision.of("battery", ControlAction.watts(-3000), TEST_ALGORITHM, 1),
                        Decision.of("heater", ControlAction.on(), TEST_ALGORITHM, 2)));

        // 8000 W of house load and the 3000 W heater do not fit in 10000 W until the discharge is measured
        assertThat(result.admitted(), hasSize(1));
        assertThat(result.admitted().get(0).decision().participantId(), is("battery"));
        assertThat(result.rejected().get(0).decision().participantId(), is("heater"));
        assertThat(result.rejected().get(0).status(), is(DecisionStatus.DEFERRED));
    }

    @Test
    public void aDischargeThatIsOnlyCommandedFreesNoPhaseHeadroom() {
        ElectricalLimits limits = ElectricalLimits.ofWatts(30000).withPhaseWatts(1, 3680).withPhaseWatts(2, 3680)
                .withPhaseWatts(3, 3680);
        // a battery on phase 1 only; a supply on undeclared phases is credited to none anyway
        EnergyContext context = context(EnergyLevel.NORMAL).limits(limits).uncontrolledWatts(2000)
                .uncontrolledPhaseWatts(1, 2000)
                .participant(ParticipantState.of(steeredBattery()).withPhases(Set.of(1)).withMeasuredWatts(0))
                .participant(ParticipantState.of(simple("heater", 2, 3000))).build();

        ElectricalLimitFloor.Result result = floor.apply(context,
                List.of(Decision.of("battery", ControlAction.watts(-3000), TEST_ALGORITHM, 1),
                        Decision.of("heater", ControlAction.on(), TEST_ALGORITHM, 2)));

        assertThat(result.admitted(), hasSize(1));
        assertThat(result.rejected().get(0).decision().participantId(), is("heater"));
    }

    @Test
    public void aMeasuredDischargeStillCountsThroughThePhaseReading() {
        ElectricalLimits limits = ElectricalLimits.ofWatts(30000).withPhaseWatts(1, 3680).withPhaseWatts(2, 3680)
                .withPhaseWatts(3, 3680);
        // 3500 W of house load on phase 1, of which the discharging battery covers 3000 W
        EnergyContext context = context(EnergyLevel.NORMAL).limits(limits).uncontrolledWatts(3500)
                .uncontrolledPhaseWatts(1, 500)
                .participant(ParticipantState.of(steeredBattery()).withMeasuredWatts(-3000))
                .participant(ParticipantState.of(simple("heater", 2, 3000))).build();

        ElectricalLimitFloor.Result result = floor.apply(context,
                List.of(Decision.of("battery", ControlAction.watts(-3000), TEST_ALGORITHM, 1),
                        Decision.of("heater", ControlAction.on(), TEST_ALGORITHM, 2)));

        assertThat(result.rejected(), is(empty()));
        assertThat(result.admitted(), hasSize(2));
    }

    @Test
    public void aWallboxDeclaredToHoldIsSentItsMinimumWhenItsReductionDoesNotFit() {
        ParticipantState holding = ParticipantState.of(holdingWallbox("ev", 1, 6, 32)).withPhases(Set.of(1, 2, 3))
                .withReportedState("32 A");
        // 32 A is 22080 W; 3000 W is left, less than the 4140 W of its 6 A minimum
        EnergyContext context = context(EnergyLevel.NORMAL).limits(ElectricalLimits.ofWatts(25080))
                .uncontrolledWatts(22080).participant(holding).build();

        ElectricalLimitFloor.Result result = floor.apply(context,
                List.of(Decision.of("ev", ControlAction.amperes(20), TEST_ALGORITHM, 1)));

        assertThat(result.rejected(), is(empty()));
        assertThat(result.admitted(), hasSize(1));
        assertThat(result.admitted().get(0).decision().action(), is(ControlAction.amperes(6)));
        assertThat(result.admitted().get(0).decision().kind(), is(DecisionKind.ELECTRICAL_LIMIT));
    }

    @Test
    public void aModeReductionThatDoesNotFitIsNeverDeferred() {
        EnergyContext context = context(EnergyLevel.NORMAL).limits(ElectricalLimits.ofWatts(2000))
                .uncontrolledWatts(1000)
                .participant(ParticipantState.of(heatPump()).withReportedState("forced").withMeasuredWatts(5000))
                .build();

        ElectricalLimitFloor.Result result = floor.apply(context,
                List.of(Decision.of("heatpump", ControlAction.mode("normal"), TEST_ALGORITHM, 1)));

        assertThat(result.rejected(), is(empty()));
        assertThat(result.admitted(), hasSize(1));
        assertThat(result.admitted().get(0).decision().action(), is(ControlAction.mode("blocked")));
    }

    @Test
    public void aTrimNeverRaisesTheSetpointThatWasDecided() {
        // the meter still shows 16 A while the wallbox is told to go down to 6 A
        EnergyContext context = context(EnergyLevel.NORMAL).limits(ElectricalLimits.ofWatts(9000)).uncontrolledWatts(0)
                .participant(chargingAt16Amps()).build();

        ElectricalLimitFloor.Result result = floor.apply(context,
                List.of(Decision.of("ev", ControlAction.amperes(6), TEST_ALGORITHM, 1)));

        assertThat(result.admitted(), hasSize(1));
        assertThat(result.admitted().get(0).decision().action(), is(ControlAction.amperes(6)));
    }

    @Test
    public void aConsumerDeclaringNoPhasesIsBookedOnEveryPhase() {
        EnergyConsumer heater = simple("heater", 1, 3000);
        ElectricalLimits limits = ElectricalLimits.ofWatts(20000).withPhaseWatts(1, 3680).withPhaseWatts(2, 3680)
                .withPhaseWatts(3, 3680);
        EnergyContext context = context(EnergyLevel.NORMAL).limits(limits).uncontrolledWatts(2000)
                .uncontrolledPhaseWatts(1, 2000).participant(ParticipantState.of(heater)).build();

        ElectricalLimitFloor.Result result = floor.apply(context,
                List.of(Decision.of("heater", ControlAction.on(), TEST_ALGORITHM, 1)));

        // it may be on phase 1, where 2000 W and 3000 W do not fit in 3680 W
        assertThat(result.admitted(), is(empty()));
    }

    private static EnergyContext.Builder threePhasesOf25AmpsWithoutReadings() {
        EnergyContext.Builder builder = context(EnergyLevel.NORMAL)
                .limits(ElectricalLimits.ofAmperesPerPhase(25, 230, 3)).uncontrolledWatts(500);
        for (int phase = 1; phase <= 3; phase++) {
            builder.uncontrolledPhaseWatts(phase, 500);
        }
        return builder;
    }

    @Test
    public void aChargingBatteryWithoutPhasesDoesNotFillEveryPhase() {
        ParticipantState car = ParticipantState.of(wallbox("ev", 1, 6, 16)).withPhases(Set.of(1, 2, 3))
                .withReportedState("0 A");
        EnergyContext context = threePhasesOf25AmpsWithoutReadings()
                .participant(ParticipantState.of(steeredBattery()).withMeasuredWatts(5000)).participant(car).build();

        ElectricalLimitFloor.Result result = floor.apply(context,
                List.of(Decision.of("ev", ControlAction.amperes(7), TEST_ALGORITHM, 1)));

        // three phases share the 5000 W the battery charges with, so 1610 W more fits on each
        assertThat(result.rejected(), is(empty()));
        assertThat(result.admitted().get(0).decision().action(), is(ControlAction.amperes(7)));
    }

    @Test
    public void aRunningDeviceWithoutPhasesDoesNotFillEveryPhase() {
        ParticipantState heatPump = ParticipantState.of(simple("heatpump", 2, 6000).withMeasurement("HeatPump_Power"))
                .withReportedState("ON").withMeasuredWatts(6000);
        ParticipantState car = ParticipantState.of(wallbox("ev", 1, 6, 16)).withPhases(Set.of(1, 2, 3))
                .withReportedState("0 A");
        EnergyContext context = threePhasesOf25AmpsWithoutReadings().participant(heatPump).participant(car).build();

        ElectricalLimitFloor.Result result = floor.apply(context,
                List.of(Decision.of("ev", ControlAction.amperes(7), TEST_ALGORITHM, 1)));

        assertThat(result.rejected(), is(empty()));
        assertThat(result.admitted().get(0).decision().action(), is(ControlAction.amperes(7)));
    }

    @Test
    public void aCarWithoutPhasesDoesNotCompeteWithItsOwnDrawOnAPhaseThatIsRead() {
        ParticipantState car = ParticipantState.of(wallbox("ev", 1, 6, 32).withMeasurement("EV_Power"))
                .withReportedState("16 A").withMeasuredWatts(11040);
        EnergyContext.Builder builder = context(EnergyLevel.NORMAL)
                .limits(ElectricalLimits.ofAmperesPerPhase(25, 230, 3)).uncontrolledWatts(3000).participant(car);
        for (int phase = 1; phase <= 3; phase++) {
            // 1000 W of other load and a third of the car
            builder.uncontrolledPhaseWatts(phase, 4680).measuredPhase(phase);
        }

        ElectricalLimitFloor.Result result = floor.apply(builder.build(),
                List.of(Decision.of("ev", ControlAction.amperes(32), TEST_ALGORITHM, 1)));

        // 4750 W is free on every phase next to the other load, 20 A
        assertThat(result.admitted(), hasSize(1));
        assertThat(result.admitted().get(0).decision().action(), is(ControlAction.amperes(20)));
    }

    @Test
    public void aCommandStillInFlightIsBooked() {
        EnergyConsumer boiler = simple("boiler", 2, 3000);
        ParticipantState commanded = ParticipantState.of(wallbox("ev", 1, 6, 32)).withPhases(Set.of(1, 2, 3))
                .withReportedState("0 A").withPendingCommand(ControlAction.amperes(16));
        EnergyContext context = context(EnergyLevel.NORMAL).limits(ElectricalLimits.ofWatts(13000)).uncontrolledWatts(0)
                .participant(commanded).participant(ParticipantState.of(boiler)).build();

        ElectricalLimitFloor.Result result = floor.apply(context,
                List.of(Decision.of("boiler", ControlAction.on(), TEST_ALGORITHM, 2)));

        assertThat(result.admitted(), is(empty()));
    }

    @Test
    public void aReductionThatWillNotBeSentFreesNoHeadroom() {
        EnergyConsumer boiler = simple("boiler", 2, 3000);
        ParticipantState commanded = ParticipantState.of(wallbox("ev", 1, 6, 32)).withPhases(Set.of(1, 2, 3))
                .withReportedState("0 A").withPendingCommand(ControlAction.amperes(16));
        EnergyContext context = context(EnergyLevel.NORMAL).limits(ElectricalLimits.ofWatts(9000)).uncontrolledWatts(0)
                .participant(commanded).participant(ParticipantState.of(boiler)).build();
        List<Decision> decisions = List.of(Decision.of("ev", ControlAction.amperes(6), TEST_ALGORITHM, 1),
                Decision.of("boiler", ControlAction.on(), TEST_ALGORITHM, 2));

        assertThat(floor.apply(context, decisions).admitted(), hasSize(2));

        ElectricalLimitFloor.Result shadowed = floor.apply(context, decisions,
                (decision, replaced) -> !"ev".equals(decision.participantId()));
        assertThat(shadowed.rejected(), hasSize(1));
        assertThat(shadowed.rejected().get(0).decision().participantId(), is("boiler"));
    }
}
