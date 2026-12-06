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

import java.time.Duration;
import java.util.Map;
import java.util.OptionalDouble;
import java.util.Set;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.config.core.ConfigParser;

/**
 * What the battery planner is configured to do, read once from the component properties into an immutable value.
 *
 * @param reserveSoc the state of charge in percent below which the engine does not discharge the battery
 * @param reserveItem the Item that holds the reserve in percent and replaces {@code reserveSoc} while it has a
 *            reading, or {@code null}
 * @param maxSoc the state of charge in percent at which the engine stops charging the battery
 * @param priceAware whether the battery is also steered by the price plane: grid charging in the cheapest hours and
 *            holding its charge through cheap hours
 * @param capacityKwh the usable capacity, {@code null} when not configured, in which case it never charges from the
 *            grid
 * @param cheapPercent the share of the horizon's slots, counted from the cheapest, that count as cheap
 * @param expensivePercent the share of the horizon's slots, counted from the dearest, that count as expensive
 * @param minSpread the least price difference per kWh between an expensive slot and a cheap one, after losses, for
 *            the battery to be moved between them
 * @param efficiencyPercent the share of the energy that comes out of the battery again
 * @param solarSharePercent the share of the forecast solar production that is assumed to reach the battery
 * @param horizon how far ahead prices are looked at
 * @param setpointStep the smallest change of the setpoint, in watts, that is sent
 * @param minInterval the shortest time between two changes of the setpoint
 * @param neutralTimeout how long the readings may be unusable before the battery is sent back to neutral
 * @param shaveMargin how far below the site's import budget, in watts, the battery starts to discharge to hold the
 *            import there
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
record BatterySettings(double reserveSoc, @Nullable String reserveItem, double maxSoc, boolean priceAware,
        @Nullable Double capacityKwh, double cheapPercent, double expensivePercent, double minSpread,
        double efficiencyPercent, double solarSharePercent, Duration horizon, double setpointStep, Duration minInterval,
        Duration neutralTimeout, double shaveMargin) {

    static final String CONFIG_RESERVE_SOC = "batteryReserveSoc";
    static final String CONFIG_RESERVE_ITEM = "batteryReserveItem";
    static final String CONFIG_MAX_SOC = "batteryMaxSoc";
    static final String CONFIG_STRATEGY = "batteryStrategy";
    static final String CONFIG_CAPACITY = "batteryCapacity";
    static final String CONFIG_CHEAP_PERCENT = "batteryCheapPercent";
    static final String CONFIG_EXPENSIVE_PERCENT = "batteryExpensivePercent";
    static final String CONFIG_MIN_SPREAD = "batteryMinSpread";
    static final String CONFIG_EFFICIENCY = "batteryEfficiency";
    static final String CONFIG_SOLAR_SHARE = "batterySolarShare";
    static final String CONFIG_HORIZON = "batteryPlanHorizon";
    static final String CONFIG_STEP = "batterySetpointStep";
    static final String CONFIG_INTERVAL = "batterySetpointInterval";
    static final String CONFIG_NEUTRAL_TIMEOUT = "batteryNeutralTimeout";
    static final String CONFIG_SHAVE_MARGIN = "batteryShaveMargin";

    /** The strategy value that keeps to self-consumption. */
    static final String STRATEGY_SELF_CONSUMPTION = "self-consumption";

    /** The strategy value that adds the price plane. */
    static final String STRATEGY_PRICE_AWARE = "price-aware";

    /** The parameters this record adds to the engine's configuration description. */
    static final Set<String> CONFIG_KEYS = Set.of(CONFIG_RESERVE_SOC, CONFIG_RESERVE_ITEM, CONFIG_MAX_SOC,
            CONFIG_STRATEGY, CONFIG_CAPACITY, CONFIG_CHEAP_PERCENT, CONFIG_EXPENSIVE_PERCENT, CONFIG_MIN_SPREAD,
            CONFIG_EFFICIENCY, CONFIG_SOLAR_SHARE, CONFIG_HORIZON, CONFIG_STEP, CONFIG_INTERVAL, CONFIG_NEUTRAL_TIMEOUT,
            CONFIG_SHAVE_MARGIN);

    static final double DEFAULT_RESERVE_SOC = 10;
    static final double DEFAULT_MAX_SOC = 100;
    static final double DEFAULT_CHEAP_PERCENT = 25;
    static final double DEFAULT_EXPENSIVE_PERCENT = 25;
    static final double DEFAULT_MIN_SPREAD = 0.05;
    static final double DEFAULT_EFFICIENCY = 85;
    static final double DEFAULT_SOLAR_SHARE = 50;
    static final Duration DEFAULT_HORIZON = Duration.ofHours(24);
    static final double DEFAULT_STEP = 100;
    static final Duration DEFAULT_INTERVAL = Duration.ofSeconds(30);
    static final Duration DEFAULT_NEUTRAL_TIMEOUT = Duration.ofMinutes(15);
    static final double DEFAULT_SHAVE_MARGIN = 500;

    /** Returns the settings of a site that configured none. */
    static BatterySettings defaults() {
        return fromProperties(Map.of());
    }

    /** Reads the settings out of the engine's component properties. */
    static BatterySettings fromProperties(Map<String, Object> properties) {
        String item = ConfigParser.valueAsOrElse(properties.get(CONFIG_RESERVE_ITEM), String.class, "").trim();
        return new BatterySettings(percent(properties, CONFIG_RESERVE_SOC, DEFAULT_RESERVE_SOC),
                item.isEmpty() ? null : item, percent(properties, CONFIG_MAX_SOC, DEFAULT_MAX_SOC),
                STRATEGY_PRICE_AWARE.equals(ConfigParser
                        .valueAsOrElse(properties.get(CONFIG_STRATEGY), String.class, STRATEGY_SELF_CONSUMPTION)
                        .trim()),
                optionalPositive(properties, CONFIG_CAPACITY),
                percent(properties, CONFIG_CHEAP_PERCENT, DEFAULT_CHEAP_PERCENT),
                percent(properties, CONFIG_EXPENSIVE_PERCENT, DEFAULT_EXPENSIVE_PERCENT),
                nonNegative(properties, CONFIG_MIN_SPREAD, DEFAULT_MIN_SPREAD),
                percent(properties, CONFIG_EFFICIENCY, DEFAULT_EFFICIENCY),
                percent(properties, CONFIG_SOLAR_SHARE, DEFAULT_SOLAR_SHARE), hours(properties),
                positive(properties, CONFIG_STEP, DEFAULT_STEP), seconds(properties, CONFIG_INTERVAL, DEFAULT_INTERVAL),
                seconds(properties, CONFIG_NEUTRAL_TIMEOUT, DEFAULT_NEUTRAL_TIMEOUT),
                nonNegative(properties, CONFIG_SHAVE_MARGIN, DEFAULT_SHAVE_MARGIN));
    }

    /**
     * Returns the reserve in force: the reading of the reserve Item when there is one, else the fixed value.
     *
     * @param itemReading the reserve Item's reading in percent, empty when it has none
     * @return the reserve in percent
     */
    double effectiveReserve(OptionalDouble itemReading) {
        return itemReading.isPresent() && itemReading.getAsDouble() >= 0 && itemReading.getAsDouble() <= 100
                ? itemReading.getAsDouble()
                : reserveSoc;
    }

    private static double positive(Map<String, Object> properties, String key, double fallback) {
        Double value = ConfigParser.valueAs(properties.get(key), Double.class);
        return value == null || !Double.isFinite(value) || value <= 0 ? fallback : value;
    }

    private static @Nullable Double optionalPositive(Map<String, Object> properties, String key) {
        Double value = ConfigParser.valueAs(properties.get(key), Double.class);
        return value == null || !Double.isFinite(value) || value <= 0 ? null : value;
    }

    private static double nonNegative(Map<String, Object> properties, String key, double fallback) {
        Double value = ConfigParser.valueAs(properties.get(key), Double.class);
        return value == null || !Double.isFinite(value) || value < 0 ? fallback : value;
    }

    private static Duration seconds(Map<String, Object> properties, String key, Duration fallback) {
        Double value = ConfigParser.valueAs(properties.get(key), Double.class);
        return value == null || !Double.isFinite(value) || value < 1 ? fallback
                : Duration.ofMillis(Math.round(value * 1000));
    }

    private static Duration hours(Map<String, Object> properties) {
        Double value = ConfigParser.valueAs(properties.get(CONFIG_HORIZON), Double.class);
        return value == null || !Double.isFinite(value) || value < 1 ? DEFAULT_HORIZON
                : Duration.ofMinutes(Math.round(value * 60));
    }

    private static double percent(Map<String, Object> properties, String key, double fallback) {
        Double value = ConfigParser.valueAs(properties.get(key), Double.class);
        return value == null || !Double.isFinite(value) || value < 0 || value > 100 ? fallback : value;
    }
}
