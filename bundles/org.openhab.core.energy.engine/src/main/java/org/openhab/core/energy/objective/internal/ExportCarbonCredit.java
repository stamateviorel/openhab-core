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
package org.openhab.core.energy.objective.internal;

import org.eclipse.jdt.annotation.NonNullByDefault;

/**
 * The fraction of the displacement credit an exported kilowatt-hour earns in the carbon objective.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
@FunctionalInterface
public interface ExportCarbonCredit {

    /**
     * Returns the fraction of the displacement credit an exported kilowatt-hour earns in a slot.
     *
     * @param effectiveFeedInPrice the effective feed-in price of the slot, negative meaning the site pays to export
     * @return the credit fraction, {@code 1} for the full credit and {@code 0} for none
     */
    double creditFactorAt(double effectiveFeedInPrice);

    /**
     * Returns the id this rule is selected by in the configuration.
     *
     * @return the rule id, the simple class name unless overridden
     */
    default String getId() {
        return getClass().getSimpleName();
    }
}
