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
package org.openhab.core.energy.battery.internal;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;
import static org.openhab.core.energy.engine.internal.EngineTestFixtures.*;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.openhab.core.energy.ChargeMode;
import org.openhab.core.energy.ControlAction;
import org.openhab.core.energy.ElectricalLimits;
import org.openhab.core.energy.EnergyConsumer;
import org.openhab.core.energy.EnergyLevel;
import org.openhab.core.energy.EnergyProvider;
import org.openhab.core.energy.ProviderRole;
import org.openhab.core.energy.engine.Decision;
import org.openhab.core.energy.engine.DecisionKind;
import org.openhab.core.energy.engine.EnergyContext;
import org.openhab.core.energy.engine.ParticipantState;
import org.openhab.core.energy.engine.internal.PhaseOverloadAlgorithm;
import org.openhab.core.energy.engine.support.BatterySettings;
import org.openhab.core.energy.engine.support.SteeringSettings;

/**
 * The battery's import shaving and the per-phase protection of a car acting in the same cycle: both are electrical
 * limits, and they must address different participants without depending on each other.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class BatteryPhaseInteractionTest {

    private static final EnergyProvider BATTERY = EnergyProvider.controllable("battery", "Battery_Power",
            ProviderRole.BATTERY, "Battery_Setpoint", -4000, 5000, "Battery_SoC");
    private static final Set<Integer> ALL = Set.of(1, 2, 3);

    private static EnergyContext overloadedSite() {
        EnergyConsumer car = wallbox("car", 10, 6, 32).withPhases(ALL).withMeasurement("car_Power");
        ParticipantState charging = ParticipantState.of(car).withReportedState("32.0 A").withPhases(ALL)
                .withMeasuredWatts(32 * 230 * 3);
        EnergyContext.Builder builder = context(EnergyLevel.NORMAL)
                .limits(ElectricalLimits.ofAmperesPerPhase(32, 230, 3)).gridWatts(-21800).batteryWatts(0);
        for (int phase = 1; phase <= 3; phase++) {
            builder.uncontrolledPhaseWatts(phase, 2000).measuredPhase(phase);
        }
        return builder.participant(charging)
                .participant(ParticipantState.of(BATTERY).withMeasuredWatts(0).withStateOfCharge(10)).build();
    }

    private static List<Decision> bothAlgorithms(EnergyContext context) {
        List<Decision> all = new ArrayList<>(
                PhaseOverloadAlgorithm.withSettings(SteeringSettings.defaults()).evaluate(context));
        all.addAll(new BatteryAlgorithm(BatterySettings.defaults()).evaluate(context));
        return all;
    }

    @Test
    public void aPhaseOverloadAndTheBatteryShavingActOnDifferentParticipants() {
        List<Decision> decisions = bothAlgorithms(overloadedSite());

        assertThat(decisions, hasSize(2));
        assertThat(decisions.stream().map(Decision::participantId).toList(), containsInAnyOrder("car", "battery"));
        assertThat(decisions.stream().allMatch(d -> d.kind() == DecisionKind.ELECTRICAL_LIMIT), is(true));
        Decision battery = decisions.stream().filter(d -> d.participantId().equals("battery")).findFirst()
                .orElseThrow();
        assertThat(((ControlAction.SetPower) battery.action()).power().doubleValue(), lessThan(0.0));
    }

    @Test
    public void theDecisionsAreTheSameOnEveryEvaluation() {
        EnergyContext context = overloadedSite();

        assertThat(bothAlgorithms(context), is(bothAlgorithms(context)));
    }

    /** A boiler of 3000 W next to 5000 W of other load, under a budget of 5000 W. */
    private static EnergyContext boilerSite(Instant at, double batteryWatts, double soc) {
        EnergyConsumer boiler = simple("boiler", 10, 3000).withMeasurement("boiler_Power");
        return EnergyContext.builder(at, EnergyLevel.NORMAL).limits(ElectricalLimits.ofWatts(5000))
                .gridWatts(-8000 - batteryWatts).batteryWatts(batteryWatts).uncontrolledWatts(5000)
                .participant(ParticipantState.of(boiler).withReportedState("ON").withMeasuredWatts(3000))
                .participant(ParticipantState.of(BATTERY).withMeasuredWatts(batteryWatts).withStateOfCharge(soc))
                .build();
    }

    @Test
    public void noLoadIsSwitchedOffForAnImportTheBatteryCovers() {
        PhaseOverloadAlgorithm overload = PhaseOverloadAlgorithm.withSettings(SteeringSettings.defaults());
        EnergyContext first = boilerSite(T0, 0, 60);

        List<Decision> discharge = new BatteryAlgorithm(BatterySettings.defaults()).evaluate(first);

        assertThat(discharge, hasSize(1));
        double setpoint = ((ControlAction.SetPower) discharge.get(0).action()).power().doubleValue();
        assertThat(overload.evaluate(first), is(empty()));
        assertThat(overload.evaluate(boilerSite(T0.plusSeconds(60), setpoint, 60)), is(empty()));
    }

    @Test
    public void aLoadIsSwitchedOffForTheImportAnEmptyBatteryLeaves() {
        PhaseOverloadAlgorithm overload = PhaseOverloadAlgorithm.withSettings(SteeringSettings.defaults());

        assertThat(overload.evaluate(boilerSite(T0, 0, 0)), is(empty()));

        List<Decision> decisions = overload.evaluate(boilerSite(T0.plusSeconds(60), 0, 0));
        assertThat(decisions, hasSize(1));
        assertThat(decisions.get(0).participantId(), is("boiler"));
        assertThat(decisions.get(0).action(), is(ControlAction.off()));
    }

    @Test
    public void aChargeModeNeverAppliesToABattery() {
        ParticipantState battery = ParticipantState.of(BATTERY);

        assertThat(battery.chargeMode(), is(ChargeMode.AUTO));
    }
}
