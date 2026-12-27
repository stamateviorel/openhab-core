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

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;

import java.time.Instant;
import java.util.List;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.openhab.core.energy.EnergyLevel;
import org.openhab.core.energy.level.PlannedLevelSchedule.PlannedLevel;
import org.openhab.core.energy.window.SlotSelection;
import org.openhab.core.energy.window.SlotSeries;
import org.openhab.core.energy.window.selection.SelectionStrategy;

/**
 * The conformance gate: the three acceptance vectors of the {@code energy-levels} capability, reproduced slot by slot.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class LevelFixtureConformanceTest {

    private static final String PLANNED_LEVELS = "/fixtures/expected-planned-levels.csv";
    private static final String HEATING_CONTROL = "/fixtures/expected-heating-control.csv";
    private static final String BOILER_CONTROL = "/fixtures/expected-boiler-control.csv";

    @Test
    public void fixedCountDerivationReproducesThePlannedLevelFixture() {
        SlotSeries series = FixtureCsv.prices();

        PlannedLevelSchedule schedule = LevelDerivation.fixedCounts(LevelCounts.of(4, 4, 4)).derive(series);

        assertScheduleMatches(schedule, PLANNED_LEVELS);
    }

    @Test
    public void cheapestSlotsSelectionReproducesTheHeatingFixture() {
        SlotSeries series = FixtureCsv.prices();

        SlotSelection heating = SelectionStrategy.cheapestSlots().select(series, 8);

        assertSelectionMatches(heating, series, HEATING_CONTROL);
    }

    @Test
    public void cheapestSlotsSelectionReproducesTheBoilerFixtureWithoutOverlappingHeating() {
        SlotSeries series = FixtureCsv.prices();
        SelectionStrategy strategy = SelectionStrategy.cheapestSlots();
        SlotSelection heating = strategy.select(series, 8);

        SlotSelection boiler = strategy.select(series, 3, heating);

        assertSelectionMatches(boiler, series, BOILER_CONTROL);
        for (Integer index : boiler.indices()) {
            assertThat("boiler slot " + index + " overlaps the heating schedule", heating.contains(index), is(false));
        }
    }

    @Test
    public void percentileDerivationAgreesWithFixedCountsOnTheTieFreeFixture() {
        SlotSeries series = FixtureCsv.prices();

        PlannedLevelSchedule schedule = LevelDerivation.percentiles(LevelPercentiles.of(4.0 / 24, 4.0 / 24, 4.0 / 24))
                .derive(series);

        assertScheduleMatches(schedule, PLANNED_LEVELS);
    }

    @Test
    public void theHeatingFixtureIsExactlyTheTwoCheapBandsOfTheLevelFixture() {
        SlotSeries series = FixtureCsv.prices();
        PlannedLevelSchedule schedule = LevelDerivation.fixedCounts(LevelCounts.of(4, 4, 4)).derive(series);

        SlotSelection cheapBands = schedule.slotsAt(EnergyLevel.OVERCAPACITY)
                .union(schedule.slotsAt(EnergyLevel.ENCOURAGED));

        assertSelectionMatches(cheapBands, series, HEATING_CONTROL);
    }

    private static void assertScheduleMatches(PlannedLevelSchedule schedule, String fixture) {
        List<FixtureCsv.Row> expected = FixtureCsv.read(fixture);
        assertThat("slot count of " + fixture, schedule.size(), is(expected.size()));
        for (int i = 0; i < expected.size(); i++) {
            FixtureCsv.Row row = expected.get(i);
            PlannedLevel entry = schedule.entries().get(i);
            assertThat("slot " + i + " start", entry.start(), is(row.timestamp()));
            assertThat("level at " + row.timestamp(), entry.level().code(), is((int) row.value()));
        }
    }

    private static void assertSelectionMatches(SlotSelection selection, SlotSeries series, String fixture) {
        List<FixtureCsv.Row> expected = FixtureCsv.read(fixture);
        assertThat("slot count of " + fixture, series.size(), is(expected.size()));
        for (int i = 0; i < expected.size(); i++) {
            FixtureCsv.Row row = expected.get(i);
            Instant slotStart = series.slotAt(i).start();
            assertThat("slot " + i + " start", slotStart, is(row.timestamp()));
            boolean expectedOn = row.value() != 0;
            assertThat("switch state at " + row.timestamp(), selection.contains(i), is(expectedOn));
        }
    }
}
