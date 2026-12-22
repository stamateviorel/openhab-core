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
package org.openhab.core.energy.level.internal;

import java.time.Duration;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;

import javax.measure.quantity.Power;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.config.core.ConfigParser;
import org.openhab.core.energy.engine.internal.EnergyEngineConfiguration;
import org.openhab.core.energy.engine.internal.common.ConfigValues;
import org.openhab.core.energy.level.LevelCounts;
import org.openhab.core.energy.level.LevelDerivation;
import org.openhab.core.energy.level.LevelPercentiles;
import org.openhab.core.energy.level.SurplusEscalationPolicy;
import org.openhab.core.energy.window.SlotSeries;
import org.openhab.core.library.types.QuantityType;
import org.openhab.core.library.unit.Units;

/**
 * Everything about the level plane that is a choice rather than a rule, read out of the component
 * properties once and kept as an immutable snapshot. It is the level-plane twin of {@link
 * EnergyEngineConfiguration}, and it exists for the same two reasons: the component should read its
 * configuration once rather than on every use, and the defaults the code falls back to should be
 * one set of named values that a test can hold the configuration description to.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public record EnergyLevelConfiguration(String derivationId, LevelCounts counts, LevelPercentiles percentiles,
        @Nullable QuantityType<Power> encouragedFrom, @Nullable QuantityType<Power> overcapacityFrom,
        Map<String, Double> bandHours) {

    /** The number of slots each non-normal band gets when nothing is configured. */
    public static final int DEFAULT_SLOTS = 4;

    /** The share of the series each non-normal band gets when nothing is configured. */
    public static final double DEFAULT_FRACTION = 1.0 / 6;

    public static final String CONFIG_DERIVATION = "derivation";
    public static final String CONFIG_OVERCAPACITY_SLOTS = "overcapacitySlots";
    public static final String CONFIG_ENCOURAGED_SLOTS = "encouragedSlots";
    public static final String CONFIG_BLOCKED_SLOTS = "blockedSlots";
    public static final String CONFIG_OVERCAPACITY_FRACTION = "overcapacityFraction";
    public static final String CONFIG_ENCOURAGED_FRACTION = "encouragedFraction";
    public static final String CONFIG_BLOCKED_FRACTION = "blockedFraction";
    public static final String CONFIG_ENCOURAGED_FROM = "encouragedFrom";
    public static final String CONFIG_OVERCAPACITY_FROM = "overcapacityFrom";
    public static final String CONFIG_OVERCAPACITY_HOURS = "overcapacityHours";
    public static final String CONFIG_ENCOURAGED_HOURS = "encouragedHours";
    public static final String CONFIG_BLOCKED_HOURS = "blockedHours";

    /** The hours alternative of each slot count; the count wins where both are set. */
    private static final Map<String, String> HOURS_OF_SLOTS = Map.of(CONFIG_OVERCAPACITY_SLOTS,
            CONFIG_OVERCAPACITY_HOURS, CONFIG_ENCOURAGED_SLOTS, CONFIG_ENCOURAGED_HOURS, CONFIG_BLOCKED_SLOTS,
            CONFIG_BLOCKED_HOURS);

    /**
     * Every parameter this record reads, so that the configuration description and the code can be
     * held to each other instead of drifting apart.
     */
    public static final Set<String> CONFIG_KEYS = Set.of(CONFIG_DERIVATION, CONFIG_OVERCAPACITY_SLOTS,
            CONFIG_ENCOURAGED_SLOTS, CONFIG_BLOCKED_SLOTS, CONFIG_OVERCAPACITY_FRACTION, CONFIG_ENCOURAGED_FRACTION,
            CONFIG_BLOCKED_FRACTION, CONFIG_ENCOURAGED_FROM, CONFIG_OVERCAPACITY_FROM, CONFIG_OVERCAPACITY_HOURS,
            CONFIG_ENCOURAGED_HOURS, CONFIG_BLOCKED_HOURS);

    /** Takes an immutable copy of the band hours. */
    public EnergyLevelConfiguration {
        bandHours = Map.copyOf(bandHours);
    }

    /** Returns the configuration of a level plane nobody has configured. */
    public static EnergyLevelConfiguration defaults() {
        return fromProperties(Map.of());
    }

    /** Reads a configuration out of OSGi component properties. */
    public static EnergyLevelConfiguration fromProperties(Map<String, Object> properties) {
        return fromProperties(properties, rejected -> {
        });
    }

    /**
     * Reads a configuration out of OSGi component properties, reporting anything it had to reject.
     */
    public static EnergyLevelConfiguration fromProperties(Map<String, Object> properties, Consumer<String> rejected) {
        EnergyLevelConfiguration config = new EnergyLevelConfiguration(
                ConfigValues.text(properties, CONFIG_DERIVATION, EnergyLevelPlane.DERIVATION_FIXED_COUNTS),
                counts(properties, rejected), percentiles(properties, rejected),
                watts(properties, CONFIG_ENCOURAGED_FROM, rejected),
                watts(properties, CONFIG_OVERCAPACITY_FROM, rejected), bandHours(properties, rejected));
        config.reportUnusableSelections(rejected);
        return config;
    }

    /**
     * Reports every selection this configuration will silently fall back from, once, at the moment
     * it is read - rather than every time a plan is derived or a level resolved.
     */
    private void reportUnusableSelections(Consumer<String> rejected) {
        String derivation = derivationId.toLowerCase(Locale.ROOT);
        if (!EnergyLevelPlane.DERIVATION_PERCENTILES.equals(derivation)
                && !EnergyLevelPlane.DERIVATION_FIXED_COUNTS.equals(derivation)) {
            rejected.accept("unknown level derivation '" + derivationId + "'; falling back to '"
                    + EnergyLevelPlane.DERIVATION_FIXED_COUNTS + "'");
        }
        QuantityType<Power> encouraged = encouragedFrom;
        QuantityType<Power> overcapacity = overcapacityFrom;
        if (encouraged == null && overcapacity != null) {
            rejected.accept("'" + CONFIG_OVERCAPACITY_FROM + "' needs '" + CONFIG_ENCOURAGED_FROM
                    + "' to be declared as well; not escalating at all");
        } else if (encouraged != null && overcapacity != null
                && encouraged.doubleValue() > overcapacity.doubleValue()) {
            rejected.accept("'" + CONFIG_ENCOURAGED_FROM + "' (" + encouraged + ") must not exceed '"
                    + CONFIG_OVERCAPACITY_FROM + "' (" + overcapacity + "); not escalating at all");
        }
    }

    /** Builds the derivation this configuration selects. */
    public LevelDerivation createDerivation() {
        if (EnergyLevelPlane.DERIVATION_PERCENTILES.equals(derivationId.toLowerCase(Locale.ROOT))) {
            return LevelDerivation.percentiles(percentiles);
        }
        if (bandHours.isEmpty()) {
            return LevelDerivation.fixedCounts(counts);
        }
        return series -> LevelDerivation.fixedCounts(countsFor(series)).derive(series);
    }

    /**
     * Returns the slot counts for a series, with a band set in hours converted at the width of its slots and rounded
     * to whole slots.
     */
    public LevelCounts countsFor(SlotSeries series) {
        if (bandHours.isEmpty() || series.size() == 0) {
            return counts;
        }
        Optional<Duration> uniform = series.uniformSlotDuration();
        Duration width = uniform.isPresent() ? uniform.get()
                : Duration.between(series.start(), series.end()).dividedBy(series.size());
        if (width.isZero() || width.isNegative()) {
            return counts;
        }
        return LevelCounts.of(slots(CONFIG_OVERCAPACITY_SLOTS, counts.overcapacitySlots(), width),
                slots(CONFIG_ENCOURAGED_SLOTS, counts.encouragedSlots(), width),
                slots(CONFIG_BLOCKED_SLOTS, counts.blockedSlots(), width));
    }

    private int slots(String slotKey, int configured, Duration width) {
        Double hours = bandHours.get(slotKey);
        if (hours == null) {
            return configured;
        }
        return (int) Math.round(hours * 3_600_000 / width.toMillis());
    }

    /** Reads the hours set for a band whose slot count is not set. */
    private static Map<String, Double> bandHours(Map<String, Object> properties, Consumer<String> rejected) {
        Map<String, Double> hours = new HashMap<>();
        HOURS_OF_SLOTS.forEach((slotKey, hoursKey) -> {
            Double value = ConfigParser.valueAs(properties.get(hoursKey), Double.class);
            if (value == null) {
                return;
            }
            if (!Double.isFinite(value) || value < 0) {
                rejected.accept("'" + hoursKey + "' must be zero hours or more but was " + value + "; ignoring it");
                return;
            }
            if (ConfigParser.valueAs(properties.get(slotKey), Integer.class) != null) {
                return;
            }
            hours.put(slotKey, value);
        });
        return hours;
    }

    /** Builds the surplus escalation policy this configuration declares. */
    public SurplusEscalationPolicy createEscalation() {
        QuantityType<Power> encouraged = encouragedFrom;
        if (encouraged == null) {
            return SurplusEscalationPolicy.unconfigured();
        }
        QuantityType<Power> overcapacity = overcapacityFrom;
        if (overcapacity == null) {
            return SurplusEscalationPolicy.graded(encouraged);
        }
        if (encouraged.doubleValue() > overcapacity.doubleValue()) {
            return SurplusEscalationPolicy.unconfigured();
        }
        return SurplusEscalationPolicy.graded(encouraged, overcapacity);
    }

    private static LevelCounts counts(Map<String, Object> properties, Consumer<String> rejected) {
        return LevelCounts.of(count(properties, CONFIG_OVERCAPACITY_SLOTS, rejected),
                count(properties, CONFIG_ENCOURAGED_SLOTS, rejected),
                count(properties, CONFIG_BLOCKED_SLOTS, rejected));
    }

    private static LevelPercentiles percentiles(Map<String, Object> properties, Consumer<String> rejected) {
        double overcapacity = fraction(properties, CONFIG_OVERCAPACITY_FRACTION, rejected);
        double encouraged = fraction(properties, CONFIG_ENCOURAGED_FRACTION, rejected);
        double blocked = fraction(properties, CONFIG_BLOCKED_FRACTION, rejected);
        if (overcapacity + encouraged + blocked > 1.0) {
            rejected.accept("the configured level fractions add up to more than the whole series (" + overcapacity
                    + " + " + encouraged + " + " + blocked + "); falling back to " + DEFAULT_FRACTION + " each");
            return LevelPercentiles.of(DEFAULT_FRACTION, DEFAULT_FRACTION, DEFAULT_FRACTION);
        }
        return LevelPercentiles.of(overcapacity, encouraged, blocked);
    }

    private static int count(Map<String, Object> properties, String key, Consumer<String> rejected) {
        Integer value = ConfigParser.valueAs(properties.get(key), Integer.class);
        if (value == null) {
            return DEFAULT_SLOTS;
        }
        if (value < 0) {
            rejected.accept(
                    "'" + key + "' must not be negative but was " + value + "; falling back to " + DEFAULT_SLOTS);
            return DEFAULT_SLOTS;
        }
        return value;
    }

    private static double fraction(Map<String, Object> properties, String key, Consumer<String> rejected) {
        Double value = ConfigParser.valueAs(properties.get(key), Double.class);
        if (value == null) {
            return DEFAULT_FRACTION;
        }
        if (!Double.isFinite(value) || value < 0 || value > 1) {
            rejected.accept("'" + key + "' must be a fraction between 0 and 1 but was " + value + "; falling back to "
                    + DEFAULT_FRACTION);
            return DEFAULT_FRACTION;
        }
        return value;
    }

    private static @Nullable QuantityType<Power> watts(Map<String, Object> properties, String key,
            Consumer<String> rejected) {
        Double value = ConfigParser.valueAs(properties.get(key), Double.class);
        if (value == null) {
            return null;
        }
        if (!Double.isFinite(value) || value < 0) {
            rejected.accept("'" + key + "' must be a surplus of zero watts or more but was " + value + "; ignoring it");
            return null;
        }
        return new QuantityType<>(value, Units.WATT);
    }
}
