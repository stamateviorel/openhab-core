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

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.openhab.core.energy.EnergyLevel.*;

import java.time.Instant;
import java.util.List;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.openhab.core.energy.EnergyLevel;
import org.openhab.core.energy.level.LevelPercentiles;
import org.openhab.core.energy.level.PlannedLevelSchedule;
import org.openhab.core.energy.window.SeriesSense;
import org.openhab.core.energy.window.SlotSeries;

/**
 * The bands the percentile derivation gives to a series, in both senses.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class PercentileLevelDerivationTest {

    private static final Instant START = Instant.parse("2026-07-01T00:00:00Z");

    private final PercentileLevelDerivation derivation = new PercentileLevelDerivation(
            LevelPercentiles.of(0.1, 0.2, 0.2));

    private static List<EnergyLevel> levels(PlannedLevelSchedule schedule) {
        return schedule.entries().stream().map(PlannedLevelSchedule.PlannedLevel::level).toList();
    }

    @Test
    public void theLowestValuesOfAPriceSeriesAreTheBestBands() {
        SlotSeries prices = SlotSeries.hourly(START, 5, 1, 9, 3, 7, 2, 10, 4, 8, 6);

        assertThat(levels(derivation.derive(prices)), is(List.of(NORMAL, OVERCAPACITY, BLOCKED, ENCOURAGED, NORMAL,
                ENCOURAGED, BLOCKED, NORMAL, NORMAL, NORMAL)));
    }

    @Test
    public void theHighestValuesOfAHigherIsBetterSeriesAreTheBestBands() {
        SlotSeries score = SlotSeries.hourly(START, 5, 1, 9, 3, 7, 2, 10, 4, 8, 6)
                .withSense(SeriesSense.HIGHER_IS_BETTER);

        assertThat(levels(derivation.derive(score)), is(List.of(NORMAL, BLOCKED, ENCOURAGED, NORMAL, NORMAL, BLOCKED,
                OVERCAPACITY, NORMAL, ENCOURAGED, NORMAL)));
    }
}
