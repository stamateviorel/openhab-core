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
package org.openhab.core.energy.metering.internal;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.closeTo;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.junit.jupiter.api.Test;
import org.openhab.core.energy.metering.internal.MeterDeclaration.Reading;
import org.openhab.core.energy.metering.internal.MeterUsageCalculator.Span;
import org.openhab.core.library.types.DecimalType;
import org.openhab.core.library.types.QuantityType;
import org.openhab.core.library.unit.SIUnits;
import org.openhab.core.library.unit.Units;
import org.openhab.core.types.State;
import org.openhab.core.types.UnDefType;

/**
 * Tests how the use of a meter is worked out of its readings.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class MeterUsageCalculatorTest {

    private static final Instant NOW = Instant.parse("2026-03-10T12:00:00Z");

    private static final MeterDeclaration GAS = new MeterDeclaration("Gas", "Gas", "gas", Reading.COUNTER,
            SIUnits.CUBIC_METRE, SIUnits.CUBIC_METRE, 1.5, null);

    private static final MeterDeclaration FLOW = new MeterDeclaration("Flow", "Water", "water", Reading.FLOW,
            Units.LITRE_PER_MINUTE, Units.LITRE, null, "Water_Price");

    private final InMemoryPersistence store = new InMemoryPersistence();
    private final Map<String, State> states = new HashMap<>();
    private final MeterUsageCalculator calculator = new MeterUsageCalculator(
            new PersistenceMeterReadings(store, ZoneOffset.UTC), states::get);

    private static Span span(String start, String end) {
        return new Span(Instant.parse(start), Instant.parse(end));
    }

    private static State cubicMetres(double value) {
        return new QuantityType<>(value, SIUnits.CUBIC_METRE);
    }

    private static State litresPerMinute(double value) {
        return new QuantityType<>(value, Units.LITRE_PER_MINUTE);
    }

    @Test
    public void aCounterCountsTheDifferenceBetweenTheEdgesOfASpan() {
        store.put("Gas", "2026-03-08T23:50:00Z", cubicMetres(100)).put("Gas", "2026-03-09T12:00:00Z", cubicMetres(101))
                .put("Gas", "2026-03-09T23:55:00Z", cubicMetres(103))
                .put("Gas", "2026-03-10T11:00:00Z", cubicMetres(104));
        states.put("Gas", cubicMetres(104.5));

        double[] usage = calculator.usage(GAS, List.of(span("2026-03-09T00:00:00Z", "2026-03-10T00:00:00Z"),
                span("2026-03-10T00:00:00Z", NOW.toString())), NOW);

        assertThat(usage[0], is(closeTo(3, 1e-9)));
        // up to the present the Item itself is fresher than what was persisted last
        assertThat(usage[1], is(closeTo(1.5, 1e-9)));
    }

    @Test
    public void aCounterAsksOncePerEdgeHoweverManySpansShareIt() {
        store.put("Gas", "2026-03-01T00:00:00Z", cubicMetres(10));
        states.put("Gas", cubicMetres(20));

        calculator.usage(GAS,
                List.of(span("2026-03-07T00:00:00Z", "2026-03-08T00:00:00Z"),
                        span("2026-03-08T00:00:00Z", "2026-03-09T00:00:00Z"),
                        span("2026-03-09T00:00:00Z", "2026-03-10T00:00:00Z")),
                NOW);

        assertThat(store.queries, is(4));
    }

    @Test
    public void aMeterAddedInsideASpanCountsFromItsFirstReading() {
        store.put("Gas", "2026-03-09T08:00:00Z", cubicMetres(5)).put("Gas", "2026-03-09T20:00:00Z", cubicMetres(7));

        double[] usage = calculator.usage(GAS, List.of(span("2026-03-08T00:00:00Z", "2026-03-09T00:00:00Z"),
                span("2026-03-09T00:00:00Z", "2026-03-10T00:00:00Z")), NOW);

        assertThat(Double.isNaN(usage[0]), is(true));
        assertThat(usage[1], is(closeTo(2, 1e-9)));
    }

    @Test
    public void aCounterThatBeganAgainCountsFromZero() {
        store.put("Gas", "2026-03-08T23:00:00Z", cubicMetres(500)).put("Gas", "2026-03-09T23:00:00Z", cubicMetres(4));

        double[] usage = calculator.usage(GAS, List.of(span("2026-03-09T00:00:00Z", "2026-03-10T00:00:00Z")), NOW);

        assertThat(usage[0], is(closeTo(4, 1e-9)));
    }

    @Test
    public void aCounterThatWasCorrectedDownwardsALittleCountsNothing() {
        store.put("Gas", "2026-03-08T23:00:00Z", cubicMetres(500)).put("Gas", "2026-03-09T23:00:00Z",
                cubicMetres(499.8));

        double[] usage = calculator.usage(GAS, List.of(span("2026-03-09T00:00:00Z", "2026-03-10T00:00:00Z")), NOW);

        assertThat(usage[0], is(0.0));
    }

    @Test
    public void aCounterIsConvertedToTheUnitOfTheMeter() {
        MeterDeclaration litres = new MeterDeclaration("Gas", "Gas", "gas", Reading.COUNTER, SIUnits.CUBIC_METRE,
                Units.LITRE, null, null);
        store.put("Gas", "2026-03-08T23:00:00Z", cubicMetres(1)).put("Gas", "2026-03-09T23:00:00Z",
                new DecimalType(1.25));

        double[] usage = calculator.usage(litres, List.of(span("2026-03-09T00:00:00Z", "2026-03-10T00:00:00Z")), NOW);

        // a service that hands back a bare number means the unit of the Item
        assertThat(usage[0], is(closeTo(250, 1e-6)));
    }

    @Test
    public void anUndefinedReadingBeforeASpanIsSteppedOver() {
        store.put("Gas", "2026-03-08T23:00:00Z", UnDefType.UNDEF).put("Gas", "2026-03-09T23:00:00Z", cubicMetres(3));

        double[] usage = calculator.usage(GAS, List.of(span("2026-03-09T00:00:00Z", "2026-03-10T00:00:00Z")), NOW);

        assertThat(usage[0], is(closeTo(0, 1e-9)));
    }

    @Test
    public void aFlowIsAddedUpWithEachReadingHoldingUntilTheNext() {
        // 6 l/min from 23:30 the day before, 12 l/min from 00:30, nothing from 01:00
        store.put("Flow", "2026-03-08T23:30:00Z", litresPerMinute(6))
                .put("Flow", "2026-03-09T00:30:00Z", litresPerMinute(12))
                .put("Flow", "2026-03-09T01:00:00Z", litresPerMinute(0));

        double[] usage = calculator.usage(FLOW, List.of(span("2026-03-09T00:00:00Z", "2026-03-09T01:00:00Z"),
                span("2026-03-09T01:00:00Z", "2026-03-09T02:00:00Z")), NOW);

        assertThat(usage[0], is(closeTo(6 * 30 + 12 * 30, 1e-6)));
        assertThat(usage[1], is(closeTo(0, 1e-9)));
    }

    @Test
    public void aFlowWithNoReadingYetTellsNothingForThatSpan() {
        store.put("Flow", "2026-03-09T01:30:00Z", litresPerMinute(2));

        double[] usage = calculator.usage(FLOW, List.of(span("2026-03-09T00:00:00Z", "2026-03-09T01:00:00Z"),
                span("2026-03-09T01:00:00Z", "2026-03-09T02:00:00Z")), NOW);

        assertThat(Double.isNaN(usage[0]), is(true));
        assertThat(usage[1], is(closeTo(60, 1e-6)));
    }

    @Test
    public void tooManyReadingsOfAFlowAreRefused() {
        MeterReadings endless = new MeterReadings() {
            @Override
            public @Nullable State at(String itemName, Instant moment) {
                return null;
            }

            @Override
            public @Nullable State firstIn(String itemName, Instant from, Instant to) {
                return null;
            }

            @Override
            public void forEach(String itemName, Instant from, Instant to, BiConsumer<Instant, State> consumer) {
                throw new IllegalArgumentException(itemName + " has too many persisted values in the range");
            }
        };

        assertThrows(IllegalArgumentException.class, () -> new MeterUsageCalculator(endless, states::get).usage(FLOW,
                List.of(span("2026-03-09T00:00:00Z", "2026-03-09T01:00:00Z")), NOW));
    }

    @Test
    public void theFixedPriceIsThePriceAtAnyMoment() {
        assertThat(calculator.price(GAS, Instant.parse("2020-01-01T00:00:00Z")), is(1.5));
    }

    @Test
    public void aPriceItemGivesThePriceItHadAtTheMoment() {
        store.put("Water_Price", "2026-01-01T00:00:00Z", new DecimalType(4)).put("Water_Price", "2026-03-01T00:00:00Z",
                new DecimalType(5));
        states.put("Water_Price", new DecimalType(6));

        assertThat(calculator.price(FLOW, Instant.parse("2026-02-01T00:00:00Z")), is(4.0));
        assertThat(calculator.price(FLOW, Instant.parse("2026-03-02T00:00:00Z")), is(5.0));
        // before the first persisted price the price of now is the best there is
        assertThat(calculator.price(FLOW, Instant.parse("2025-06-01T00:00:00Z")), is(6.0));
    }

    @Test
    public void aMeterWithoutAPriceHasNoPrice() {
        MeterDeclaration free = new MeterDeclaration("Gas", "Gas", "gas", Reading.COUNTER, null, null, null, null);

        assertThat(Double.isNaN(calculator.price(free, NOW)), is(true));
    }

    @Test
    public void whatTheItemShowsIsTheTotalOfACounterAndTheRateOfAFlow() {
        states.put("Gas", cubicMetres(104.5));
        states.put("Flow", litresPerMinute(3));

        assertThat(calculator.shown(GAS), is(104.5));
        assertThat(calculator.shown(FLOW), is(3.0));
    }
}
