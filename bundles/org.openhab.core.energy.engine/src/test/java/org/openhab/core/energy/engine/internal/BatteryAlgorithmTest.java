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

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.openhab.core.energy.ControlAction;
import org.openhab.core.energy.EnergyConsumer;
import org.openhab.core.energy.EnergyLevel;
import org.openhab.core.energy.EnergyProvider;
import org.openhab.core.energy.ProviderRole;
import org.openhab.core.energy.engine.Decision;
import org.openhab.core.energy.engine.DecisionKind;
import org.openhab.core.energy.engine.EnergyContext;
import org.openhab.core.energy.engine.ParticipantState;
import org.openhab.core.energy.forecast.ForecastRole;
import org.openhab.core.energy.forecast.ForecastSeries;
import org.openhab.core.energy.window.SlotSeries;
import org.openhab.core.library.unit.Units;

/**
 * Self-consumption and the charge window of a home battery.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class BatteryAlgorithmTest {

    private static final EnergyProvider BATTERY = EnergyProvider.controllable("battery", "Battery_Power",
            ProviderRole.BATTERY, "Battery_Setpoint", -4000, 5000, "Battery_SoC");

    private BatteryAlgorithm algorithm = new BatteryAlgorithm(BatterySettings.defaults());

    private static EnergyContext.Builder site(double gridWatts, double batteryWatts, double soc) {
        return context(EnergyLevel.NORMAL).gridWatts(gridWatts).batteryWatts(batteryWatts)
                .participant(ParticipantState.of(BATTERY).withMeasuredWatts(batteryWatts).withStateOfCharge(soc));
    }

    private List<Decision> run(EnergyContext.Builder builder) {
        return algorithm.evaluate(builder.build());
    }

    private static double setpoint(Decision decision) {
        return ((ControlAction.SetPower) decision.action()).power().doubleValue();
    }

    @Test
    public void exportedSolarSurplusIsAbsorbedByTheBattery() {
        List<Decision> decisions = run(site(1800, 1000, 50));

        assertThat(decisions, hasSize(1));
        assertThat(setpoint(decisions.get(0)), is(2800.0));
        assertThat(decisions.get(0).participantId(), is("battery"));
        assertThat(decisions.get(0).kind(), is(DecisionKind.OPTIMIZATION));
    }

    @Test
    public void importedLoadIsCoveredByDischarging() {
        assertThat(setpoint(run(site(-1500, 0, 50)).get(0)), is(-1500.0));
        assertThat(setpoint(run(site(-1500, -500, 50)).get(0)), is(-2000.0));
    }

    @Test
    public void aBalancedSiteKeepsTheBatteryWhereItIs() {
        assertThat(setpoint(run(site(0, -700, 50)).get(0)), is(-700.0));
        assertThat(setpoint(run(site(0, 900, 50)).get(0)), is(900.0));
    }

    @Test
    public void theBatteryNeverExportsMoreThanTheHouseUses() {
        // discharging 2 kW while 600 W flows to the grid: back off by exactly that much
        assertThat(setpoint(run(site(600, -2000, 50)).get(0)), is(-1400.0));
        // a battery that discharges while the site exports would turn the discharge into a charge only by overshooting
        assertThat(setpoint(run(site(2500, -2000, 50)).get(0)), is(500.0));
    }

    @Test
    public void theSetpointStaysInsideWhatTheBatteryAccepts() {
        assertThat(setpoint(run(site(9000, 0, 50)).get(0)), is(5000.0));
        assertThat(setpoint(run(site(-9000, 0, 50)).get(0)), is(-4000.0));
    }

    @Test
    public void atTheReserveTheBatteryIsNotDischargedButStillCharged() {
        List<Decision> empty = run(site(-1500, 0, 10));

        assertThat(setpoint(empty.get(0)), is(0.0));
        assertThat(empty.get(0).kind(), is(DecisionKind.DEVICE_PROTECTION));
        assertThat(empty.get(0).reason(), containsString("reserve"));
        assertThat(setpoint(run(site(1500, 0, 10)).get(0)), is(1500.0));
    }

    @Test
    public void theReserveItemMovesTheReserve() {
        assertThat(setpoint(run(site(-1500, 0, 55).batteryReservePercent(60)).get(0)), is(0.0));
        assertThat(setpoint(run(site(-1500, 0, 65).batteryReservePercent(60)).get(0)), is(-1500.0));
        // without a reading the fixed reserve of 10 % stands
        assertThat(setpoint(run(site(-1500, 0, 55)).get(0)), is(-1500.0));
    }

    @Test
    public void aFullBatteryStopsChargingAtTheUpperLimit() {
        algorithm = new BatteryAlgorithm(BatterySettings.fromProperties(Map.of("batteryMaxSoc", "90")));

        List<Decision> full = run(site(3000, 0, 90));

        assertThat(setpoint(full.get(0)), is(0.0));
        assertThat(full.get(0).reason(), containsString("upper limit"));
        assertThat(setpoint(run(site(3000, 0, 89)).get(0)), is(3000.0));
    }

    @Test
    public void aBatteryWithoutAControlItemOrAReadingIsLeftAlone() {
        EnergyProvider readOnly = EnergyProvider.of("ro", "RO_Power", ProviderRole.BATTERY);

        List<Decision> decisions = algorithm.evaluate(context(EnergyLevel.NORMAL).gridWatts(1000)
                .participant(ParticipantState.of(readOnly).withMeasuredWatts(0))
                .participant(ParticipantState.of(BATTERY)).build());

        assertThat(decisions, is(empty()));
    }

    @Test
    public void withoutAGridReadingOrWithStaleMeasurementsNothingIsDecided() {
        assertThat(algorithm.evaluate(context(EnergyLevel.NORMAL).batteryWatts(0)
                .participant(ParticipantState.of(BATTERY).withMeasuredWatts(0)).build()), is(empty()));
        assertThat(algorithm.evaluate(site(1000, 0, 50).measurementsStale(true).build()), is(empty()));
    }

    @Test
    public void onlyBatteriesAreSteered() {
        EnergyConsumer boiler = simple("boiler", 50, 2000);

        assertThat(algorithm.evaluate(site(1000, 0, 50).participant(ParticipantState.of(boiler)).build()), hasSize(1));
    }

    @Test
    public void theDecisionCarriesTheBatterysDeclaredPriority() {
        EnergyProvider ranked = BATTERY.withPriority(20);

        List<Decision> decisions = algorithm.evaluate(context(EnergyLevel.NORMAL).gridWatts(500).batteryWatts(0)
                .participant(ParticipantState.of(ranked).withMeasuredWatts(0).withStateOfCharge(50)).build());

        assertThat(decisions.get(0).priority(), is(20));
    }

    private static SlotSeries day() {
        double[] values = new double[24];
        java.util.Arrays.fill(values, 0.20);
        java.util.Arrays.fill(values, 0, 6, 0.05);
        java.util.Arrays.fill(values, 6, 12, 0.40);
        return SlotSeries.hourly(T0, values);
    }

    private BatteryAlgorithm priceAware(String... keyValues) {
        Map<String, Object> properties = new HashMap<>();
        properties.put("batteryStrategy", "price-aware");
        properties.put("batteryCapacity", "10");
        for (int i = 0; i < keyValues.length; i += 2) {
            properties.put(keyValues[i], keyValues[i + 1]);
        }
        BatteryAlgorithm priced = new BatteryAlgorithm(BatterySettings.fromProperties(properties));
        priced.setSeriesSources(() -> Optional.of(day()), Optional::empty);
        return priced;
    }

    @Test
    public void priceAwareChargesFromTheGridInACheapHourThatSunWillNotFill() {
        List<Decision> decisions = priceAware().evaluate(site(-1000, 0, 20).build());

        assertThat(setpoint(decisions.get(0)), is(5000.0));
        assertThat(decisions.get(0).reason(), containsString("grid charging"));
    }

    @Test
    public void priceAwareHoldsTheChargeButStillTakesSolar() {
        BatteryAlgorithm held = priceAware("batteryCapacity", "100");

        assertThat(setpoint(held.evaluate(site(-1500, 0, 50).build()).get(0)), is(5000.0));
        BatteryAlgorithm holding = priceAware();
        assertThat(setpoint(holding.evaluate(site(-1500, 0, 99).build()).get(0)), is(0.0));
        assertThat(holding.evaluate(site(-1500, 0, 99).build()).get(0).reason(), containsString("holding"));
        assertThat(setpoint(holding.evaluate(site(1500, 0, 99).build()).get(0)), is(1500.0));
    }

    @Test
    public void selfConsumptionNeverChargesFromTheGridWhateverThePrices() {
        algorithm.setSeriesSources(() -> Optional.of(day()), Optional::empty);

        assertThat(setpoint(run(site(-1000, 0, 20)).get(0)), is(-1000.0));
        assertThat(setpoint(run(site(-1000, 0, 99)).get(0)), is(-1000.0));
    }

    @Test
    public void priceAwareWithoutPricesIsSelfConsumption() {
        BatteryAlgorithm noPrices = new BatteryAlgorithm(
                BatterySettings.fromProperties(Map.of("batteryStrategy", "price-aware", "batteryCapacity", "10")));

        assertThat(setpoint(noPrices.evaluate(site(-1000, 0, 20).build()).get(0)), is(-1000.0));
    }

    @Test
    public void priceAwareNeedsAStateOfCharge() {
        BatteryAlgorithm priced = priceAware();
        EnergyProvider noSoc = EnergyProvider.controllable("battery", "Battery_Power", ProviderRole.BATTERY,
                "Battery_Setpoint", -4000, 5000, null);

        List<Decision> decisions = priced.evaluate(context(EnergyLevel.NORMAL).gridWatts(-1000).batteryWatts(0)
                .participant(ParticipantState.of(noSoc).withMeasuredWatts(0)).build());

        assertThat(setpoint(decisions.get(0)), is(-1000.0));
    }

    @Test
    public void gridChargingStopsAtTheUpperLimit() {
        BatteryAlgorithm capped = priceAware("batteryMaxSoc", "30");

        assertThat(setpoint(capped.evaluate(site(-1000, 0, 30).build()).get(0)), is(0.0));
    }

    @Test
    public void theForecastSolarEnergyReducesGridCharging() {
        BatteryAlgorithm sunny = priceAware();
        // 4 kW for the six hours before the dear ones: 24 kWh, half of it for the battery, fills the 8 kWh it lacks
        sunny.setSeriesSources(() -> Optional.of(day()),
                () -> Optional.of(ForecastSeries.of(ForecastRole.SOLAR_PRODUCTION, "test", Units.WATT, T0,
                        SlotSeries.hourly(T0, 4000, 4000, 4000, 4000, 4000, 4000, 0, 0, 0, 0, 0, 0))));

        List<Decision> decisions = sunny.evaluate(site(-1000, 0, 20).build());

        assertThat(setpoint(decisions.get(0)), is(0.0));
        assertThat(decisions.get(0).reason(), containsString("holding"));
    }
}
