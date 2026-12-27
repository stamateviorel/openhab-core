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

import java.time.ZoneId;
import java.util.List;
import java.util.Map;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.openhab.core.energy.engine.EnergyContext;
import org.openhab.core.energy.objective.ObjectiveCondition;
import org.openhab.core.energy.objective.ObjectiveInput;
import org.openhab.core.energy.objective.ObjectiveInputs;
import org.openhab.core.energy.objective.OptimizationObjective;
import org.openhab.core.energy.price.EnergyPriceSeries;
import org.openhab.core.energy.price.PriceDirection;
import org.openhab.core.energy.window.SlotSelection;
import org.openhab.core.energy.window.SlotSeries;
import org.openhab.core.energy.window.selection.RankedSlotsSelection;
import org.openhab.core.energy.window.selection.WindowRequest;
import org.openhab.core.library.unit.CurrencyUnits;
import org.openhab.core.library.unit.Units;

/**
 * The <em>Selectable objective</em> requirement, one test per scenario.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class SelectableObjectiveTest {

    private final RankedSlotsSelection best = new RankedSlotsSelection(false);

    @Test
    public void theSelfConsumptionObjectivePlacesTheLoadInTheSurplusRatherThanInTheCheapHour() {
        ObjectiveInputs inputs = ObjectiveFixtures.fullyEquippedSite();

        SlotSeries byCost = new CostObjective().rank(inputs).orElseThrow();
        SlotSeries bySelfConsumption = new SelfConsumptionObjective().rank(inputs).orElseThrow();

        List<Integer> cheapHours = best.select(byCost, 1, SlotSelection.empty()).indices();
        List<Integer> surplusHours = best.select(bySelfConsumption, 1, SlotSelection.empty()).indices();

        assertThat("the cheap grid hour is the night", cheapHours, contains(1));
        assertThat("the surplus is the afternoon", surplusHours, contains(2));
        assertThat("and the two objectives therefore place the same load in different hours", surplusHours,
                is(not(cheapHours)));
    }

    @Test
    public void aChargingBatteryIsSurplusToAConsumerThatOutranksIt() {
        EnergyContext site = ObjectiveFixtures.siteWith(0, 3000, 100);

        SelfConsumptionObjective objective = new SelfConsumptionObjective();

        assertThat("the load outranks the battery, so the charge is available to it",
                objective.availableWattsFor(site, 40).getAsDouble(), is(3000.0));
        assertThat("a load the battery outranks gets nothing", objective.availableWattsFor(site, 140).getAsDouble(),
                is(0.0));
    }

    @Test
    public void anImportIsNettedOffTheReclaimableChargeBeforeItIsOffered() {
        EnergyContext site = ObjectiveFixtures.siteWith(-1000, 3000, 100);

        assertThat(new SelfConsumptionObjective().availableWattsFor(site, 40).getAsDouble(), is(2000.0));
    }

    @Test
    public void theCarbonObjectivePlacesTheLoadInTheGreenerAfternoon() {
        ObjectiveInputs inputs = ObjectiveFixtures.fullyEquippedSite();

        SlotSeries byCarbon = new CarbonObjective().rank(inputs).orElseThrow();
        SlotSeries byCost = new CostObjective().rank(inputs).orElseThrow();

        List<Integer> greenest = best.select(byCarbon, 1, SlotSelection.empty()).indices();

        assertThat("the greenest hours are the renewable afternoon", greenest, contains(2));
        assertThat("which is dearer than the cheapest hour, so the choice really is the objective's", byCost.valueAt(2),
                greaterThan(byCost.valueAt(1)));
    }

    @Test
    public void thePricePlanesOwnAnswerIsAnObjectiveInput() {
        EnergyPriceSeries consumption = EnergyPriceSeries.of(ObjectiveFixtures.DAY, java.time.Duration.ofHours(4),
                CurrencyUnits.BASE_CURRENCY, Units.KILOWATT_HOUR, ZoneId.of("CET"), PriceDirection.CONSUMPTION, 8, 7,
                12, 14, 9, 20);
        EnergyPriceSeries feedIn = EnergyPriceSeries.of(ObjectiveFixtures.DAY, java.time.Duration.ofHours(4),
                CurrencyUnits.BASE_CURRENCY, Units.KILOWATT_HOUR, ZoneId.of("CET"), PriceDirection.FEED_IN, 3, 3, -2,
                -2, 1, 4);

        ObjectiveInputs inputs = ObjectiveInputs.fromPrices(consumption, feedIn);

        assertThat(inputs.has(ObjectiveInput.CONSUMPTION_PRICE), is(true));
        assertThat(inputs.has(ObjectiveInput.FEED_IN_PRICE), is(true));
        assertThat("and the cost objective ranks it as it ranks any other price series",
                best.select(new CostObjective().rank(inputs).orElseThrow(), 1, SlotSelection.empty()).indices(),
                contains(1));
    }

    @Test
    public void theConfiguredObjectiveIsTheOneThatRanks() {
        ObjectiveInputs inputs = ObjectiveFixtures.fullyEquippedSite();

        ObjectivePlane onCost = ObjectiveFixtures.planeWithBuiltIns(Map.of("objective", CostObjective.ID));
        ObjectivePlane onCarbon = ObjectiveFixtures.planeWithBuiltIns(Map.of("objective", CarbonObjective.ID));

        assertThat(onCost.resolve(inputs).effectiveId().orElseThrow(), is(CostObjective.ID));
        assertThat(onCarbon.resolve(inputs).effectiveId().orElseThrow(), is(CarbonObjective.ID));
        assertThat("and each ranking really is its own objective's",
                best.select(onCarbon.resolve(inputs).ranking().orElseThrow(), 1, SlotSelection.empty()).indices(),
                is(not(best.select(onCost.resolve(inputs).ranking().orElseThrow(), 1, SlotSelection.empty())
                        .indices())));
    }

    @Test
    public void anUnconfiguredSiteOptimizesForCostAndIsToldThatItDoes() {
        ObjectiveResolution resolution = ObjectiveFixtures.planeWithBuiltIns(Map.of())
                .resolve(ObjectiveFixtures.fullyEquippedSite());

        assertThat(resolution.effectiveId().orElseThrow(), is(CostObjective.ID));
        assertThat(resolution.reports(ObjectiveCondition.OBJECTIVE_UNCONFIGURED), is(true));
        assertThat("which is a note, not a degradation", resolution.reports(ObjectiveCondition.DEGRADED_TO_COST),
                is(false));
    }

    @Test
    public void aWindowRequestTakesTheSameShapeUnderEveryObjective() {
        ObjectiveInputs inputs = ObjectiveFixtures.fullyEquippedSite();
        WindowRequest request = WindowRequest.ofSlots(2);

        for (OptimizationObjective objective : List.of(new CostObjective(), new SelfConsumptionObjective(),
                new CarbonObjective())) {
            SlotSeries ranking = objective.rank(inputs).orElseThrow();
            assertThat(objective.getId(), best.select(ranking, request).size(), is(2));
            assertThat(objective.getId(), best.select(ranking, request).isComplete(), is(true));
        }
    }
}
