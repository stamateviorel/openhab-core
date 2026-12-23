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

import java.util.Optional;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.energy.engine.spi.EnergySeriesSource;

/**
 * A source of carbon data, such as a grid-intensity API. Sources are ranked by
 * {@link #getServiceRanking()}, higher winning, ties broken by source id.
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public interface CarbonSeriesSource extends EnergySeriesSource<CarbonSeries> {

    /**
     * Returns the carbon series as it stands now.
     *
     * @return the current series, or empty when the source has none (not started, or data stale)
     */
    @Override
    Optional<CarbonSeries> getSeries();
}
