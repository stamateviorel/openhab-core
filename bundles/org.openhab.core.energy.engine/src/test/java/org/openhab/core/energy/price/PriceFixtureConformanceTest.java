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
package org.openhab.core.energy.price;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.openhab.core.energy.level.FixtureCsv;
import org.openhab.core.energy.window.Slot;
import org.openhab.core.energy.window.SlotSelection;
import org.openhab.core.energy.window.SlotSeries;
import org.openhab.core.energy.window.selection.SelectionStrategy;

/**
 * The price plane's conformance gate: the day-ahead vector, read through the <em>typed</em> price series rather than
 * through a bare list of doubles, must produce the same answers the level plane already produces.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class PriceFixtureConformanceTest {

    private static final ZoneId MARKET_ZONE = ZoneId.of("CET");
    private static final String PLANNED_LEVELS = "/fixtures/expected-planned-levels.csv";
    private static final String HEATING_CONTROL = "/fixtures/expected-heating-control.csv";
    private static final String BOILER_CONTROL = "/fixtures/expected-boiler-control.csv";

    /** Reads the day-ahead vector as a typed consumption-price series. */
    private static EnergyPriceSeries fixture() {
        List<FixtureCsv.Row> rows = FixtureCsv.read("/fixtures/dayahead-prices.csv");
        List<Slot> slots = new ArrayList<>(rows.size());
        for (int i = 0; i < rows.size(); i++) {
            FixtureCsv.Row row = rows.get(i);
            Instant end = i + 1 < rows.size() ? rows.get(i + 1).timestamp()
                    : row.timestamp().plus(Duration.between(rows.get(i - 1).timestamp(), row.timestamp()));
            slots.add(new Slot(row.timestamp(), end, row.value()));
        }
        return new EnergyPriceSeries(new SlotSeries(slots, PriceDirection.CONSUMPTION.sense()),
                EnergyPriceUnits.currency("EUR"), EnergyPriceUnits.defaultEnergyUnit(), MARKET_ZONE,
                PriceDirection.CONSUMPTION);
    }

    @Test
    public void theFixtureDayIsTheCetCalendarDayAndNotTheUtcOne() {
        EnergyPriceSeries prices = fixture();

        assertThat(prices.deliveryDay(), is(LocalDate.of(2023, 3, 24)));
        assertThat(prices.coversWholeDeliveryDay(), is(true));
        // the same instants under UTC name the day before, which is what makes the market zone load-bearing
        assertThat(prices.start().atZone(ZoneOffset.UTC).toLocalDate(), is(LocalDate.of(2023, 3, 23)));
        assertThat(prices.end().atZone(ZoneOffset.UTC).toLocalDate(), is(LocalDate.of(2023, 3, 24)));
    }

    @Test
    public void theSharedWindowCalculationReproducesTheHeatingVectorThroughTheTypedSeries() {
        EnergyPriceSeries prices = fixture();

        SlotSelection heating = SelectionStrategy.cheapestSlots().select(prices.values(), 8);

        assertSelectionMatches(heating, prices, HEATING_CONTROL);
    }

    @Test
    public void theSharedWindowCalculationReproducesTheBoilerVectorThroughTheTypedSeries() {
        EnergyPriceSeries prices = fixture();
        SelectionStrategy strategy = SelectionStrategy.cheapestSlots();

        SlotSelection heating = strategy.select(prices.values(), 8);
        SlotSelection boiler = strategy.select(prices.values(), 3, heating);

        assertSelectionMatches(boiler, prices, BOILER_CONTROL);
        for (Integer slot : boiler.indices()) {
            assertThat("the boiler must not share a slot with the heating", heating.contains(slot), is(false));
        }
    }

    @Test
    public void theTypedSeriesAndTheBareOneGiveTheIdenticalAnswer() {
        SlotSeries bare = FixtureCsv.prices();
        EnergyPriceSeries typed = fixture();

        for (int count = 1; count <= bare.size(); count++) {
            assertThat("selection of " + count + " slots",
                    SelectionStrategy.cheapestSlots().select(typed.values(), count),
                    is(SelectionStrategy.cheapestSlots().select(bare, count)));
        }
        assertThat(SelectionStrategy.consecutiveWindow().selectForDuration(typed.values(), Duration.ofHours(3)),
                is(SelectionStrategy.consecutiveWindow().selectForDuration(bare, Duration.ofHours(3))));
    }

    @Test
    public void theMostExpensiveSelectionIsTheBlockedBandOfTheLevelFixture() {
        EnergyPriceSeries prices = fixture();

        SlotSelection dearest = SelectionStrategy.worstSlots().select(prices.values(), 4);

        List<Integer> blocked = new ArrayList<>();
        List<FixtureCsv.Row> levels = FixtureCsv.read(PLANNED_LEVELS);
        for (int slot = 0; slot < levels.size(); slot++) {
            if (levels.get(slot).value() == 0) {
                blocked.add(slot);
            }
        }
        assertThat("the level fixture must contain a blocked band for this to prove anything", blocked, hasSize(4));
        assertThat(dearest.indices(), is(blocked));
    }

    @Test
    public void theCheapestAndTheMostExpensiveSelectionsArePartitionsOfTheSameDay() {
        EnergyPriceSeries prices = fixture();

        SlotSelection cheapest = SelectionStrategy.cheapestSlots().select(prices.values(), 12);
        SlotSelection dearest = SelectionStrategy.worstSlots().select(prices.values(), 12);

        assertThat(cheapest.union(dearest).size(), is(prices.size()));
        for (Integer slot : cheapest.indices()) {
            assertThat(dearest.contains(slot), is(false));
        }
    }

    @Test
    public void aTieGoesToTheEarlierSlotInBothDirections() {
        EnergyPriceSeries prices = fixture();
        List<Slot> tied = new ArrayList<>(prices.values().slots());
        // slots 13 and 23 already hold the two lowest prices; make them equal, and the same for the two highest
        tied.set(13, new Slot(tied.get(13).start(), tied.get(13).end(), 1.0));
        tied.set(23, new Slot(tied.get(23).start(), tied.get(23).end(), 1.0));
        tied.set(8, new Slot(tied.get(8).start(), tied.get(8).end(), 9.0));
        tied.set(9, new Slot(tied.get(9).start(), tied.get(9).end(), 9.0));
        EnergyPriceSeries withTies = prices.withValues(new SlotSeries(tied, prices.values().sense()));

        assertThat(SelectionStrategy.cheapestSlots().select(withTies.values(), 1).indices(), is(List.of(13)));
        assertThat(SelectionStrategy.worstSlots().select(withTies.values(), 1).indices(), is(List.of(8)));
        // and asking for both of a tied pair returns both, so the tie-break orders rather than excludes
        assertThat(SelectionStrategy.cheapestSlots().select(withTies.values(), 2).indices(), is(List.of(13, 23)));
    }

    @Test
    public void aDayWhoseEveryPriceIsNegativeRanksInReverseAndIsNeverClamped() {
        EnergyPriceSeries prices = fixture();

        EnergyPriceSeries negated = prices.scaledBy(-1)
                .withValues(prices.scaledBy(-1).values().withSense(prices.values().sense()));

        for (int slot = 0; slot < negated.size(); slot++) {
            assertThat("nothing may be clamped at zero", negated.values().valueAt(slot), lessThan(0.0));
        }
        assertThat(SelectionStrategy.cheapestSlots().select(negated.values(), 8).indices(),
                is(SelectionStrategy.worstSlots().select(prices.values(), 8).indices()));
        // and the most negative total wins: the chosen window really is the day's cheapest under the signed values
        assertThat(SelectionStrategy.cheapestSlots().select(negated.values(), 1).indices(),
                is(SelectionStrategy.worstSlots().select(prices.values(), 1).indices()));
    }

    @Test
    public void vatAndAFixedFeeChangeEveryPriceAndNoSelection() throws PriceCompositionException {
        EnergyPriceSeries raw = fixture();

        EnergyPriceSeries effective = GridPriceProvider.of("test", new PriceAdjustment.Vat(24),
                new PriceAdjustment.FixedFee(2.79, EnergyPriceUnits.defaultEnergyUnit())).apply(raw);

        for (int slot = 0; slot < raw.size(); slot++) {
            assertThat(effective.values().valueAt(slot), is(closeTo(raw.values().valueAt(slot) * 1.24 + 2.79, 1e-9)));
        }
        assertThat(SelectionStrategy.cheapestSlots().select(effective.values(), 8),
                is(SelectionStrategy.cheapestSlots().select(raw.values(), 8)));
    }

    /** Compares a selection against a control fixture slot by slot, in the ON/OFF shape those files carry. */
    private static void assertSelectionMatches(SlotSelection selection, EnergyPriceSeries prices, String resource) {
        List<FixtureCsv.Row> expected = FixtureCsv.read(resource);
        assertThat("the fixture and the series must describe the same day", expected, hasSize(prices.size()));
        List<Boolean> actual = selection.onOffFlags(prices.size());
        for (int slot = 0; slot < expected.size(); slot++) {
            FixtureCsv.Row row = expected.get(slot);
            assertThat("slot " + slot + " starting " + row.timestamp(), prices.slotAt(slot).start(),
                    is(row.timestamp()));
            assertThat("slot " + slot + " starting " + row.timestamp(), actual.get(slot), is(row.value() == 1));
        }
    }
}
