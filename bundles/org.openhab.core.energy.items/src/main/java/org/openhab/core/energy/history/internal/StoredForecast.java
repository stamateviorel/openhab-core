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
package org.openhab.core.energy.history.internal;

import java.time.Instant;
import java.util.Optional;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.energy.forecast.ForecastSeries;

/**
 * Reads the solar forecast as it was stored, for a range that may lie in the past.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
@FunctionalInterface
interface StoredForecast {

    /** Returns the stored series over the range, with the value in force at {@code from}, or empty. */
    Optional<ForecastSeries> read(Instant from, Instant to);

    /** Tells whether a forecast should be there to read, which is when the site named an Item for it. */
    default boolean expected() {
        return true;
    }
}
