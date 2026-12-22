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
package org.openhab.core.energy.forecast.store.internal;

import java.time.Instant;
import java.util.Optional;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.energy.forecast.ForecastRole;
import org.openhab.core.energy.forecast.ForecastSeries;

/**
 * A read-write prediction series that several writers share. The arithmetic of a layered write is decided by
 * {@link org.openhab.core.energy.forecast.store.internal.LayeredWritePlan} and carried out here against a modifiable
 * persistence
 * service; a site whose service cannot modify stored entries is refused. Layer identity is held in memory only, so a
 * restart forgets which layer wrote an entry (see
 * {@link org.openhab.core.energy.forecast.store.internal.LayeredWritePolicy}).
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public interface LayeredPredictionStore {

    /**
     * Applies one writer's values to a prediction series.
     * <p>
     * What happens where another layer holds an entry is the site's configured
     * {@link org.openhab.core.energy.forecast.store.internal.LayeredWritePolicy}; by default the newest write wins and
     * the
     * collision
     * is reported.
     *
     * @param itemName the Item carrying the prediction series
     * @param layer which writer this is
     * @param series the values to apply
     * @return what was written, what was refused, and what has to be reported
     */
    LayeredWriteReport apply(String itemName, SeriesLayer layer, ForecastSeries series);

    /**
     * Reads a prediction series back, composed with its constraint series where the site's policy keeps caps apart.
     *
     * @param itemName the Item carrying the prediction series
     * @param role what the series is about, which decides the unit it is read in
     * @param from the first instant of interest, inclusive
     * @param to the last instant of interest, inclusive, or {@code null} for everything stored after {@code from}
     * @return the series, or empty when the range holds no entry that can be read
     */
    Optional<ForecastSeries> read(String itemName, ForecastRole role, Instant from, @Nullable Instant to);

    /**
     * Reads what was stored of the series the site configured for a role, over a range that may lie in the past. The
     * value held at {@code from}, written before it, is included.
     *
     * @param role what the series is about
     * @param from the first instant of interest, inclusive
     * @param to the last instant of interest, inclusive
     * @return the series, or empty when the site configured no Item for the role or the range holds no entry
     */
    Optional<ForecastSeries> readConfigured(ForecastRole role, Instant from, Instant to);

    /**
     * Tells whether the site configured an Item for the series of a role.
     *
     * @param role what the series is about
     * @return {@code true} when {@link #readConfigured} has an Item to read
     */
    boolean isConfigured(ForecastRole role);
}
