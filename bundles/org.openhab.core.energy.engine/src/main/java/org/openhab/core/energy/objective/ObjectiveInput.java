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
package org.openhab.core.energy.objective;

import org.eclipse.jdt.annotation.NonNullByDefault;

/**
 * A series an objective may rank on.
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public enum ObjectiveInput {

    /** The all-in price of a kilowatt-hour drawn from the grid. */
    CONSUMPTION_PRICE,

    /** The all-in price of a kilowatt-hour exported to the grid. */
    FEED_IN_PRICE,

    /** The carbon content of grid electricity, an intensity or a renewable share. */
    CARBON,

    /** The expected surplus per slot, in watts. */
    SURPLUS_FORECAST
}
