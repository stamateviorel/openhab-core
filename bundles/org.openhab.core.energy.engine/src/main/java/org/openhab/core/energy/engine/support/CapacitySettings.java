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
package org.openhab.core.energy.engine.support;

import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.config.core.ConfigParser;

/**
 * What the capacity tariff is configured to be, read once from the component properties into an immutable value.
 *
 * @param tariff how the grid operator bills the demand peak
 * @param limit whether the engine acts on a coming peak, or only reports it
 * @param minimumDemandW the tariff's minimum billable demand in watts
 * @param slotLength the metering interval the peak is measured over
 * @param peakSlots how many of the highest slots the top-slots tariff averages
 * @param shedMarginW how far below the billed peak, in watts, the engine starts to act
 * @param limitFast whether loads the user put in fast mode are limited too
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public record CapacitySettings(Tariff tariff, boolean limit, double minimumDemandW, Duration slotLength, int peakSlots,
        double shedMarginW, boolean limitFast) {

    /** The setting for how the grid operator bills the demand peak. */
    public static final String CONFIG_TARIFF = "capacityTariff";
    /** The setting for whether the engine acts on a coming peak or only reports it. */
    public static final String CONFIG_ACTION = "capacityAction";
    /** The setting for the minimum billable demand of the tariff, in watts. */
    public static final String CONFIG_MINIMUM_DEMAND = "capacityMinimumDemand";
    /** The setting for the metering interval, in minutes. */
    public static final String CONFIG_SLOT_LENGTH = "capacitySlotLength";
    /** The setting for how many of the highest slots the top-slots tariff averages. */
    public static final String CONFIG_PEAK_SLOTS = "capacityPeakSlots";
    /** The setting for how far below the billed peak the engine starts to act, in watts. */
    public static final String CONFIG_SHED_MARGIN = "capacityShedMargin";
    /** The setting for whether loads in fast mode are limited too. */
    public static final String CONFIG_LIMIT_FAST = "capacityLimitFast";

    /** The action value that limits loads on a coming peak, which is the default. */
    public static final String ACTION_LIMIT = "limit";
    /** The action value that only reports a coming peak. */
    public static final String ACTION_OBSERVE = "observe";

    /** The parameters this record adds to the engine's configuration description. */
    public static final Set<String> CONFIG_KEYS = Set.of(CONFIG_TARIFF, CONFIG_ACTION, CONFIG_MINIMUM_DEMAND,
            CONFIG_SLOT_LENGTH, CONFIG_PEAK_SLOTS, CONFIG_SHED_MARGIN, CONFIG_LIMIT_FAST);

    /** The metering interval used when none is configured. */
    public static final Duration DEFAULT_SLOT_LENGTH = Duration.ofMinutes(15);
    /** How many of the highest slots are averaged when none is configured. */
    public static final int DEFAULT_PEAK_SLOTS = 3;

    /** How far below the billed peak the engine starts to act when none is configured, in watts. */
    public static final double DEFAULT_SHED_MARGIN_W = 300;

    /** How the grid operator bills the demand peak. */
    public enum Tariff {
        /** No capacity tariff. */
        NONE("none"),
        /** The highest metering slot of each month is billed. */
        MONTHLY_PEAK("monthly-peak"),
        /** The average of the highest metering slots of the month is billed. */
        TOP_SLOTS_AVERAGE("top-slots-average");

        private final String value;

        Tariff(String value) {
            this.value = value;
        }

        /** Returns the value the setting carries for this tariff. */
        public String value() {
            return value;
        }

        /** Returns the tariff a setting value names, none when it names no tariff. */
        public static Tariff of(String value) {
            for (Tariff tariff : values()) {
                if (tariff.value.equals(value.trim())) {
                    return tariff;
                }
            }
            return NONE;
        }
    }

    /** Returns the settings of a site that configured none. */
    public static CapacitySettings defaults() {
        return fromProperties(Map.of());
    }

    /** Reads the settings out of the engine's component properties. */
    public static CapacitySettings fromProperties(Map<String, Object> properties) {
        return fromProperties(properties, (setting, problem) -> {
        });
    }

    /**
     * Reads the settings out of the engine's component properties, reporting a value that is not used as written.
     *
     * @param properties the configuration
     * @param rejected hears the name of the setting and what is wrong with its value
     * @return the settings
     */
    public static CapacitySettings fromProperties(Map<String, Object> properties, BiConsumer<String, String> rejected) {
        Tariff tariff = Tariff.of(ConfigParser.valueAsOrElse(properties.get(CONFIG_TARIFF), String.class, ""));
        boolean limit = limits(properties.get(CONFIG_ACTION), rejected);
        Integer slots = ConfigParser.valueAs(properties.get(CONFIG_PEAK_SLOTS), Integer.class);
        return new CapacitySettings(tariff, limit, ConfigValues.notNegative(properties, CONFIG_MINIMUM_DEMAND, 0),
                slotLength(properties.get(CONFIG_SLOT_LENGTH), rejected),
                slots == null || slots < 1 ? DEFAULT_PEAK_SLOTS : slots,
                ConfigValues.notNegative(properties, CONFIG_SHED_MARGIN, DEFAULT_SHED_MARGIN_W),
                ConfigParser.valueAsOrElse(properties.get(CONFIG_LIMIT_FAST), Boolean.class, false));
    }

    /**
     * No action means limit. An action that is neither of the two means observe, so that a mistyped value limits
     * nothing.
     */
    private static boolean limits(@Nullable Object configured, BiConsumer<String, String> rejected) {
        String action = configured == null ? "" : configured.toString().trim();
        if (action.isEmpty() || ACTION_LIMIT.equalsIgnoreCase(action)) {
            return true;
        }
        if (!ACTION_OBSERVE.equalsIgnoreCase(action)) {
            rejected.accept(CONFIG_ACTION, "'" + action + "' is neither '" + ACTION_LIMIT + "' nor '" + ACTION_OBSERVE
                    + "', so the peak is only tracked and nothing is limited");
        }
        return false;
    }

    /**
     * Metering slots start on the clock, so only a whole number of minutes that divides an hour is a slot length. Any
     * other value means the default.
     */
    private static Duration slotLength(@Nullable Object configured, BiConsumer<String, String> rejected) {
        if (configured == null || configured.toString().isBlank()) {
            return DEFAULT_SLOT_LENGTH;
        }
        Double minutes = ConfigParser.valueAs(configured, Double.class);
        if (minutes != null && minutes >= 1 && minutes <= 60 && minutes == Math.rint(minutes)
                && 60 % minutes.intValue() == 0) {
            return Duration.ofMinutes(minutes.intValue());
        }
        rejected.accept(CONFIG_SLOT_LENGTH,
                "'" + configured.toString().trim() + "' is not a whole number of minutes that divides an hour, so "
                        + DEFAULT_SLOT_LENGTH.toMinutes() + " minutes are used");
        return DEFAULT_SLOT_LENGTH;
    }

    /** Tells whether a tariff is configured at all. */
    public boolean enabled() {
        return tariff != Tariff.NONE;
    }
}
