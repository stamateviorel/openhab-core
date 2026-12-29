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

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;

/**
 * A device that draws power and can be switched or set through an Item, such as a boiler, a wallbox or a heat pump.
 * <p>
 * Only openHAB creates this. More components will follow, so use the accessors and neither the constructor nor a record
 * pattern.
 *
 * @param id the stable participant id
 * @param itemName the Item that switches the device or takes its setpoint
 * @param profile how the device can be controlled
 * @param measureItemName the Item holding the power the device draws, positive = consuming, or {@code null} if none is
 *            declared
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public record EnergyConsumer(String id, String itemName, PowerProfile profile,
        @Nullable String measureItemName) implements EnergyParticipant {

    /**
     * Validates the consumer.
     *
     * @throws IllegalArgumentException if the id or an Item name is blank
     */
    public EnergyConsumer {
        id = ModelChecks.requireText(id, "id");
        itemName = ModelChecks.requireText(itemName, "itemName");
        String measure = measureItemName;
        if (measure != null) {
            measureItemName = ModelChecks.requireText(measure, "measureItemName");
        }
    }
}
