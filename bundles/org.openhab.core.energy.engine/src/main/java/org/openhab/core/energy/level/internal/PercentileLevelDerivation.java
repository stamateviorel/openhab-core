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
package org.openhab.core.energy.level.internal;

import java.util.ArrayList;
import java.util.List;
import java.util.OptionalDouble;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.energy.EnergyLevel;
import org.openhab.core.energy.level.LevelDerivation;
import org.openhab.core.energy.level.LevelPercentiles;
import org.openhab.core.energy.level.PlannedLevelSchedule;
import org.openhab.core.energy.window.SeriesSense;
import org.openhab.core.energy.window.SlotSeries;

/**
 * The percentile derivation: thresholds are nearest-rank prices, so slots sharing a price share a level and a band
 * can come out wider than its nominal share. Cheap bands win over the blocked band where they overlap.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class PercentileLevelDerivation implements LevelDerivation {

    /** Guards the nearest-rank ceiling against a fraction landing a hair above a whole rank through rounding. */
    private static final double RANK_EPSILON = 1e-9;

    private final LevelPercentiles percentiles;

    /**
     * Creates the derivation.
     *
     * @param percentiles what share of the distribution each non-normal level gets
     */
    public PercentileLevelDerivation(LevelPercentiles percentiles) {
        this.percentiles = percentiles;
    }

    @Override
    public PlannedLevelSchedule derive(SlotSeries series) {
        int slotCount = series.size();
        // a cost is the value turned so that lower is better, whatever the sense of the series
        double sign = series.sense() == SeriesSense.LOWER_IS_BETTER ? 1 : -1;
        List<Double> ascendingPrices = new ArrayList<>(slotCount);
        for (Integer index : series.rankedIndices()) {
            ascendingPrices.add(sign * series.slotAt(index).value());
        }

        OptionalDouble overcapacityCeiling = lowerThreshold(ascendingPrices, percentiles.overcapacityFraction());
        OptionalDouble encouragedCeiling = lowerThreshold(ascendingPrices,
                percentiles.overcapacityFraction() + percentiles.encouragedFraction());
        OptionalDouble blockedFloor = upperThreshold(ascendingPrices, percentiles.blockedFraction());

        List<EnergyLevel> levels = new ArrayList<>(slotCount);
        for (int index = 0; index < slotCount; index++) {
            double price = sign * series.slotAt(index).value();
            if (isAtMost(price, overcapacityCeiling)) {
                levels.add(EnergyLevel.OVERCAPACITY);
            } else if (isAtMost(price, encouragedCeiling)) {
                levels.add(EnergyLevel.ENCOURAGED);
            } else if (isAtLeast(price, blockedFloor)) {
                levels.add(EnergyLevel.BLOCKED);
            } else {
                levels.add(EnergyLevel.NORMAL);
            }
        }
        return LevelSchedules.build(series, levels);
    }

    /** Returns the price at the given quantile counted from the cheap end, or empty for a zero fraction. */
    private static OptionalDouble lowerThreshold(List<Double> ascendingPrices, double fraction) {
        if (fraction <= 0) {
            return OptionalDouble.empty();
        }
        int rank = nearestRank(ascendingPrices.size(), fraction);
        return OptionalDouble.of(ascendingPrices.get(rank - 1));
    }

    /** Returns the price at the given quantile counted from the expensive end, or empty for a zero fraction. */
    private static OptionalDouble upperThreshold(List<Double> ascendingPrices, double fraction) {
        if (fraction <= 0) {
            return OptionalDouble.empty();
        }
        int rank = nearestRank(ascendingPrices.size(), fraction);
        return OptionalDouble.of(ascendingPrices.get(ascendingPrices.size() - rank));
    }

    private static int nearestRank(int slotCount, double fraction) {
        int rank = (int) Math.ceil(fraction * slotCount - RANK_EPSILON);
        return Math.min(Math.max(rank, 1), slotCount);
    }

    private static boolean isAtMost(double price, OptionalDouble threshold) {
        return threshold.isPresent() && price <= threshold.getAsDouble();
    }

    private static boolean isAtLeast(double price, OptionalDouble threshold) {
        return threshold.isPresent() && price >= threshold.getAsDouble();
    }

    /**
     * Returns the configured fractions.
     *
     * @return the percentile fractions this derivation applies
     */
    public LevelPercentiles percentiles() {
        return percentiles;
    }

    @Override
    public String toString() {
        return "PercentileLevelDerivation[" + percentiles + "]";
    }
}
