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
import org.openhab.core.energy.window.SeriesSense;

/**
 * Which way the kilowatt-hour a price values is flowing. Feed-in is a separate series because it can be negative while
 * the consumption price is positive.
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public enum PriceDirection {

    /** The price of a kilowatt-hour taken from the grid; enters a cost with a positive sign. */
    CONSUMPTION(1, SeriesSense.LOWER_IS_BETTER),

    /** The price of a kilowatt-hour delivered to the grid; enters a cost with a negative sign. */
    FEED_IN(-1, SeriesSense.HIGHER_IS_BETTER);

    private final int costSign;
    private final SeriesSense sense;

    PriceDirection(int costSign, SeriesSense sense) {
        this.costSign = costSign;
        this.sense = sense;
    }

    /**
     * Returns the sign this direction contributes to a cost.
     *
     * @return {@code +1} for consumption, {@code -1} for feed-in
     */
    public int costSign() {
        return costSign;
    }

    /**
     * Returns which end of a series of this direction a window search should prefer.
     *
     * @return the sense a series of this direction carries by default
     */
    public SeriesSense sense() {
        return sense;
    }
}
