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
import java.util.Collections;
import java.util.List;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.energy.EnergyLevel;
import org.openhab.core.energy.level.LevelCounts;
import org.openhab.core.energy.level.LevelDerivation;
import org.openhab.core.energy.level.PlannedLevelSchedule;
import org.openhab.core.energy.window.SlotSeries;

/**
 * The fixed-count derivation: the cheapest slots become {@code OVERCAPACITY}, the next {@code ENCOURAGED}, the most
 * expensive {@code BLOCKED}, the rest {@code NORMAL}. Ties are ordered by the earlier slot; if the counts exceed the
 * series length, {@code BLOCKED} takes only what the cheaper levels leave.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class FixedCountLevelDerivation implements LevelDerivation {

    private final LevelCounts counts;

    /**
     * Creates the derivation.
     *
     * @param counts how many slots each non-normal level gets
     */
    public FixedCountLevelDerivation(LevelCounts counts) {
        this.counts = counts;
    }

    @Override
    public PlannedLevelSchedule derive(SlotSeries series) {
        int slotCount = series.size();
        List<Integer> ranked = series.rankedIndices();
        List<EnergyLevel> levels = new ArrayList<>(Collections.nCopies(slotCount, EnergyLevel.NORMAL));

        int overcapacity = Math.min(counts.overcapacitySlots(), slotCount);
        int encouraged = Math.min(counts.encouragedSlots(), slotCount - overcapacity);
        int blocked = Math.min(counts.blockedSlots(), slotCount - overcapacity - encouraged);

        for (int rank = 0; rank < overcapacity; rank++) {
            levels.set(ranked.get(rank), EnergyLevel.OVERCAPACITY);
        }
        for (int rank = overcapacity; rank < overcapacity + encouraged; rank++) {
            levels.set(ranked.get(rank), EnergyLevel.ENCOURAGED);
        }
        for (int rank = slotCount - blocked; rank < slotCount; rank++) {
            levels.set(ranked.get(rank), EnergyLevel.BLOCKED);
        }
        return LevelSchedules.build(series, levels);
    }

    /**
     * Returns the configured counts.
     *
     * @return the slot counts this derivation applies
     */
    public LevelCounts counts() {
        return counts;
    }

    @Override
    public String toString() {
        return "FixedCountLevelDerivation[" + counts + "]";
    }
}
