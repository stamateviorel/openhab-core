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
package org.openhab.core.energy.forecast;

import java.util.Optional;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.energy.engine.spi.EnergySeriesSource;

/**
 * A producer of a forecast for one {@link ForecastRole}: a solar-forecast service, a weather binding, a script.
 * Consumers read forecasts through {@link ForecastRegistry}, never from a source directly. Sources are ordered by
 * {@link #getServiceRanking()}, higher first, unless the site names a preferred source.
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public interface ForecastSeriesSource extends EnergySeriesSource<ForecastSeries> {

    /**
     * Returns what this source forecasts.
     *
     * @return the role of its series
     */
    ForecastRole getRole();

    /**
     * Returns the forecast as it stands now.
     * <p>
     * Empty means the source has nothing yet. A source whose data is stale should still return it: the registry
     * holds it against the configured maximum age, prefers another source of the role whose run is young enough, and
     * falls back to the stale one, reported as such, when there is none. A series whose last slot has ended is not
     * handed out.
     *
     * @return the current forecast, or empty when this source has none
     */
    @Override
    Optional<ForecastSeries> getSeries();

    /**
     * Returns whether this source can forecast anything on this site at all. A derivation whose input nobody
     * forecasts cannot, and a role served only by such sources is treated as not installed rather than failing.
     *
     * @return {@code false} when the source has no way to produce a forecast here
     */
    default boolean isInstalled() {
        return true;
    }
}
