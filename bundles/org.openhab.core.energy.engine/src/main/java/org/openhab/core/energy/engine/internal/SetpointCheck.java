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

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Optional;
import java.util.OptionalDouble;

import javax.measure.Unit;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.energy.ControlAction;
import org.openhab.core.energy.ControllableProfile;
import org.openhab.core.energy.EnergyConsumer;
import org.openhab.core.energy.EnergyProvider;
import org.openhab.core.energy.engine.Decision;
import org.openhab.core.energy.engine.ParticipantState;
import org.openhab.core.energy.engine.support.EngineProhibitions;
import org.openhab.core.energy.engine.support.EngineUnits;
import org.openhab.core.energy.engine.support.PowerEstimator;
import org.openhab.core.energy.engine.support.SteeringSettings;
import org.openhab.core.library.types.QuantityType;
import org.openhab.core.library.unit.Units;

/**
 * Checks a power or current setpoint against what its participant declares, whoever proposed it. A
 * setpoint for a consumer is brought to the unit the consumer declares its range in, at the nominal
 * voltage and the number of phases it draws on, and is then clamped to that range. One below the
 * minimum of a consumer that stops there is a stop. A setpoint for a provider is clamped to its
 * declared range when both are powers or both are currents. Zero passes whatever its unit, since it
 * stops a consumer and is the neutral of a provider. A setpoint is refused when the participant
 * takes none, when it is negative for a consumer, and when it cannot be compared with the range of
 * a provider. A decision inside the declared range is returned as it came.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
final class SetpointCheck {

    private static final String NO_SETPOINT = "the participant takes no power or current setpoint";

    private final PowerEstimator estimator;
    private final double currentStep;
    private final double powerStep;

    /** Creates the check at the default nominal voltage and setpoint steps. */
    SetpointCheck() {
        this(new PowerEstimator(EnergyEngineConfiguration.DEFAULT_NOMINAL_VOLTAGE),
                SteeringSettings.DEFAULT_CURRENT_STEP, SteeringSettings.DEFAULT_POWER_STEP);
    }

    SetpointCheck(PowerEstimator estimator, double currentStep, double powerStep) {
        this.estimator = estimator;
        this.currentStep = currentStep;
        this.powerStep = powerStep;
    }

    /**
     * What the check made of one decision.
     *
     * @param decision the decision as it may go on, the same instance when nothing had to change
     * @param refusal why the decision may not go on, or {@code null} when it may
     *
     * @author Stamate Viorel - Initial contribution
     */
    record Outcome(Decision decision, @Nullable String refusal) {
    }

    /** Checks one decision against the declaration of the participant it is for. */
    Outcome check(Decision decision, ParticipantState state) {
        QuantityType<?> setpoint = switch (decision.action()) {
            case ControlAction.SetPower power -> power.power();
            case ControlAction.SetCurrent current -> current.current();
            default -> null;
        };
        if (setpoint == null) {
            return new Outcome(decision, null);
        }
        Optional<EnergyConsumer> consumer = state.consumer();
        if (consumer.isPresent()) {
            return consumer.get().profile() instanceof ControllableProfile profile
                    ? ofConsumer(decision, state, profile, setpoint)
                    : new Outcome(decision, NO_SETPOINT);
        }
        Optional<EnergyProvider> provider = state.provider();
        return provider.isPresent() ? ofProvider(decision, provider.get(), setpoint) : new Outcome(decision, null);
    }

    private Outcome ofConsumer(Decision decision, ParticipantState state, ControllableProfile profile,
            QuantityType<?> setpoint) {
        Unit<?> unit = EngineUnits.setpointUnit(profile);
        boolean sameDimension = setpoint.getUnit().isCompatible(unit);
        OptionalDouble given = EngineUnits.convert(setpoint, sameDimension ? unit : otherUnit(unit));
        if (given.isEmpty()) {
            return new Outcome(decision, "the setpoint " + setpoint + " cannot be read");
        }
        if (given.getAsDouble() < -EngineUnits.EPSILON) {
            return new Outcome(decision, "a consumer takes no negative setpoint, and " + setpoint + " was given");
        }
        double value = given.getAsDouble();
        if (value <= EngineUnits.EPSILON) {
            return sameDimension ? new Outcome(decision, null)
                    : changed(decision, EngineUnits.setpoint(profile, 0),
                            "given as " + setpoint + ", sent in the unit the device declares");
        }
        String note = "";
        if (!sameDimension) {
            double wattsPerAmpere = estimator.nominalVoltage() * estimator.phaseCount(state);
            value = profile.isCurrentBased() ? roundDown(value / wattsPerAmpere, currentStep)
                    : roundDown(value * wattsPerAmpere, powerStep);
            note = "given as " + setpoint + ", which is " + describe(value, unit) + " for this device";
        }
        OptionalDouble min = EngineUnits.convert(profile.min(), unit);
        OptionalDouble max = EngineUnits.convert(profile.max(), unit);
        if (min.isPresent() && value < min.getAsDouble() - EngineUnits.EPSILON
                && EngineProhibitions.stopsBelowMinimum(state, profile)) {
            return changed(decision, ControlAction.stop(), join(note, describe(value, unit)
                    + " is below the declared minimum of " + describe(min.getAsDouble(), unit) + ", so it is stopped"));
        }
        Clamped clamped = clamp(value, min, max, unit);
        if (sameDimension && clamped.note().isEmpty()) {
            return new Outcome(decision, null);
        }
        return changed(decision, EngineUnits.setpoint(profile, clamped.value()), join(note, clamped.note()));
    }

    private Outcome ofProvider(Decision decision, EnergyProvider provider, QuantityType<?> setpoint) {
        if (!provider.isControllable()) {
            return new Outcome(decision, NO_SETPOINT);
        }
        QuantityType<?> declaredMin = provider.minPower();
        QuantityType<?> declaredMax = provider.maxPower();
        if (declaredMin == null || declaredMax == null) {
            return new Outcome(decision, null);
        }
        boolean power = setpoint.getUnit().isCompatible(Units.WATT);
        if (power != provider.isPowerClamped()) {
            if (setpoint.doubleValue() == 0) {
                return new Outcome(decision.withAction(power ? ControlAction.amperes(0) : ControlAction.watts(0)),
                        null);
            }
            return new Outcome(decision,
                    "the setpoint " + setpoint + " is a " + (power ? "power" : "current")
                            + " and the declared range is a " + (power ? "current" : "power")
                            + ", so it cannot be checked against that range");
        }
        Unit<?> unit = power ? Units.WATT : Units.AMPERE;
        OptionalDouble given = EngineUnits.convert(setpoint, unit);
        if (given.isEmpty()) {
            return new Outcome(decision, "the setpoint " + setpoint + " cannot be read");
        }
        if (Math.abs(given.getAsDouble()) <= EngineUnits.EPSILON) {
            return new Outcome(decision, null);
        }
        Clamped clamped = clamp(given.getAsDouble(), EngineUnits.convert(declaredMin, unit),
                EngineUnits.convert(declaredMax, unit), unit);
        if (clamped.note().isEmpty()) {
            return new Outcome(decision, null);
        }
        return changed(decision, power ? ControlAction.watts(clamped.value()) : ControlAction.amperes(clamped.value()),
                clamped.note());
    }

    private record Clamped(double value, String note) {
    }

    private static Clamped clamp(double value, OptionalDouble min, OptionalDouble max, Unit<?> unit) {
        if (max.isPresent() && value > max.getAsDouble() + EngineUnits.EPSILON) {
            return new Clamped(max.getAsDouble(), describe(value, unit) + " is above the declared maximum, so "
                    + describe(max.getAsDouble(), unit) + " is sent");
        }
        if (min.isPresent() && value < min.getAsDouble() - EngineUnits.EPSILON) {
            return new Clamped(min.getAsDouble(), describe(value, unit) + " is below the declared minimum, so "
                    + describe(min.getAsDouble(), unit) + " is sent");
        }
        return new Clamped(value, "");
    }

    private static Outcome changed(Decision decision, ControlAction action, String note) {
        String reason = decision.reason();
        return new Outcome(decision.withAction(action).withReason(reason.isBlank() ? note : reason + "; " + note),
                null);
    }

    private static String join(String first, String second) {
        return first.isEmpty() ? second : second.isEmpty() ? first : first + "; " + second;
    }

    private static Unit<?> otherUnit(Unit<?> unit) {
        return Units.AMPERE.equals(unit) ? Units.WATT : Units.AMPERE;
    }

    private static double roundDown(double value, double step) {
        return step > 0 ? Math.floor(value / step + EngineUnits.EPSILON) * step : value;
    }

    private static String describe(double value, Unit<?> unit) {
        return BigDecimal.valueOf(value).setScale(3, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString() + " "
                + unit;
    }
}
