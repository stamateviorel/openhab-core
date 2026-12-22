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
package org.openhab.core.energy.forecast.internal;

import java.util.Optional;
import java.util.Set;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.energy.forecast.ForecastPlaneCondition;
import org.openhab.core.energy.forecast.ForecastSeries;

/**
 * The result of a demand derivation: the series, if one could be computed, and the conditions that explain why not.
 *
 * @param series the derived series, or empty where the inputs or parameters did not allow one
 * @param conditions what is reported about this derivation
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public record DerivedDemand(Optional<ForecastSeries> series, Set<ForecastPlaneCondition> conditions) {

    /**
     * Takes a defensive immutable copy of the conditions.
     */
    public DerivedDemand {
        conditions = Set.copyOf(conditions);
    }

    /**
     * Returns an answer carrying no series.
     *
     * @param conditions why there is none
     * @return the answer
     */
    public static DerivedDemand none(Set<ForecastPlaneCondition> conditions) {
        return new DerivedDemand(Optional.empty(), conditions);
    }

    /**
     * Tells whether a series was derived.
     *
     * @return {@code true} if there is a series
     */
    public boolean isPresent() {
        return series.isPresent();
    }
}
