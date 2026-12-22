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
import java.util.Set;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.config.core.ConfigParser;
import org.openhab.core.energy.grid.internal.BucketPeakFee;
import org.openhab.core.energy.grid.internal.CapacityBudget;
import org.openhab.core.energy.grid.internal.PeakFeeModel;
import org.openhab.core.energy.grid.internal.TopNAverageFee;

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
 */
@NonNullByDefault
record CapacitySettings(Tariff tariff, boolean limit, double minimumDemandW, Duration slotLength, int peakSlots,
        double shedMarginW, boolean limitFast) {

    static final String CONFIG_TARIFF = "capacityTariff";
    static final String CONFIG_ACTION = "capacityAction";
    static final String CONFIG_MINIMUM_DEMAND = "capacityMinimumDemand";
    static final String CONFIG_SLOT_LENGTH = "capacitySlotLength";
    static final String CONFIG_PEAK_SLOTS = "capacityPeakSlots";
    static final String CONFIG_SHED_MARGIN = "capacityShedMargin";
    static final String CONFIG_LIMIT_FAST = "capacityLimitFast";

    static final String ACTION_LIMIT = "limit";
    static final String ACTION_OBSERVE = "observe";

    static final Set<String> CONFIG_KEYS = Set.of(CONFIG_TARIFF, CONFIG_ACTION, CONFIG_MINIMUM_DEMAND,
            CONFIG_SLOT_LENGTH, CONFIG_PEAK_SLOTS, CONFIG_SHED_MARGIN, CONFIG_LIMIT_FAST);

    static final Duration DEFAULT_SLOT_LENGTH = Duration.ofMinutes(15);
    static final int DEFAULT_PEAK_SLOTS = 3;

    /** How the grid operator bills the demand peak. */
    enum Tariff {
        NONE("none"),
        MONTHLY_PEAK("monthly-peak"),
        TOP_SLOTS_AVERAGE("top-slots-average");

        private final String value;

        Tariff(String value) {
            this.value = value;
        }

        String value() {
            return value;
        }

        static Tariff of(String value) {
            for (Tariff tariff : values()) {
                if (tariff.value.equals(value.trim())) {
                    return tariff;
                }
            }
            return NONE;
        }
    }

    /** Returns the settings of a site that configured none. */
    static CapacitySettings defaults() {
        return fromProperties(Map.of());
    }

    /** Reads the settings out of the engine's component properties. */
    static CapacitySettings fromProperties(Map<String, Object> properties) {
        Tariff tariff = Tariff.of(ConfigParser.valueAsOrElse(properties.get(CONFIG_TARIFF), String.class, ""));
        boolean limit = !ACTION_OBSERVE
                .equals(ConfigParser.valueAsOrElse(properties.get(CONFIG_ACTION), String.class, ACTION_LIMIT).trim());
        Double minimum = ConfigParser.valueAs(properties.get(CONFIG_MINIMUM_DEMAND), Double.class);
        Double minutes = ConfigParser.valueAs(properties.get(CONFIG_SLOT_LENGTH), Double.class);
        Integer slots = ConfigParser.valueAs(properties.get(CONFIG_PEAK_SLOTS), Integer.class);
        Double margin = ConfigParser.valueAs(properties.get(CONFIG_SHED_MARGIN), Double.class);
        return new CapacitySettings(tariff, limit,
                minimum == null || !Double.isFinite(minimum) || minimum < 0 ? 0 : minimum,
                minutes == null || !Double.isFinite(minutes) || minutes < 1 ? DEFAULT_SLOT_LENGTH
                        : Duration.ofSeconds(Math.round(minutes * 60)),
                slots == null || slots < 1 ? DEFAULT_PEAK_SLOTS : slots,
                margin == null || !Double.isFinite(margin) || margin < 0 ? CapacityBudget.DEFAULT_SHED_MARGIN_W
                        : margin,
                ConfigParser.valueAsOrElse(properties.get(CONFIG_LIMIT_FAST), Boolean.class, false));
    }

    /** Tells whether a tariff is configured at all. */
    boolean enabled() {
        return tariff != Tariff.NONE;
    }

    /** Creates a fresh fee model for the configured tariff; only called when one is configured. */
    PeakFeeModel newFee() {
        return tariff == Tariff.TOP_SLOTS_AVERAGE ? new TopNAverageFee(peakSlots, minimumDemandW)
                : new BucketPeakFee(minimumDemandW);
    }
}
