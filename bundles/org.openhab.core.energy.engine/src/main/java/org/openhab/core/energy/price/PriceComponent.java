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
package org.openhab.core.energy.price;

import org.eclipse.jdt.annotation.NonNullByDefault;

/**
 * One term of the effective price: a named series, its role, and whether the user has it switched on.
 *
 * @param id the component's stable id
 * @param role what the component is
 * @param included whether the component takes part in the sum
 * @param series the component's own prices
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public record PriceComponent(String id, PriceRole role, boolean included, EnergyPriceSeries series) {

    /**
     * Validates the component.
     *
     * @throws IllegalArgumentException if the id is blank
     */
    public PriceComponent {
        if (id.isBlank()) {
            throw new IllegalArgumentException("a price component needs an id");
        }
    }

    /**
     * Creates an included component.
     *
     * @param id the component's stable id
     * @param role what the component is
     * @param series the component's own prices
     * @return the component
     */
    public static PriceComponent of(String id, PriceRole role, EnergyPriceSeries series) {
        return new PriceComponent(id, role, true, series);
    }

    /**
     * Returns this component switched on or off.
     *
     * @param isIncluded whether the component takes part in the sum
     * @return the component
     */
    public PriceComponent withIncluded(boolean isIncluded) {
        return new PriceComponent(id, role, isIncluded, series);
    }
}
