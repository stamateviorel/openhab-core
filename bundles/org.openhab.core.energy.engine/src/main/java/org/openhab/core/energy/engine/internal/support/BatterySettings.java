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
package org.openhab.core.energy.engine.internal.support;

import java.time.Duration;
import java.util.Map;
import java.util.OptionalDouble;
import java.util.Set;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.config.core.ConfigParser;
import org.openhab.core.energy.engine.internal.common.ConfigValues;

/**
 * What the battery planner is configured to do, read once from the component properties into an immutable value.
 *
 * @param reserveSoc the state of charge in percent below which the engine does not discharge the battery
 * @param reserveItem the Item that holds the reserve in percent and replaces {@code reserveSoc} while it has a
 *            reading, or {@code null}
 * @param maxSoc the state of charge in percent at which the engine stops charging the battery
 * @param priceAware whether the battery is also steered by the price plane: grid charging in the cheapest hours and
 *            holding its charge through cheap hours
 * @param gridCharge whether a price-aware battery may charge from the grid; without it, it only holds its charge
 * @param capacityKwh the usable capacity, {@code null} when not configured, in which case it never charges from the
 *            grid
 * @param minSpread the least price difference per kWh between an expensive slot and a cheap one, after losses, for
 *            the battery to be moved between them
 * @param efficiencyPercent the share of the energy that comes out of the battery again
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
public record BatterySettings(double reserveSoc, @Nullable String reserveItem, double maxSoc, boolean priceAware,
        boolean gridCharge, @Nullable Double capacityKwh, double minSpread, double efficiencyPercent, Duration horizon,
        double setpointStep, Duration minInterval, Duration neutralTimeout, double shaveMargin) {

    public static final String CONFIG_RESERVE_SOC = "batteryReserveSoc";
    public static final String CONFIG_RESERVE_ITEM = "batteryReserveItem";
    public static final String CONFIG_MAX_SOC = "batteryMaxSoc";
    public static final String CONFIG_STRATEGY = "batteryStrategy";
    public static final String CONFIG_GRID_CHARGE = "batteryGridCharge";
    public static final String CONFIG_CAPACITY = "batteryCapacity";
    public static final String CONFIG_MIN_SPREAD = "batteryMinSpread";
    public static final String CONFIG_EFFICIENCY = "batteryEfficiency";
    public static final String CONFIG_HORIZON = "batteryPlanHorizon";
    public static final String CONFIG_STEP = "batterySetpointStep";
    public static final String CONFIG_INTERVAL = "batterySetpointInterval";
    public static final String CONFIG_NEUTRAL_TIMEOUT = "batteryNeutralTimeout";
    public static final String CONFIG_SHAVE_MARGIN = "batteryShaveMargin";

    /** The strategy value that keeps to self-consumption. */
    public static final String STRATEGY_SELF_CONSUMPTION = "self-consumption";

    /** The strategy value that adds the price plane. */
    public static final String STRATEGY_PRICE_AWARE = "price-aware";

    /** The parameters this record adds to the engine's configuration description. */
    public static final Set<String> CONFIG_KEYS = Set.of(CONFIG_RESERVE_SOC, CONFIG_RESERVE_ITEM, CONFIG_MAX_SOC,
            CONFIG_STRATEGY, CONFIG_GRID_CHARGE, CONFIG_CAPACITY, CONFIG_MIN_SPREAD, CONFIG_EFFICIENCY, CONFIG_HORIZON,
            CONFIG_STEP, CONFIG_INTERVAL, CONFIG_NEUTRAL_TIMEOUT, CONFIG_SHAVE_MARGIN);

    public static final double DEFAULT_RESERVE_SOC = 10;
    public static final double DEFAULT_MAX_SOC = 100;
    public static final double DEFAULT_MIN_SPREAD = 0.05;
    public static final double DEFAULT_EFFICIENCY = 85;
    public static final Duration DEFAULT_HORIZON = Duration.ofHours(36);
    public static final double DEFAULT_STEP = 100;
    public static final Duration DEFAULT_INTERVAL = Duration.ofSeconds(30);
    public static final Duration DEFAULT_NEUTRAL_TIMEOUT = Duration.ofMinutes(15);
    public static final double DEFAULT_SHAVE_MARGIN = 500;

    /** Returns the settings of a site that configured none. */
    public static BatterySettings defaults() {
        return fromProperties(Map.of());
    }

    /** Reads the settings out of the engine's component properties. */
    public static BatterySettings fromProperties(Map<String, Object> properties) {
        String item = ConfigParser.valueAsOrElse(properties.get(CONFIG_RESERVE_ITEM), String.class, "").trim();
        return new BatterySettings(ConfigValues.percent(properties, CONFIG_RESERVE_SOC, DEFAULT_RESERVE_SOC),
                item.isEmpty() ? null : item, ConfigValues.percent(properties, CONFIG_MAX_SOC, DEFAULT_MAX_SOC),
                STRATEGY_PRICE_AWARE.equals(ConfigParser
                        .valueAsOrElse(properties.get(CONFIG_STRATEGY), String.class, STRATEGY_SELF_CONSUMPTION)
                        .trim()),
                ConfigParser.valueAsOrElse(properties.get(CONFIG_GRID_CHARGE), Boolean.class, true),
                ConfigValues.positive(properties, CONFIG_CAPACITY),
                ConfigValues.notNegative(properties, CONFIG_MIN_SPREAD, DEFAULT_MIN_SPREAD),
                ConfigValues.percent(properties, CONFIG_EFFICIENCY, DEFAULT_EFFICIENCY), hours(properties),
                ConfigValues.positive(properties, CONFIG_STEP, DEFAULT_STEP),
                ConfigValues.duration(properties, CONFIG_INTERVAL, 1, 1, DEFAULT_INTERVAL),
                ConfigValues.duration(properties, CONFIG_NEUTRAL_TIMEOUT, 1, 1, DEFAULT_NEUTRAL_TIMEOUT),
                ConfigValues.notNegative(properties, CONFIG_SHAVE_MARGIN, DEFAULT_SHAVE_MARGIN));
    }

    /**
     * Returns the reserve in force: the reading of the reserve Item when there is one, else the fixed value.
     *
     * @param itemReading the reserve Item's reading in percent, empty when it has none
     * @return the reserve in percent
     */
    public double effectiveReserve(OptionalDouble itemReading) {
        return itemReading.isPresent() && itemReading.getAsDouble() >= 0 && itemReading.getAsDouble() <= 100
                ? itemReading.getAsDouble()
                : reserveSoc;
    }

    private static Duration hours(Map<String, Object> properties) {
        Double value = ConfigParser.valueAs(properties.get(CONFIG_HORIZON), Double.class);
        return value == null || !Double.isFinite(value) || value < 1 ? DEFAULT_HORIZON
                : Duration.ofMinutes(Math.round(value * 60));
    }
}
