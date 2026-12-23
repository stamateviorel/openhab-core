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
package org.openhab.core.energy.window;

import org.eclipse.jdt.annotation.NonNullByDefault;

/**
 * Which direction is the good one on a series, so that one ranking and window search serves prices, carbon intensity
 * and production forecasts alike.
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public enum SeriesSense {

    /**
     * A lower value is the better one: a price, a carbon intensity, a grid tariff.
     */
    LOWER_IS_BETTER,

    /**
     * A higher value is the better one: a photovoltaic production forecast, a green-share series, an available
     * surplus.
     */
    HIGHER_IS_BETTER
}
