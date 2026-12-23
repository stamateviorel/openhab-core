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
package org.openhab.core.energy.level;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.energy.level.internal.FixedCountLevelDerivation;
import org.openhab.core.energy.level.internal.PercentileLevelDerivation;
import org.openhab.core.energy.level.internal.SeasonalLevelDerivation;
import org.openhab.core.energy.window.SlotSeries;

/**
 * Turns a price series into a planned level schedule, before any live escalation. Implementations are pure: no
 * clock, no state.
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public interface LevelDerivation {

    /**
     * Classifies every slot of the given series.
     *
     * @param series the price series to classify
     * @return one planned level per slot, in the series' chronological order
     */
    PlannedLevelSchedule derive(SlotSeries series);

    /**
     * Returns the fixed-count derivation: the {@code n} cheapest slots become {@code OVERCAPACITY}, the next
     * {@code m} {@code ENCOURAGED}, the {@code k} most expensive {@code BLOCKED} and the rest {@code NORMAL}.
     *
     * @param counts how many slots each non-normal level gets
     * @return the derivation
     */
    static LevelDerivation fixedCounts(LevelCounts counts) {
        return new FixedCountLevelDerivation(counts);
    }

    /**
     * Returns the percentile derivation: level boundaries are price thresholds at the given quantiles of the series,
     * so slots at an identical price share a level.
     *
     * @param percentiles what share of the distribution each non-normal level gets
     * @return the derivation
     */
    static LevelDerivation percentiles(LevelPercentiles percentiles) {
        return new PercentileLevelDerivation(percentiles);
    }

    /**
     * Returns a derivation that picks another derivation by the date of the series.
     *
     * @param parameters the seasons, their derivations and the fallback outside them
     * @return the derivation
     */
    static LevelDerivation seasonal(SeasonalParameters parameters) {
        return new SeasonalLevelDerivation(parameters);
    }
}
