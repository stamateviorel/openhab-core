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
import static org.openhab.core.energy.engine.internal.EngineTestFixtures.T0;

import java.time.Duration;
import java.util.Arrays;
import java.util.Map;
import java.util.function.ToDoubleBiFunction;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.junit.jupiter.api.Test;
import org.openhab.core.energy.window.SlotSeries;

/**
 * When the price plane holds a battery and when it charges it from the grid.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class BatteryPriceStrategyTest {

    /** Six cheap hours, six expensive hours, twelve ordinary ones, starting at {@link EngineTestFixtures#T0}. */
    private static final SlotSeries DAY = day(0.05);

    private static final double FOUR_KILOWATT = 4000;

    private static SlotSeries day(double firstHour) {
        double[] values = new double[24];
        Arrays.fill(values, 0.20);
        Arrays.fill(values, 0, 6, 0.05);
        values[0] = firstHour;
        Arrays.fill(values, 6, 12, 0.40);
        return SlotSeries.hourly(T0, values);
    }

    private static BatteryPriceStrategy strategy(String... keyValues) {
        java.util.Map<String, Object> properties = new java.util.HashMap<>();
        properties.put("batteryStrategy", "price-aware");
        properties.put("batteryCapacity", "10");
        for (int i = 0; i < keyValues.length; i += 2) {
            properties.put(keyValues[i], keyValues[i + 1]);
        }
        return new BatteryPriceStrategy(BatterySettings.fromProperties(properties));
    }

    private static BatteryPriceStrategy.Request ask(BatteryPriceStrategy strategy, SlotSeries prices,
            @Nullable ToDoubleBiFunction<java.time.Instant, java.time.Instant> solar, @Nullable Double soc) {
        return strategy.request(T0, prices, solar, soc, FOUR_KILOWATT);
    }

    @Test
    public void aCheapHourBeforeAnExpensiveOneChargesWhatTheSunWillNotFill() {
        BatteryPriceStrategy.Request request = ask(strategy(), DAY, null, 20.0);

        assertThat(request.kind(), is(BatteryPriceStrategy.Kind.CHARGE));
        assertThat(request.reason(), containsString("grid charging 8.000 kWh"));
    }

    @Test
    public void theForecastSolarEnergyIsTakenOffWhatTheGridHasToDeliver() {
        // 20 kWh forecast, half of it assumed to reach the battery, covers the 8 kWh the battery lacks
        assertThat(ask(strategy(), DAY, (from, to) -> 20.0, 20.0).kind(), is(BatteryPriceStrategy.Kind.HOLD));
        // 10 kWh forecast leaves 3 kWh for the grid
        BatteryPriceStrategy.Request partly = ask(strategy(), DAY, (from, to) -> 10.0, 20.0);
        assertThat(partly.kind(), is(BatteryPriceStrategy.Kind.CHARGE));
        assertThat(partly.reason(), containsString("grid charging 3.000 kWh"));
    }

    @Test
    public void aBatteryThatIsNearlyFullIsHeldNotCharged() {
        assertThat(ask(strategy(), DAY, null, 99.0).kind(), is(BatteryPriceStrategy.Kind.HOLD));
    }

    @Test
    public void theUpperLimitCapsWhatIsCharged() {
        BatteryPriceStrategy.Request request = ask(strategy("batteryMaxSoc", "60"), DAY, null, 20.0);

        assertThat(request.reason(), containsString("grid charging 4.000 kWh"));
    }

    @Test
    public void onlyTheCheapestOfTheCheapHoursChargeFromTheGrid() {
        // 8 kWh at 4 kW is two hours, and the first hour is dearer than the next five
        BatteryPriceStrategy.Request request = ask(strategy(), day(0.06), null, 20.0);

        assertThat(request.kind(), is(BatteryPriceStrategy.Kind.HOLD));
    }

    @Test
    public void withoutACapacityTheBatteryIsHeldAndNeverChargedFromTheGrid() {
        BatteryPriceStrategy withoutCapacity = new BatteryPriceStrategy(
                BatterySettings.fromProperties(Map.of("batteryStrategy", "price-aware")));

        assertThat(ask(withoutCapacity, DAY, null, 20.0).kind(), is(BatteryPriceStrategy.Kind.HOLD));
    }

    @Test
    public void aBatteryWithoutAChargePowerIsNotCharged() {
        assertThat(strategy().request(T0, DAY, null, 20.0, 0).kind(), is(BatteryPriceStrategy.Kind.HOLD));
    }

    @Test
    public void withoutAStateOfChargeItIsOnlyHeld() {
        assertThat(ask(strategy(), DAY, null, null).kind(), is(BatteryPriceStrategy.Kind.HOLD));
    }

    @Test
    public void anExpensiveHourAsksForNothing() {
        BatteryPriceStrategy.Request request = strategy().request(T0.plus(Duration.ofHours(7)), DAY, null, 20.0,
                FOUR_KILOWATT);

        assertThat(request.kind(), is(BatteryPriceStrategy.Kind.NONE));
    }

    @Test
    public void anOrdinaryHourAsksForNothing() {
        assertThat(strategy().request(T0.plus(Duration.ofHours(13)), DAY, null, 20.0, FOUR_KILOWATT).kind(),
                is(BatteryPriceStrategy.Kind.NONE));
    }

    @Test
    public void flatPricesAskForNothing() {
        double[] flat = new double[24];
        Arrays.fill(flat, 0.2);

        assertThat(ask(strategy(), SlotSeries.hourly(T0, flat), null, 20.0).kind(), is(BatteryPriceStrategy.Kind.NONE));
    }

    @Test
    public void aSpreadSmallerThanTheLossesAsksForNothing() {
        // the dear hours cost 0.40, a cheap hour 0.05 / 0.85, so a required spread of 0.5 is never met
        assertThat(ask(strategy("batteryMinSpread", "0.5"), DAY, null, 20.0).kind(),
                is(BatteryPriceStrategy.Kind.NONE));
    }

    @Test
    public void noExpensiveHourAheadAsksForNothing() {
        // the dear hours are behind the cheap ones that are left to look at
        double[] values = new double[24];
        Arrays.fill(values, 0.2);
        Arrays.fill(values, 0, 3, 0.05);

        // 25 % of 24 hours is six hours, so the expensive limit equals the ordinary price and the cheap hours
        // come first only if the expensive ones exist at all: here they do not
        assertThat(ask(strategy("batteryExpensivePercent", "0"), SlotSeries.hourly(T0, values), null, 20.0).kind(),
                is(BatteryPriceStrategy.Kind.NONE));
    }

    @Test
    public void aSeriesTooShortToTellCheapFromDearAsksForNothing() {
        assertThat(ask(strategy(), SlotSeries.hourly(T0, 0.05), null, 20.0).kind(), is(BatteryPriceStrategy.Kind.NONE));
    }

    @Test
    public void aGapOverNowAsksForNothing() {
        assertThat(strategy().request(T0.minus(Duration.ofHours(1)).minusSeconds(1), SlotSeries.hourly(T0, 0.05, 0.4),
                null, 20.0, FOUR_KILOWATT).kind(), is(BatteryPriceStrategy.Kind.NONE));
    }

    @Test
    public void onlyTheConfiguredHorizonIsLookedAt() {
        // the expensive hours start after 6 h; a 4 h horizon does not see them
        assertThat(ask(strategy("batteryPlanHorizon", "4"), DAY, null, 20.0).kind(),
                is(BatteryPriceStrategy.Kind.NONE));
    }
}
