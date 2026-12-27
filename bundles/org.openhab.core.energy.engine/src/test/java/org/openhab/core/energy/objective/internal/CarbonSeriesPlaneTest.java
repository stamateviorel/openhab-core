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
package org.openhab.core.energy.objective.internal;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;

import java.time.Duration;
import java.util.Map;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.openhab.core.energy.objective.CarbonSeries;
import org.openhab.core.energy.objective.ObjectiveInputs;
import org.openhab.core.energy.window.SeriesSense;
import org.openhab.core.energy.window.SlotSelection;
import org.openhab.core.energy.window.SlotSeries;
import org.openhab.core.energy.window.selection.RankedSlotsSelection;
import org.openhab.core.library.unit.Units;

/**
 * The <em>Carbon data as a first-class series</em> requirement: contributed sources, the same storage shape prices and
 * forecasts use, and a ranking that reads the series exactly as the cost objective reads a price.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class CarbonSeriesPlaneTest {

    private final RankedSlotsSelection best = new RankedSlotsSelection(false);

    @Test
    public void aContributedRenewableShareSeriesDrivesTheRanking() {
        ObjectivePlane plane = ObjectiveFixtures.planeWithBuiltIns(Map.of("objective", CarbonObjective.ID));
        plane.addCarbonSource(new ObjectiveFixtures.TestCarbonSource("contributed", 0)
                .publishing(ObjectiveFixtures.renewableShare()));

        ObjectiveInputs inputs = plane
                .withResolvedCarbon(ObjectiveInputs.ofPrices(ObjectiveFixtures.consumptionPrices()));
        SlotSeries ranking = plane.resolve(inputs).ranking().orElseThrow();

        assertThat("the source's own numbers are what is ranked", ranking.valueAt(2), is(80.0));
        assertThat("and the greenest hour is the one with the most renewables, not the least",
                best.select(ranking, 1, SlotSelection.empty()).indices(), contains(2));
    }

    @Test
    public void anIntensitySeriesRanksTheOtherWayRoundThroughTheSameCall() {
        SlotSeries ranking = new CarbonObjective()
                .rank(ObjectiveInputs.empty().withCarbon(ObjectiveFixtures.carbonIntensity())).orElseThrow();

        assertThat(ranking.sense(), is(SeriesSense.LOWER_IS_BETTER));
        assertThat("the cleanest hour is the one with the fewest grams",
                best.select(ranking, 1, SlotSelection.empty()).indices(), contains(2));
        assertThat("and the dirtiest is answerable through the same series", ranking.worstRankedIndices().get(0),
                is(0));
    }

    @Test
    public void aCarbonSeriesIsTheSameShapeAPriceIs() {
        CarbonSeries carbon = CarbonSeries.intensity("mixed", ObjectiveFixtures.DAY,
                new SlotSeries(java.util.List.of(
                        org.openhab.core.energy.window.Slot.of(ObjectiveFixtures.DAY, Duration.ofMinutes(15), 200),
                        org.openhab.core.energy.window.Slot.of(ObjectiveFixtures.DAY.plus(Duration.ofHours(1)),
                                Duration.ofHours(1), 200))));

        assertThat("mixed widths are permitted", carbon.values().uniformSlotDuration().isPresent(), is(false));
        assertThat("a gap breaks contiguity", carbon.values().isContiguous(0, 1), is(false));
        assertThat("and equal values are still broken by the earlier slot", carbon.values().rankedIndices(),
                contains(0, 1));
    }

    @Test
    public void theSourceInForceIsTheHighestRankedUnlessTheSiteNamesOne() {
        ObjectivePlane plane = ObjectiveFixtures.planeWithBuiltIns(Map.of());
        plane.addCarbonSource(
                new ObjectiveFixtures.TestCarbonSource("low", -2).publishing(ObjectiveFixtures.carbonIntensity()));
        plane.addCarbonSource(
                new ObjectiveFixtures.TestCarbonSource("high", 5).publishing(ObjectiveFixtures.renewableShare()));

        assertThat(plane.carbonSource().orElseThrow().getSourceId(), is("high"));

        ObjectivePlane preferring = ObjectiveFixtures.planeWithBuiltIns(Map.of("carbonSource", "low"));
        preferring.addCarbonSource(
                new ObjectiveFixtures.TestCarbonSource("low", -2).publishing(ObjectiveFixtures.carbonIntensity()));
        preferring.addCarbonSource(
                new ObjectiveFixtures.TestCarbonSource("high", 5).publishing(ObjectiveFixtures.renewableShare()));

        assertThat(preferring.carbonSource().orElseThrow().getSourceId(), is("low"));
    }

    @Test
    public void aSourceWithNothingToSayYetLeavesThePlaneWithNoSeries() {
        ObjectivePlane plane = ObjectiveFixtures.planeWithBuiltIns(Map.of());
        plane.addCarbonSource(new ObjectiveFixtures.TestCarbonSource("quiet", 0));

        assertThat(plane.carbonSource().isPresent(), is(true));
        assertThat(plane.carbonSeries().isPresent(), is(false));
    }

    @Test
    public void aSourceThatGoesAwayTakesItsSeriesWithIt() {
        ObjectivePlane plane = ObjectiveFixtures.planeWithBuiltIns(Map.of());
        ObjectiveFixtures.TestCarbonSource source = new ObjectiveFixtures.TestCarbonSource("contributed", 0)
                .publishing(ObjectiveFixtures.carbonIntensity());
        plane.addCarbonSource(source);
        assertThat(plane.carbonSeries().isPresent(), is(true));

        plane.removeCarbonSource(source);

        assertThat(plane.carbonSeries().isPresent(), is(false));
    }

    @Test
    public void whetherASeriesIsAnIntensityIsAskedOfItsUnit() {
        assertThat(ObjectiveFixtures.carbonIntensity().unit(), is(Units.GRAM_PER_KILOWATT_HOUR));
        assertThat(ObjectiveFixtures.carbonIntensity().isEmissionIntensity(), is(true));
        assertThat(ObjectiveFixtures.renewableShare().isEmissionIntensity(), is(false));
        assertThat(ObjectiveFixtures.carbonIntensity().quantityAt(2).getUnit(), is(Units.GRAM_PER_KILOWATT_HOUR));
    }
}
