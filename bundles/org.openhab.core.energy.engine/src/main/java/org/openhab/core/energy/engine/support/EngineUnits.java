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

import java.util.Optional;
import java.util.OptionalDouble;
import java.util.function.Function;

import javax.measure.Unit;
import javax.measure.quantity.Power;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.energy.ControlAction;
import org.openhab.core.energy.ControllableProfile;
import org.openhab.core.energy.SimpleProfile;
import org.openhab.core.library.types.QuantityType;
import org.openhab.core.library.unit.Units;

/**
 * Unit conversions the engine needs, kept in one place so the conversion assumptions are visible.
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public final class EngineUnits {

    /**
     * The slack an "exact" comparison still has to allow, so that a value which survived a unit
     * conversion on the way out and another on the way back is not judged different from itself.
     */
    public static final double EXACT_EPSILON = 1e-9;

    /** The difference below which two watt or ampere figures count as the same. */
    public static final double EPSILON = 1e-6;

    private EngineUnits() {
    }

    /** Converts a quantity to watts. */
    public static OptionalDouble watts(QuantityType<?> quantity) {
        return convert(quantity, Units.WATT);
    }

    /** Returns the power an on/off consumer is booked at: its rated power, else its on-threshold, else zero. */
    public static double bookedWatts(SimpleProfile profile) {
        Optional<QuantityType<Power>> figure = profile.powerFigure();
        return figure.isPresent() ? watts(figure.get()).orElse(0) : 0;
    }

    /** Converts a quantity to amperes. */
    public static OptionalDouble amperes(QuantityType<?> quantity) {
        return convert(quantity, Units.AMPERE);
    }

    /** Converts a quantity to the given unit. */
    public static OptionalDouble convert(QuantityType<?> quantity, Unit<?> targetUnit) {
        QuantityType<?> converted = quantity.toUnit(targetUnit);
        return converted == null ? OptionalDouble.empty() : OptionalDouble.of(converted.doubleValue());
    }

    /** Reads a numeric value out of an Item state that was rendered as text. */
    public static OptionalDouble parse(String text, Unit<?> targetUnit) {
        String trimmed = text.trim();
        if (trimmed.isEmpty()) {
            return OptionalDouble.empty();
        }
        try {
            QuantityType<?> quantity = new QuantityType<>(trimmed);
            if (quantity.getUnit().isCompatible(targetUnit)) {
                return convert(quantity, targetUnit);
            }
            if (Units.ONE.equals(quantity.getUnit())) {
                return OptionalDouble.of(quantity.doubleValue());
            }
            return OptionalDouble.empty();
        } catch (IllegalArgumentException e) {
            return OptionalDouble.empty();
        }
    }

    /**
     * Tells whether a state rendered as text reads as zero, in whatever unit it carries: what a
     * stopped setpoint consumer reports.
     */
    public static boolean isZero(String text) {
        String trimmed = text.trim();
        if (trimmed.isEmpty()) {
            return false;
        }
        try {
            return Math.abs(new QuantityType<>(trimmed).doubleValue()) <= EXACT_EPSILON;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    /**
     * Compares an observed figure against a commanded one, either exactly or within a declared
     * tolerance band.
     */
    public static boolean acknowledges(double actual, double expected, @Nullable Double band) {
        double allowed = band == null ? EXACT_EPSILON : Math.max(EXACT_EPSILON, band);
        return Math.abs(actual - expected) <= allowed;
    }

    /** Returns the unit a setpoint consumer is steered in: amperes when it is current-based, watts otherwise. */
    public static Unit<?> setpointUnit(ControllableProfile profile) {
        return profile.isCurrentBased() ? Units.AMPERE : Units.WATT;
    }

    /** Returns the minimum of a setpoint consumer in the unit it is steered in. */
    public static OptionalDouble minimumSetpoint(ControllableProfile profile) {
        return convert(profile.min(), setpointUnit(profile));
    }

    /** Returns the action that sets a setpoint consumer to a value in the unit it is steered in. */
    public static ControlAction setpoint(ControllableProfile profile, double value) {
        return profile.isCurrentBased() ? ControlAction.amperes(value) : ControlAction.watts(value);
    }

    /** Returns the setpoint an action sets, in amperes for a current and in watts for a power. */
    public static OptionalDouble setpointOf(ControlAction action) {
        return switch (action) {
            case ControlAction.SetCurrent current -> amperes(current.current());
            case ControlAction.SetPower power -> watts(power.power());
            default -> OptionalDouble.empty();
        };
    }

    /** Returns the action that sets a setpoint consumer to its minimum, when its minimum can be read. */
    public static Optional<ControlAction> minimumAction(ControllableProfile profile) {
        OptionalDouble minimum = minimumSetpoint(profile);
        return minimum.isEmpty() ? Optional.empty() : Optional.of(setpoint(profile, minimum.getAsDouble()));
    }

    /**
     * Tells whether a participant reporting this state has carried out exactly this action, under a unit-aware
     * comparison with no tolerance band.
     */
    public static boolean reportsExactly(ControlAction action, String reportedState) {
        return reports(action, reportedState, null);
    }

    /**
     * Tells whether a reported state shows that an action is carried out, within a tolerance band when one is given.
     */
    public static boolean reports(ControlAction action, String reported, @Nullable QuantityType<?> tolerance) {
        return switch (action) {
            case ControlAction.Switch on -> reported.trim().equalsIgnoreCase(on.on() ? "ON" : "OFF");
            case ControlAction.SetMode mode -> reported.trim().equalsIgnoreCase(mode.mode());
            case ControlAction.SetPower power ->
                figureMatches(reported, watts(power.power()), Units.WATT, bandIn(tolerance, EngineUnits::watts));
            case ControlAction.SetCurrent current -> figureMatches(reported, amperes(current.current()), Units.AMPERE,
                    bandIn(tolerance, EngineUnits::amperes));
            case ControlAction.Stop stop -> isZero(reported);
            case ControlAction.Hold hold -> true;
        };
    }

    /** Converts a declared tolerance band into the unit the comparison is made in. */
    private static @Nullable Double bandIn(@Nullable QuantityType<?> band,
            Function<QuantityType<?>, OptionalDouble> conversion) {
        if (band == null) {
            return null;
        }
        OptionalDouble converted = conversion.apply(band);
        return converted.isPresent() ? converted.getAsDouble() : null;
    }

    /** Compares a reported state against a commanded figure. */
    private static boolean figureMatches(String reported, OptionalDouble commanded, Unit<?> unit,
            @Nullable Double tolerance) {
        OptionalDouble observed = parse(reported, unit);
        return commanded.isPresent() && observed.isPresent()
                && acknowledges(observed.getAsDouble(), commanded.getAsDouble(), tolerance);
    }
}
