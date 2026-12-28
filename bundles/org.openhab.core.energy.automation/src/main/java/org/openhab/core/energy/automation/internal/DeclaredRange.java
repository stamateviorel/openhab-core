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
package org.openhab.core.energy.automation.internal;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.OptionalDouble;

import javax.measure.Unit;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.energy.ControlAction;
import org.openhab.core.energy.ControllableProfile;
import org.openhab.core.energy.EnergyConsumer;
import org.openhab.core.energy.EnergyParticipant;
import org.openhab.core.energy.EnergyProvider;
import org.openhab.core.energy.engine.support.EngineUnits;
import org.openhab.core.library.types.QuantityType;
import org.openhab.core.library.unit.Units;

/**
 * Tells the author of a script at once that a power or current is outside what its participant declares, instead of
 * leaving it to the engine to change it later.
 * <p>
 * Only what needs no knowledge of the site is checked here. A power for a range in amperes, or the other way round,
 * depends on the nominal voltage and the phases in use, so it passes and the engine converts and clamps it. Zero
 * passes as in the engine: it stops a consumer and is the neutral of a provider.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
final class DeclaredRange {

    private DeclaredRange() {
    }

    /**
     * Refuses a setpoint outside the declared range of a participant or of the wrong sign for it.
     *
     * @param participant the participant the action is for
     * @param action the action; anything but a power or a current passes
     * @throws IllegalArgumentException if the setpoint is refused, with a message that names the participant and the
     *             bound
     */
    static void require(EnergyParticipant participant, ControlAction action) {
        QuantityType<?> setpoint = switch (action) {
            case ControlAction.SetPower power -> power.power();
            case ControlAction.SetCurrent current -> current.current();
            default -> null;
        };
        if (setpoint == null) {
            return;
        }
        Unit<?> unit = action instanceof ControlAction.SetPower ? Units.WATT : Units.AMPERE;
        OptionalDouble given = EngineUnits.convert(setpoint, unit);
        if (given.isEmpty() || Math.abs(given.getAsDouble()) <= EngineUnits.EPSILON) {
            return;
        }
        double value = given.getAsDouble();
        if (participant instanceof EnergyConsumer consumer
                && consumer.profile() instanceof ControllableProfile profile) {
            if (value < 0) {
                throw new IllegalArgumentException("'" + participant.id() + "' takes no negative setpoint, and "
                        + describe(value, unit) + " was given");
            }
            requireWithin(participant, value, profile.min(), profile.max(), unit);
        } else if (participant instanceof EnergyProvider provider) {
            requireWithin(participant, value, provider.minPower(), provider.maxPower(), unit);
        }
    }

    private static void requireWithin(EnergyParticipant participant, double value, @Nullable QuantityType<?> min,
            @Nullable QuantityType<?> max, Unit<?> unit) {
        // a bound of the other dimension converts to nothing, which leaves the setpoint to the engine
        OptionalDouble highest = max == null ? OptionalDouble.empty() : EngineUnits.convert(max, unit);
        if (highest.isPresent() && value > highest.getAsDouble() + EngineUnits.EPSILON) {
            throw new IllegalArgumentException(describe(value, unit) + " for '" + participant.id()
                    + "' is above the declared maximum of " + describe(highest.getAsDouble(), unit));
        }
        OptionalDouble lowest = min == null ? OptionalDouble.empty() : EngineUnits.convert(min, unit);
        if (lowest.isPresent() && value < lowest.getAsDouble() - EngineUnits.EPSILON) {
            throw new IllegalArgumentException(describe(value, unit) + " for '" + participant.id()
                    + "' is below the declared minimum of " + describe(lowest.getAsDouble(), unit));
        }
    }

    private static String describe(double value, Unit<?> unit) {
        return BigDecimal.valueOf(value).setScale(3, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString() + " "
                + unit;
    }
}
