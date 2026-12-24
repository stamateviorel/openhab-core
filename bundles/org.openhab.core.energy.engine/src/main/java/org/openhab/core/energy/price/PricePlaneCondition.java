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
 * Something the price plane cannot do, reported so a status page can show it. None stops the engine.
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public enum PricePlaneCondition {

    /** No source has published a series for a role the composition includes. */
    NO_SOURCE,

    /** The composition includes no component, so there is nothing to sum. */
    COMPOSITION_UNCONFIGURED,

    /** Two components are denominated in different currencies; no conversion is attempted. */
    CURRENCY_MISMATCH,

    /** Two components carry different market zones, so the composed series has no delivery day. */
    MARKET_ZONE_MISMATCH,

    /** A component values energy in the other direction from the composition. */
    DIRECTION_MISMATCH,

    /** The components cannot be aligned under the configured alignment; only the strict alignment raises this. */
    UNALIGNABLE,

    /** The components do not overlap in time. */
    NO_COMMON_TIME,

    /** A tariff calendar was asked to cover a span it cannot reasonably enumerate. */
    TARIFF_SPAN_TOO_LONG
}
