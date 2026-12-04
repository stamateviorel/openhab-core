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

import java.util.Locale;
import java.util.Optional;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.energy.ControllableProfile;
import org.openhab.core.energy.EnergyConsumer;
import org.openhab.core.library.unit.Units;

/**
 * Notices a controllable consumer whose bounds are in watts while its control Item holds something else.
 * <p>
 * A bare number in the {@code min} or {@code max} of an {@code energy} declaration is read as watts, so
 * {@code min: 6} on an Item of type {@code Number:ElectricCurrent} is 6 W where 6 A was meant. The declaration alone
 * cannot tell, because it does not know the Item; this does.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
final class ControlUnitCheck {

    private ControlUnitCheck() {
    }

    /**
     * Returns a one-sentence warning when the bounds are watts and the Item's dimension is not power.
     *
     * @param consumer the consumer
     * @param itemType the type of its control Item, or {@code null} when unknown
     * @return the warning, or empty when nothing is wrong or nothing can be told
     */
    static Optional<String> mismatch(EnergyConsumer consumer, @Nullable String itemType) {
        if (!(consumer.profile() instanceof ControllableProfile controllable) || itemType == null) {
            return Optional.empty();
        }
        int colon = itemType.indexOf(':');
        if (colon < 0 || !controllable.min().getUnit().isCompatible(Units.WATT)) {
            return Optional.empty();
        }
        String dimension = itemType.substring(colon + 1);
        if ("Power".equals(dimension)) {
            return Optional.empty();
        }
        boolean current = "ElectricCurrent".equals(dimension);
        String holds = current ? "a current"
                : "a " + dimension.replaceAll("([a-z])([A-Z])", "$1 $2").toLowerCase(Locale.ROOT);
        return Optional.of("min and max are in watts (a bare number is read as watts), but " + consumer.itemName()
                + " holds " + holds + (current ? ": write them with the unit, for example '6 A'" : ""));
    }
}
