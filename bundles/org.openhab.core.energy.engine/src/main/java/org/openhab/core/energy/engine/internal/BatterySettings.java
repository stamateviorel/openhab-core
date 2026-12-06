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
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
record BatterySettings(double reserveSoc, @Nullable String reserveItem, double maxSoc) {

    static final String CONFIG_RESERVE_SOC = "batteryReserveSoc";
    static final String CONFIG_RESERVE_ITEM = "batteryReserveItem";
    static final String CONFIG_MAX_SOC = "batteryMaxSoc";

    /** The parameters this record adds to the engine's configuration description. */
    static final Set<String> CONFIG_KEYS = Set.of(CONFIG_RESERVE_SOC, CONFIG_RESERVE_ITEM, CONFIG_MAX_SOC);

    static final double DEFAULT_RESERVE_SOC = 10;
    static final double DEFAULT_MAX_SOC = 100;

    /** Returns the settings of a site that configured none. */
    static BatterySettings defaults() {
        return fromProperties(Map.of());
    }

    /** Reads the settings out of the engine's component properties. */
    static BatterySettings fromProperties(Map<String, Object> properties) {
        String item = ConfigParser.valueAsOrElse(properties.get(CONFIG_RESERVE_ITEM), String.class, "").trim();
        return new BatterySettings(percent(properties, CONFIG_RESERVE_SOC, DEFAULT_RESERVE_SOC),
                item.isEmpty() ? null : item, percent(properties, CONFIG_MAX_SOC, DEFAULT_MAX_SOC));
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

    private static double percent(Map<String, Object> properties, String key, double fallback) {
        Double value = ConfigParser.valueAs(properties.get(key), Double.class);
        return value == null || !Double.isFinite(value) || value < 0 || value > 100 ? fallback : value;
    }
}
