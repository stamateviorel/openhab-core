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
package org.openhab.core.energy;

import javax.measure.Unit;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.library.types.QuantityType;
import org.openhab.core.library.unit.Units;

/**
 * A device that takes a setpoint, a power or a current, between two bounds, such as a wallbox.
 * <p>
 * More components will follow, so use the accessors and neither the constructor nor a record pattern.
 *
 * @param min the lowest setpoint the device accepts while it runs, in watts or in amperes
 * @param max the highest setpoint the device accepts, in the unit of {@code min}
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public record ControllableProfile(QuantityType<?> min, QuantityType<?> max) implements PowerProfile {

    /**
     * Validates the bounds and converts them to watts or amperes.
     *
     * @throws IllegalArgumentException if the bounds are not both powers or both currents, if {@code min} is negative,
     *             or if {@code min} exceeds {@code max}
     */
    public ControllableProfile {
        Unit<?> unit = min.getUnit().isCompatible(Units.AMPERE) ? Units.AMPERE : Units.WATT;
        QuantityType<?> lowest = min.toUnit(unit);
        QuantityType<?> highest = max.toUnit(unit);
        if (lowest == null || highest == null) {
            throw new IllegalArgumentException(
                    "min and max must both be powers or both be currents, not " + min + " and " + max);
        }
        if (lowest.doubleValue() < 0) {
            throw new IllegalArgumentException("min must not be negative but was " + min);
        }
        if (lowest.doubleValue() > highest.doubleValue()) {
            throw new IllegalArgumentException("min (" + min + ") must not exceed max (" + max + ")");
        }
        min = lowest;
        max = highest;
    }

    @Override
    public Kind kind() {
        return Kind.CONTROLLABLE;
    }
}
