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
package org.openhab.core.energy.engine.spi;

import java.util.Optional;

import org.eclipse.jdt.annotation.NonNullByDefault;

/**
 * A place a time series comes from, whatever the series carries. Sources are registered as OSGi services and may
 * appear and disappear at any time. Of several sources for the same role the one with the highest
 * {@link #getServiceRanking() ranking} answers; a tie goes to the lowest {@link #getSourceId() source id}.
 *
 * @param <S> the typed series this source produces
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public interface EnergySeriesSource<S> {

    /** The ranking core's own sources register at, so any site-installed source outranks them. */
    int CORE_DEFAULT_RANKING = -2;

    /**
     * Returns the stable identity of this source, which a site names to select it and a report names to say which
     * source answered.
     *
     * @return the source id, never blank
     */
    String getSourceId();

    /**
     * Returns the precedence of this source among the candidates for the same role. Higher wins.
     *
     * @return the service ranking
     */
    default int getServiceRanking() {
        return 0;
    }

    /**
     * Returns the series this source currently offers, or empty when it has nothing to offer, e.g. before its
     * first fetch or after a failure. A source stays registered rather than unregistering to signal that.
     *
     * @return the series, or empty
     */
    Optional<S> getSeries();
}
