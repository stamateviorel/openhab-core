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
package org.openhab.core.energy.engine;

import javax.measure.Unit;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.library.types.QuantityType;

/**
 * Argument checks shared by the engine's records.
 * <p>
 * Package-private on purpose: the participant model keeps its own copy of the checks it needs, so neither bundle has
 * to publish them.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
final class ModelChecks {

    private ModelChecks() {
    }

    /**
     * Requires a string to be non-blank and returns it trimmed.
     *
     * @param value the value to check
     * @param name the argument name, used in the exception message
     * @return the trimmed value
     * @throws IllegalArgumentException if the value is blank
     */
    static String requireText(String value, String name) {
        String trimmed = value.trim();
        if (trimmed.isEmpty()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        return trimmed;
    }

    /**
     * Requires a quantity to be expressed in a unit compatible with a reference unit.
     *
     * @param value the quantity to check
     * @param referenceUnit the unit the quantity must be convertible to
     * @param name the argument name, used in the exception message
     * @throws IllegalArgumentException if the quantity cannot be converted to the reference unit
     */
    static void requireCompatible(QuantityType<?> value, Unit<?> referenceUnit, String name) {
        if (!value.getUnit().isCompatible(referenceUnit)) {
            throw new IllegalArgumentException(
                    name + " must be expressed in a unit compatible with " + referenceUnit + " but was " + value);
        }
    }

    /**
     * Converts a quantity to a plain number in a target unit.
     *
     * @param value the quantity to convert
     * @param targetUnit the unit to convert to
     * @param name the argument name, used in the exception message
     * @return the numeric value in the target unit
     * @throws IllegalArgumentException if the quantity cannot be converted to the target unit
     */
    static double toDouble(QuantityType<?> value, Unit<?> targetUnit, String name) {
        QuantityType<?> converted = value.toUnit(targetUnit);
        if (converted == null) {
            throw new IllegalArgumentException(name + " (" + value + ") cannot be converted to " + targetUnit);
        }
        return converted.doubleValue();
    }
}
