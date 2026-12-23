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
 * What a price series is, which lets a site pick sources without naming an implementation.
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public enum PriceRole {

    /** The wholesale or day-ahead market price. */
    SPOT,

    /** What the grid operator charges for transporting the energy. */
    GRID_TARIFF,

    /** Energy taxes, levies and fixed per-kilowatt-hour fees. */
    TAXES_AND_FEES,

    /** The price paid for energy delivered to the grid. */
    FEED_IN,

    /** The complete price of an imported kilowatt-hour. Not a component; used only when no components are composed. */
    CONSUMPTION,

    /** A component that no other role describes; told apart by its id. */
    OTHER
}
