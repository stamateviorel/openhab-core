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

import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import org.eclipse.jdt.annotation.NonNullByDefault;

/**
 * Resolves forecasts by {@link ForecastRole}, independent of which source produces them.
 * Sources are ordered by the site's preferred source, then {@code service.ranking}, then source id.
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public interface ForecastRegistry {

    /**
     * Returns the forecast currently in force for a role.
     *
     * @param role the role
     * @return the series, or empty when no registered source has one
     */
    Optional<ForecastSeries> getSeries(ForecastRole role);

    /**
     * Returns the forecast of one source of a role, whether or not that source is the one in force.
     *
     * @param role the role
     * @param sourceId the id of the source
     * @return the series, or empty when the role has no such source or the source has no series
     */
    Optional<ForecastSeries> getSeries(ForecastRole role, String sourceId);

    /**
     * Returns the forecast of a role that reaches furthest, also when it has ended. {@link #getSeries(ForecastRole)}
     * does not hand out a forecast that says nothing about what is to come; this is for a reader that looks back at
     * the hours it covered.
     *
     * @param role the role
     * @return the series, or empty when no registered source has one
     */
    default Optional<ForecastSeries> getLastSeries(ForecastRole role) {
        return getSourceIds(role).stream().map(sourceId -> getSeries(role, sourceId)).flatMap(Optional::stream)
                .max(Comparator.comparing(series -> series.values().end()));
    }

    /**
     * Returns the ids of every source registered for a role, in resolution order.
     *
     * @param role the role
     * @return the source ids, empty when nothing is registered for the role
     */
    List<String> getSourceIds(ForecastRole role);

    /**
     * Returns the id of the source the last answer for a role came from.
     *
     * @param role the role
     * @return the source id, or empty when the role has not been answered
     */
    Optional<String> getAnsweringSourceId(ForecastRole role);

    /**
     * Returns the conditions currently reported for a role.
     *
     * @param role the role
     * @return the conditions, possibly empty
     */
    Set<ForecastPlaneCondition> getConditions(ForecastRole role);

    /**
     * Returns the conditions currently reported across all roles.
     *
     * @return the conditions, possibly empty
     */
    Set<ForecastPlaneCondition> getConditions();
}
