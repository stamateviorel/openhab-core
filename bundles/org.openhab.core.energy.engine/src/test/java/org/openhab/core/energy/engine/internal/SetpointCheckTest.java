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

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.openhab.core.energy.ChargeMode;
import org.openhab.core.energy.ControlAction;
import org.openhab.core.energy.ControllableProfile;
import org.openhab.core.energy.EnergyConsumer;
import org.openhab.core.energy.EnergyLevel;
import org.openhab.core.energy.EnergyProvider;
import org.openhab.core.energy.ModeControllableProfile;
import org.openhab.core.energy.ProviderRole;
import org.openhab.core.energy.engine.Decision;
import org.openhab.core.energy.engine.EnergyContext;
import org.openhab.core.energy.engine.ParticipantState;
import org.openhab.core.energy.engine.support.PowerEstimator;
import org.openhab.core.energy.surplus.internal.ControllableSurplusAlgorithm;
import org.openhab.core.energy.surplus.internal.DefaultSurplusAlgorithm;
import org.openhab.core.energy.surplus.internal.SurplusAllocation;
import org.openhab.core.library.types.QuantityType;
import org.openhab.core.library.unit.MetricPrefix;
import org.openhab.core.library.unit.Units;

/**
 * The check of a setpoint against what its participant declares.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class SetpointCheckTest {

    private static final String SCRIPT = "script";

    private final SetpointCheck check = new SetpointCheck(new PowerEstimator(230), 1, 100);

    private final ParticipantState wallbox = ParticipantState.of(wallbox("wallbox", 1, 6, 32)).withPhases(Set.of(1));
    private final ParticipantState heater = ParticipantState
            .of(EnergyConsumer.of("heater", "Heater_Power", ControllableProfile.watts(500, 3000), 2));
    private final ParticipantState battery = ParticipantState.of(EnergyProvider.controllable("battery", "Battery_Power",
            ProviderRole.BATTERY, "Battery_Setpoint", -3000, 3000, null));

    private static Decision proposal(String participant, ControlAction action) {
        return Decision.of(participant, action, SCRIPT, 5, "its own idea");
    }

    private SetpointCheck.Outcome checked(ParticipantState state, ControlAction action) {
        return check.check(proposal(state.id(), action), state);
    }

    @Test
    public void aSetpointInsideTheDeclaredRangeIsReturnedAsItCame() {
        Decision inside = proposal("wallbox", ControlAction.amperes(16));

        SetpointCheck.Outcome outcome = check.check(inside, wallbox);

        assertThat(outcome.refusal(), is(nullValue()));
        assertThat(outcome.decision(), is(sameInstance(inside)));
    }

    @Test
    public void aSetpointAboveTheDeclaredMaximumIsClampedToIt() {
        SetpointCheck.Outcome outcome = checked(wallbox, ControlAction.amperes(63));

        assertThat(outcome.refusal(), is(nullValue()));
        assertThat(outcome.decision().action(), is(ControlAction.amperes(32)));
        assertThat(outcome.decision().reason(), containsString("its own idea"));
        assertThat(outcome.decision().reason(), containsString("above the declared maximum"));
    }

    @Test
    public void aSetpointBelowTheMinimumStopsAConsumerThatStopsThere() {
        SetpointCheck.Outcome outcome = checked(wallbox, ControlAction.amperes(3));

        assertThat(outcome.refusal(), is(nullValue()));
        assertThat(outcome.decision().action(), is(ControlAction.stop()));
        assertThat(outcome.decision().reason(), containsString("below the declared minimum"));
        assertThat(checked(heater, ControlAction.watts(200)).decision().action(), is(ControlAction.stop()));
    }

    @Test
    public void aSetpointBelowTheMinimumIsRaisedToItForAConsumerThatIsHeldThere() {
        ParticipantState holding = ParticipantState.of(holdingWallbox("wallbox", 1, 6, 32)).withPhases(Set.of(1));

        SetpointCheck.Outcome outcome = checked(holding, ControlAction.amperes(3));

        assertThat(outcome.decision().action(), is(ControlAction.amperes(6)));
        assertThat(outcome.decision().reason(), containsString("below the declared minimum"));
        // the mode the user chose decides before the declaration does
        assertThat(checked(wallbox.withChargeMode(ChargeMode.MINSURPLUS), ControlAction.amperes(3)).decision().action(),
                is(ControlAction.amperes(6)));
        assertThat(checked(holding.withChargeMode(ChargeMode.SURPLUS), ControlAction.amperes(3)).decision().action(),
                is(ControlAction.stop()));
    }

    @Test
    public void zeroPassesBecauseItStopsTheConsumer() {
        Decision zero = proposal("wallbox", ControlAction.amperes(0));

        assertThat(check.check(zero, wallbox).decision(), is(sameInstance(zero)));
    }

    @Test
    public void aNegativeSetpointForAConsumerIsRefused() {
        SetpointCheck.Outcome outcome = checked(wallbox, ControlAction.amperes(-16));

        assertThat(outcome.refusal(), containsString("negative"));
    }

    @Test
    public void aPowerForACurrentSteeredConsumerIsBroughtToAmperes() {
        SetpointCheck.Outcome outcome = checked(wallbox, ControlAction.watts(3680));

        assertThat(outcome.refusal(), is(nullValue()));
        assertThat(outcome.decision().action(), is(ControlAction.amperes(16)));
        assertThat(outcome.decision().reason(), containsString("given as 3680"));
    }

    @Test
    public void aConvertedSetpointIsClampedAsWell() {
        assertThat(checked(wallbox, ControlAction.watts(20000)).decision().action(), is(ControlAction.amperes(32)));
        assertThat(checked(wallbox, ControlAction.watts(100)).decision().action(), is(ControlAction.stop()));
    }

    @Test
    public void aCurrentForAPowerSteeredConsumerIsBroughtToWatts() {
        SetpointCheck.Outcome outcome = checked(heater, ControlAction.amperes(10));

        assertThat(outcome.decision().action(), is(ControlAction.watts(2300)));
    }

    @Test
    public void aSetpointInAnotherUnitOfTheSameDimensionIsCompared() {
        Decision kilowatts = proposal("heater",
                new ControlAction.SetPower(new QuantityType<>(2, MetricPrefix.KILO(Units.WATT))));

        assertThat(check.check(kilowatts, heater).decision(), is(sameInstance(kilowatts)));
        assertThat(check
                .check(proposal("heater",
                        new ControlAction.SetPower(new QuantityType<>(20, MetricPrefix.KILO(Units.WATT)))), heater)
                .decision().action(), is(ControlAction.watts(3000)));
    }

    @Test
    public void aSetpointForAParticipantThatTakesNoneIsRefused() {
        ParticipantState boiler = ParticipantState.of(simple("boiler", 1, 2000));
        ParticipantState heatPump = ParticipantState.of(EnergyConsumer.of("heatpump", "HeatPump_Mode",
                ModeControllableProfile.of("blocked", "normal", "encouraged", "forced"), 1));
        ParticipantState grid = ParticipantState.of(EnergyProvider.of("grid", "Grid_Power", ProviderRole.GRID));

        assertThat(checked(boiler, ControlAction.watts(1000)).refusal(), containsString("takes no"));
        assertThat(checked(heatPump, ControlAction.amperes(10)).refusal(), containsString("takes no"));
        assertThat(checked(grid, ControlAction.watts(1000)).refusal(), containsString("takes no"));
    }

    @Test
    public void anActionThatIsNoSetpointIsNotLookedAt() {
        ParticipantState boiler = ParticipantState.of(simple("boiler", 1, 2000));
        Decision on = proposal("boiler", ControlAction.on());
        Decision stop = proposal("wallbox", ControlAction.stop());

        assertThat(check.check(on, boiler).decision(), is(sameInstance(on)));
        assertThat(check.check(stop, wallbox).decision(), is(sameInstance(stop)));
    }

    @Test
    public void aProviderSetpointIsClampedToItsDeclaredRangeOnBothSides() {
        Decision inside = proposal("battery", ControlAction.watts(-2500));

        assertThat(check.check(inside, battery).decision(), is(sameInstance(inside)));
        assertThat(checked(battery, ControlAction.watts(-20000)).decision().action(), is(ControlAction.watts(-3000)));
        assertThat(checked(battery, ControlAction.watts(20000)).decision().action(), is(ControlAction.watts(3000)));
    }

    @Test
    public void aProviderSetpointInAnotherDimensionThanItsRangeIsRefused() {
        assertThat(checked(battery, ControlAction.amperes(10)).refusal(), containsString("cannot be checked"));
    }

    @Test
    public void theNeutralOfAProviderIsBroughtToTheUnitOfItsRange() {
        ParticipantState inAmperes = ParticipantState
                .of(EnergyProvider.of("battery", "Battery_Power", ProviderRole.BATTERY).withControl("Battery_Current",
                        new QuantityType<>(-50, Units.AMPERE), new QuantityType<>(50, Units.AMPERE)));

        SetpointCheck.Outcome outcome = checked(inAmperes, ControlAction.watts(0));

        assertThat(outcome.refusal(), is(nullValue()));
        assertThat(outcome.decision().action(), is(ControlAction.amperes(0)));
        assertThat(checked(battery, ControlAction.amperes(0)).decision().action(), is(ControlAction.watts(0)));
    }

    /**
     * What the surplus algorithms decide for setpoint consumers is inside the declared range already, so the check
     * hands every one of their decisions on as it came.
     */
    @Test
    public void theDecisionsOfTheSurplusAlgorithmsPassUnchanged() {
        EnergyConsumer car = wallbox("car", 1, 6, 32).withPhases(Set.of(1, 2, 3));
        EnergyConsumer second = holdingWallbox("second", 2, 6, 16).withPhases(Set.of(1));
        EnergyConsumer immersion = EnergyConsumer.of("immersion", "Immersion_Power",
                ControllableProfile.watts(500, 3000), 3);
        List<Decision> seen = new ArrayList<>();
        for (ChargeMode mode : ChargeMode.values()) {
            for (String reported : List.of("0 A", "6 A", "16 A", "32 A")) {
                for (double grid = -30000; grid <= 30000; grid += 1250) {
                    SurplusAllocation allocation = SurplusAllocation.withSettings(instantSwitching());
                    ControllableSurplusAlgorithm controllable = new ControllableSurplusAlgorithm(allocation);
                    DefaultSurplusAlgorithm onOff = new DefaultSurplusAlgorithm(allocation);
                    EnergyContext context = context(EnergyLevel.NORMAL).gridWatts(grid)
                            .participant(ParticipantState.of(car).withReportedState(reported).withChargeMode(mode))
                            .participant(ParticipantState.of(second).withReportedState(reported))
                            .participant(ParticipantState.of(immersion).withReportedState("0 W")).build();
                    List<Decision> decisions = new ArrayList<>(controllable.evaluate(context));
                    decisions.addAll(onOff.evaluate(context));
                    for (Decision decision : decisions) {
                        ParticipantState state = context.participant(decision.participantId()).orElseThrow();
                        SetpointCheck.Outcome outcome = check.check(decision, state);
                        assertThat(decision.describe(), outcome.refusal(), is(nullValue()));
                        assertThat(decision.describe(), outcome.decision(), is(sameInstance(decision)));
                        seen.add(decision);
                    }
                }
            }
        }
        assertThat("the sweep produced setpoints to look at",
                seen.stream().filter(decision -> decision.action() instanceof ControlAction.SetCurrent
                        || decision.action() instanceof ControlAction.SetPower).count(),
                is(greaterThan(100L)));
    }
}
