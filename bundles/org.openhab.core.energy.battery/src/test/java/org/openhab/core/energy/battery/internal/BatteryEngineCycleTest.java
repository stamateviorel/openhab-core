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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.openhab.core.energy.engine.internal.EngineTestFixtures.*;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.concurrent.ScheduledExecutorService;
import java.util.function.DoubleUnaryOperator;
import java.util.function.IntToDoubleFunction;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.openhab.core.energy.ControlAction;
import org.openhab.core.energy.EnergyProvider;
import org.openhab.core.energy.ProviderRole;
import org.openhab.core.energy.engine.Decision;
import org.openhab.core.energy.engine.internal.EnergyEngine;
import org.openhab.core.energy.engine.internal.OverrideAlgorithm;
import org.openhab.core.energy.engine.support.BatterySettings;
import org.openhab.core.energy.engine.support.ImportAllowance;
import org.openhab.core.energy.window.SlotSeries;
import org.openhab.core.library.types.DecimalType;
import org.openhab.core.library.types.QuantityType;
import org.openhab.core.library.unit.Units;

/**
 * A battery steered through a whole engine cycle: the site's budget still bounds what it is told to charge.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class BatteryEngineCycleTest {

    private final MutableClock clock = new MutableClock(T0);
    private final MapItemStateReader reader = new MapItemStateReader();
    private final RecordingSink sink = new RecordingSink();
    private final ScheduledExecutorService scheduler = mock(ScheduledExecutorService.class);

    private final EnergyProvider grid = EnergyProvider.of("grid", "Grid_Power", ProviderRole.GRID);
    private final EnergyProvider battery = EnergyProvider.controllable("battery", "Battery_Power", ProviderRole.BATTERY,
            "Battery_Setpoint", -5000, 5000, "Battery_SoC");

    private List<Decision> cycle(Map<String, Object> configuration, double gridWatts) {
        reader.putWatts("Grid_Power", gridWatts).putWatts("Battery_Power", 0).put("Battery_SoC", new DecimalType(20))
                .put("Battery_Setpoint", new QuantityType<>(0, Units.WATT));
        EnergyEngine engine = EnergyEngine.create(scheduler, clock, reader, withRecordingSink(configuration));
        engine.setParticipantSnapshotSource(new FixedParticipants(grid, battery));
        engine.addActuationSink(sink);
        BatteryAlgorithm algorithm = new BatteryAlgorithm(
                BatterySettings.fromProperties(Map.of("batteryStrategy", "price-aware", "batteryCapacity", "10")));
        double[] values = new double[24];
        Arrays.fill(values, 0.2);
        values[0] = 0.05;
        Arrays.fill(values, 6, 12, 0.4);
        algorithm.setSeriesSources(() -> Optional.of(SlotSeries.hourly(T0, values)), Optional::empty);
        algorithm.setLearning(BatteryTestFixtures.flatHouseLoad(4000), java.time.ZoneOffset.UTC);
        engine.registerAlgorithm(algorithm);
        engine.runCycleNow();
        return sink.dispatched();
    }

    /** A site whose setpoint Item and battery follow what is sent, run in cycles of fifteen seconds. */
    private final class Site {

        private final MutableClock time = new MutableClock(T0);
        private final EnergyEngine engine;
        private final OverrideAlgorithm overrides = new OverrideAlgorithm();
        private final BatteryAlgorithm algorithm;
        private final double soc;
        /** What the setpoint Item and the battery make of a command. */
        private DoubleUnaryOperator device = DoubleUnaryOperator.identity();
        private double setpoint;
        private int cyclesOverBudget;

        Site(Map<String, Object> configuration, Map<String, Object> batterySettings, double soc) {
            this.soc = soc;
            engine = EnergyEngine.create(scheduler, time, reader, withRecordingSink(configuration));
            engine.setParticipantSnapshotSource(new FixedParticipants(grid, battery));
            engine.addActuationSink(sink);
            algorithm = new BatteryAlgorithm(BatterySettings.fromProperties(batterySettings));
            double[] values = new double[24];
            Arrays.fill(values, 0.2);
            values[0] = 0.05;
            Arrays.fill(values, 6, 12, 0.4);
            algorithm.setSeriesSources(() -> Optional.of(SlotSeries.hourly(T0, values)), Optional::empty);
            algorithm.setLearning(BatteryTestFixtures.flatHouseLoad(4000), java.time.ZoneOffset.UTC);
            algorithm.setEnergyOverrides(overrides);
            engine.addAlgorithm(algorithm);
            engine.addAlgorithm(overrides);
        }

        void force(double watts) {
            overrides.override("battery", ControlAction.watts(watts), Duration.ofHours(12), "a cheap hour");
        }

        /** Runs the given minutes and returns the new setpoints the Item got, in order. */
        List<Double> run(int minutes, IntToDoubleFunction houseLoadOfCycle) {
            List<Double> changes = new ArrayList<>();
            for (int cycle = 0; cycle < minutes * 4; cycle++) {
                time.advance(Duration.ofSeconds(15));
                reader.putWatts("Grid_Power", -houseLoadOfCycle.applyAsDouble(cycle) - setpoint)
                        .putWatts("Battery_Power", setpoint).put("Battery_SoC", new DecimalType(soc))
                        .put("Battery_Setpoint", new QuantityType<>(setpoint, Units.WATT));
                int sent = sink.dispatched().size();
                engine.runCycleNow();
                List<Decision> all = sink.dispatched();
                double commanded = all.size() > sent && all.getLast().action() instanceof ControlAction.SetPower power
                        ? device.applyAsDouble(power.power().doubleValue())
                        : setpoint;
                if (commanded != setpoint) {
                    setpoint = commanded;
                    changes.add(commanded);
                }
                if (houseLoadOfCycle.applyAsDouble(cycle) + setpoint > BUDGET) {
                    cyclesOverBudget++;
                }
            }
            return changes;
        }
    }

    private static final double BUDGET = 36570;

    private static final Map<String, Object> RESERVE = Map.of("batteryReserveSoc", 40, "batterySetpointStep", 500,
            "batterySetpointInterval", 300);

    @Test
    public void anOverrideOfABatteryAtItsReserveIsNotBroken() {
        for (double forced : new double[] { 3000, -2000 }) {
            Site site = new Site(Map.of("shadow", false, "budget", 36570), RESERVE, 35);
            site.run(10, cycle -> 1000);
            site.force(forced);

            assertThat(site.run(30, cycle -> 1000), contains(forced));
        }
    }

    @Test
    public void theSetpointOfAnEndedOverrideIsTakenBack() {
        Site site = new Site(Map.of("shadow", false, "budget", 36570), RESERVE, 35);
        site.run(10, cycle -> 1000);
        site.force(3000);
        site.run(10, cycle -> 1000);
        site.overrides.release("battery");

        assertThat(site.run(10, cycle -> 1000), contains(0.0));
    }

    @Test
    public void anUnchangedPlanTheFuseNeedsStandsAgainstAnOverride() {
        for (double load : new double[] { 38000, 40000 }) {
            Site site = new Site(Map.of("shadow", false, "budget", BUDGET), RESERVE, 38);
            site.force(0);

            assertThat(site.run(30, cycle -> load), contains(Math.max(-5000, 36070 - load)));
            assertThat(site.cyclesOverBudget, is(0));
            // and once the site fits its budget again the override has its way
            assertThat(site.run(10, cycle -> 1000), contains(0.0));
        }
    }

    @Test
    public void aPlanTheFuseNeedsIsNotWrittenInEveryCycle() {
        Site site = new Site(Map.of("shadow", false, "budget", BUDGET), RESERVE, 38);
        site.force(0);
        site.run(30, cycle -> 40000);

        assertThat(writes(), is(1));
    }

    private int writes() {
        return (int) sink.dispatched().stream().filter(decision -> decision.action() instanceof ControlAction.SetPower)
                .count();
    }

    @Test
    public void aSetpointTheDeviceChangesIsWrittenOncePerIntervalAtMost() {
        // clamped a step short, clamped by less than a step, and never followed
        for (DoubleUnaryOperator device : List.<DoubleUnaryOperator> of(watts -> Math.max(-2500, watts),
                watts -> Math.max(-4900, watts), watts -> 0)) {
            for (boolean overridden : new boolean[] { false, true }) {
                Site site = new Site(Map.of("shadow", false, "budget", BUDGET), RESERVE, 38);
                site.device = device;
                if (overridden) {
                    site.force(0);
                }
                int before = writes();
                site.run(30, cycle -> 42000);

                assertThat(writes() - before, is(lessThanOrEqualTo(6)));
            }
        }
    }

    @Test
    public void aSetpointReplacedOnceTheDeviceTookItIsWrittenAgainAtOnce() {
        Site site = new Site(Map.of("shadow", false, "budget", BUDGET), RESERVE, 38);
        site.device = watts -> Math.max(-3500, watts);
        site.run(3, cycle -> 39500);
        assertThat(site.setpoint, is(-3430.0));

        site.setpoint = 0;
        site.run(1, cycle -> 39500);

        assertThat(site.setpoint, is(-3430.0));
        assertThat(site.cyclesOverBudget, is(0));
    }

    @Test
    public void aPlanAnOverrideOutrankedIsSentOnceTheFuseNeedsIt() {
        Site site = new Site(Map.of("shadow", false, "budget", BUDGET), RESERVE, 80);
        site.force(0);
        site.run(2, cycle -> 30000);
        assertThat(site.setpoint, is(0.0));

        site.run(2, cycle -> 40000);

        assertThat(site.setpoint, is(-3930.0));
        assertThat(site.cyclesOverBudget, is(0));
    }

    @Test
    public void aSelfConsumptionTheFuseNeedsStandsAgainstAnOverride() {
        Site site = new Site(Map.of("shadow", false, "budget", BUDGET), RESERVE, 80);
        site.force(0);
        site.run(30, cycle -> 40000);

        assertThat(site.setpoint, is(-3930.0));
        assertThat(site.cyclesOverBudget, is(0));
    }

    @Test
    public void anOverrideNearTheBudgetIsMovedNoMoreThanTheFuseNeeds() {
        Site site = new Site(Map.of("shadow", false, "budget", BUDGET), RESERVE, 80);
        site.force(0);
        site.run(2, cycle -> 30000);

        // the line is at 36070 W
        assertThat(site.run(10, cycle -> cycle % 2 == 0 ? 36200 : 36000),
                everyItem(both(greaterThanOrEqualTo(-130.0)).and(lessThanOrEqualTo(0.0))));
        assertThat(site.cyclesOverBudget, is(0));
    }

    @Test
    public void aChargeAnOverrideAsksForIsTrimmedAndNotTurnedIntoADischarge() {
        Site site = new Site(Map.of("shadow", false, "budget", BUDGET), RESERVE, 80);
        site.run(2, cycle -> -3000);
        site.force(3200);
        site.run(2, cycle -> -3000);

        assertThat(site.run(10, cycle -> 34000), contains(2570.0));
        assertThat(site.cyclesOverBudget, is(0));
    }

    @Test
    public void anOverrideThatDischargesMoreThanTheFuseNeedsStands() {
        Site site = new Site(Map.of("shadow", false, "budget", BUDGET), RESERVE, 38);
        site.run(1, cycle -> 38000);
        site.force(-4000);

        assertThat(site.run(30, cycle -> 38000), contains(-4000.0));
    }

    @Test
    public void anOverrideThatDischargesEnoughStandsWhileTheLoadMoves() {
        Site site = new Site(Map.of("shadow", false, "budget", BUDGET), RESERVE, 38);
        site.run(1, cycle -> 38000);
        site.force(-4000);

        assertThat(site.run(30, cycle -> 38000 - cycle % 2 * 200), contains(-4000.0));
    }

    @Test
    public void anOverrideMadeStrongerThanTheFuseNeedsStands() {
        Site site = new Site(Map.of("shadow", false, "budget", BUDGET), RESERVE, 38);
        site.force(0);
        site.run(5, cycle -> 37000);
        assertThat(site.setpoint, is(-930.0));

        site.force(-2500);
        assertThat(site.run(30, cycle -> 37000 - cycle % 2 * 200), contains(-2500.0));

        // it no longer discharges enough
        site.run(5, cycle -> 40000);
        assertThat(site.setpoint, is(-3930.0));
        assertThat(site.cyclesOverBudget, is(0));
    }

    @Test
    public void whatTheFeeAsksForDoesNotHideWhatTheFuseNeeds() {
        ImportAllowance allowance = mock(ImportAllowance.class);
        when(allowance.allowedImportWatts(any())).thenReturn(OptionalDouble.of(10000));
        Site site = new Site(Map.of("shadow", false, "budget", BUDGET), GRID_CHARGE, 60);
        site.algorithm.setImportAllowance(allowance);
        site.force(-1000);
        site.run(20, cycle -> cycle < 40 ? 37000 : 38500);

        assertThat(site.cyclesOverBudget, is(0));
    }

    @Test
    public void aDischargeTheFuseNeedsDoesNotWaitForTheInterval() {
        Site site = new Site(Map.of("shadow", false, "budget", BUDGET), RESERVE, 80);
        assertThat(site.run(2, cycle -> 200), contains(-200.0));

        site.run(2, cycle -> 38000);

        assertThat(site.setpoint, is(-5000.0));
        assertThat(site.cyclesOverBudget, is(0));
    }

    @Test
    public void aChargeTheFuseDoesNotAcceptDoesNotWaitForTheInterval() {
        Site site = new Site(Map.of("shadow", false, "budget", BUDGET), RESERVE, 80);
        assertThat(site.run(2, cycle -> -3000), contains(3000.0));

        // the site itself stays inside its budget, but not together with the charge
        site.run(2, cycle -> 35570);

        assertThat(site.cyclesOverBudget, is(0));
    }

    private static final Map<String, Object> GRID_CHARGE = Map.of("batteryStrategy", "price-aware", "batteryCapacity",
            "10", "batterySetpointStep", 500, "batterySetpointInterval", 300);

    @Test
    public void aCappedGridChargeDoesNotBreakAnOverrideThatAsksForLess() {
        for (double forced : new double[] { 0, -2000 }) {
            Site site = new Site(Map.of("shadow", false, "budget", 6000), GRID_CHARGE, 20);
            assertThat(site.run(10, cycle -> 4000), hasItem(1500.0));
            site.force(forced);

            // the house load falls by 600 W every six minutes, so there is ever more room to charge with
            assertThat(site.run(30, cycle -> 4000 - 600 * (cycle / 24)), contains(forced));
        }
    }

    @Test
    public void aCapacityAllowanceDoesNotBreakAnOverride() {
        ImportAllowance allowance = mock(ImportAllowance.class);
        when(allowance.allowedImportWatts(any())).thenReturn(OptionalDouble.of(3000));
        for (double forced : new double[] { 0, 2000 }) {
            Site site = new Site(Map.of("shadow", false), GRID_CHARGE, 20);
            site.algorithm.setImportAllowance(allowance);
            assertThat(site.run(10, cycle -> 4000), contains(-1000.0));
            site.force(forced);

            // the import keeps growing, so there is ever more to carry
            assertThat(site.run(30, cycle -> 4000 + 200 * (cycle / 24)), contains(forced));
        }
    }

    @Test
    public void aRunningChargeIsCutBackForTheBudgetAgainstAnOverride() {
        Site site = new Site(Map.of("shadow", false, "budget", 6000), GRID_CHARGE, 20);
        site.run(10, cycle -> 2500);
        site.force(3200);
        site.run(1, cycle -> 2500);

        assertThat(site.run(1, cycle -> 4000).get(0), is(1500.0));
    }

    @Test
    public void gridChargingIsTrimmedToTheHeadroomOfTheSiteBudget() {
        // 4 kW of house load against a 6 kW budget less the 500 W margin leaves 1.5 kW of the 5 kW the price plane
        // asked for
        List<Decision> sent = cycle(Map.of("shadow", false, "budget", 6000), -4000);

        assertThat(sent, hasSize(1));
        assertThat(sent.get(0).action(), is(ControlAction.watts(1500)));
    }

    @Test
    public void withoutABudgetTheBatteryChargesAtItsLargestPower() {
        List<Decision> sent = cycle(Map.of("shadow", false), -4000);

        assertThat(sent.get(0).action(), is(ControlAction.watts(5000)));
    }

    @Test
    public void inShadowModeTheDecisionIsMadeAndNothingIsSent() {
        assertThat(cycle(Map.of("shadow", true), -4000), is(empty()));
    }
}
