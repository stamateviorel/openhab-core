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

import static org.hamcrest.CoreMatchers.containsString;
import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.CoreMatchers.nullValue;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.hasSize;

import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.openhab.core.energy.metering.internal.MeterDeclaration.Reading;
import org.openhab.core.items.Item;
import org.openhab.core.items.Metadata;
import org.openhab.core.items.MetadataKey;
import org.openhab.core.library.items.NumberItem;
import org.openhab.core.library.items.StringItem;
import org.openhab.core.library.unit.SIUnits;
import org.openhab.core.library.unit.Units;

/**
 * Tests how a meter is read out of the Item metadata.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class MeterDeclarationsTest {

    private final Map<String, Item> items = new HashMap<>();

    private static Metadata meter(String itemName, String value, Map<String, Object> configuration) {
        return new Metadata(new MetadataKey(MeterDeclarations.NAMESPACE, itemName), value, configuration);
    }

    private NumberItem number(String type, String name, String label) {
        NumberItem item = new NumberItem(type, name, new TestUnits());
        item.setLabel(label);
        items.put(name, item);
        return item;
    }

    private MeterDeclarations.Result read(Metadata... metadata) {
        return MeterDeclarations.read(List.of(metadata), items::get);
    }

    @Test
    public void aCounterTakesItsUnitAndItsLabelFromTheItem() {
        number("Number:Volume", "Gas_Total", "Gas meter");

        MeterDeclarations.Result result = read(meter("Gas_Total", "Gas", Map.of("price", 1.25)));

        assertThat(result.warnings(), is(empty()));
        MeterDeclaration gas = result.meters().get(0);
        assertThat(gas.commodity(), is("gas"));
        assertThat(gas.label(), is("Gas meter"));
        assertThat(gas.reading(), is(Reading.COUNTER));
        assertThat(gas.unit(), is(SIUnits.CUBIC_METRE));
        assertThat(gas.price(), is(1.25));
        assertThat(gas.toDTO().unit, is("m³"));
    }

    @Test
    public void aPlainNumberIsACounterWithoutAUnit() {
        number("Number", "Water_Pulses", "Water");

        MeterDeclaration water = read(meter("Water_Pulses", "water", Map.of("label", "Cold water"))).meters().get(0);

        assertThat(water.unit(), is(nullValue()));
        assertThat(water.label(), is("Cold water"));
        assertThat(water.toDTO().unit, is(""));
    }

    @Test
    public void aPlainNumberCanSayWhatOneCountIs() {
        number("Number", "Gas_Pulses", "Gas");

        MeterDeclarations.Result result = read(meter("Gas_Pulses", "gas", Map.of("unit", "m³")));

        assertThat(result.warnings(), is(empty()));
        assertThat(result.meters().get(0).unit(), is(SIUnits.CUBIC_METRE));
        assertThat(result.meters().get(0).itemUnit(), is(nullValue()));
    }

    @Test
    public void aFlowAddsUpToTheQuantityItsRateIsOf() {
        number("Number:VolumetricFlowRate", "Water_Flow", "Water flow");

        MeterDeclarations.Result natural = read(meter("Water_Flow", "water", Map.of("reading", "flow")));
        MeterDeclarations.Result litres = read(meter("Water_Flow", "water", Map.of("reading", "flow", "unit", "l")));

        assertThat(natural.meters().get(0).reading(), is(Reading.FLOW));
        assertThat(natural.meters().get(0).unit(), is(SIUnits.CUBIC_METRE));
        assertThat(litres.meters().get(0).unit(), is(Units.LITRE));
    }

    @Test
    public void aUnitThatDoesNotFitTheItemIsIgnoredAndSaid() {
        number("Number:Volume", "Gas_Total", "Gas");

        MeterDeclarations.Result result = read(meter("Gas_Total", "gas", Map.of("unit", "kWh")));

        assertThat(result.meters().get(0).unit(), is(SIUnits.CUBIC_METRE));
        assertThat(result.warnings(), hasSize(1));
        assertThat(result.warnings().get(0), containsString("does not fit"));
    }

    @Test
    public void aPriceItemWinsOverAFixedPrice() {
        number("Number:Volume", "Gas_Total", "Gas");
        number("Number", "Gas_Price", "Price");

        MeterDeclarations.Result result = read(
                meter("Gas_Total", "gas", Map.of("price", "0.9", "priceItem", "Gas_Price")));

        assertThat(result.meters().get(0).price(), is(nullValue()));
        assertThat(result.meters().get(0).priceItem(), is("Gas_Price"));
        assertThat(result.warnings(), hasSize(1));
    }

    @Test
    public void aPriceItemThatDoesNotExistIsSaid() {
        number("Number:Volume", "Gas_Total", "Gas");

        MeterDeclarations.Result result = read(meter("Gas_Total", "gas", Map.of("priceItem", "Nowhere")));

        assertThat(result.meters(), hasSize(1));
        assertThat(result.warnings(), hasSize(1));
        assertThat(result.warnings().get(0), containsString("priceItem 'Nowhere' is not an Item"));
    }

    @Test
    public void aNegativePriceIsSaidAsNegativeAndNotAsNotANumber() {
        number("Number:Volume", "Gas_Total", "Gas");

        MeterDeclarations.Result negative = read(meter("Gas_Total", "gas", Map.of("price", -1)));
        MeterDeclarations.Result text = read(meter("Gas_Total", "gas", Map.of("price", "cheap")));

        assertThat(negative.meters().get(0).price(), is(nullValue()));
        assertThat(negative.warnings(), hasSize(1));
        assertThat(negative.warnings().get(0), containsString("must not be negative"));
        assertThat(text.warnings().get(0), containsString("is not a number"));
    }

    @Test
    public void aFlowCanSayHowLongAReadingHolds() {
        number("Number:VolumetricFlowRate", "Water_Flow", "Water flow");

        MeterDeclarations.Result result = read(
                meter("Water_Flow", "water", Map.of("reading", "flow", "maxAge", "10 m")));

        assertThat(result.warnings(), is(empty()));
        assertThat(result.meters().get(0).maxAge(), is(Duration.ofMinutes(10)));
    }

    @Test
    public void aMaxAgeThatCannotBeUsedIsIgnoredAndSaid() {
        number("Number:VolumetricFlowRate", "Water_Flow", "Water flow");
        number("Number:Volume", "Gas_Total", "Gas");

        MeterDeclarations.Result text = read(
                meter("Water_Flow", "water", Map.of("reading", "flow", "maxAge", "a while")));
        MeterDeclarations.Result zero = read(meter("Water_Flow", "water", Map.of("reading", "flow", "maxAge", "0 s")));
        MeterDeclarations.Result counter = read(meter("Gas_Total", "gas", Map.of("maxAge", "10 m")));

        for (MeterDeclarations.Result result : List.of(text, zero, counter)) {
            assertThat(result.meters(), hasSize(1));
            assertThat(result.meters().get(0).maxAge(), is(nullValue()));
            assertThat(result.warnings(), hasSize(1));
        }
        assertThat(text.warnings().get(0), containsString("maxAge 'a while' is not a duration"));
        assertThat(zero.warnings().get(0), containsString("maxAge '0 s' must be longer than zero"));
        assertThat(counter.warnings().get(0), containsString("maxAge is only used by a flow meter"));
    }

    @Test
    public void whatCannotBeAMeterIsLeftOutAndSaid() {
        items.put("Note", new StringItem("Note"));
        number("Number", "Pulses", "Pulses");
        number("Number:Volume", "Gas_Total", "Gas");

        MeterDeclarations.Result result = read(meter("Note", "gas", Map.of()), meter("Missing", "gas", Map.of()),
                meter("Pulses", "water", Map.of("reading", "flow")), meter("Gas_Total", " ", Map.of()),
                meter("Gas_Total", "gas", Map.of("reading", "sometimes")));

        assertThat(result.meters(), is(empty()));
        assertThat(result.warnings(), hasSize(5));
    }

    @Test
    public void metadataOfOtherNamespacesIsNotRead() {
        number("Number:Volume", "Gas_Total", "Gas");

        MeterDeclarations.Result result = read(new Metadata(new MetadataKey("energy", "Gas_Total"), "consumer", null));

        assertThat(result.meters(), is(empty()));
        assertThat(result.warnings(), is(empty()));
    }

    @Test
    public void metersAreOrderedByCommodityThenLabel() {
        number("Number:Volume", "W2", "Garden");
        number("Number:Volume", "W1", "Bathroom");
        number("Number:Volume", "G1", "Boiler");

        List<MeterDeclaration> meters = read(meter("W2", "water", Map.of()), meter("G1", "gas", Map.of()),
                meter("W1", "water", Map.of())).meters();

        assertThat(meters.stream().map(MeterDeclaration::itemName).toList(), is(List.of("G1", "W1", "W2")));
    }
}
