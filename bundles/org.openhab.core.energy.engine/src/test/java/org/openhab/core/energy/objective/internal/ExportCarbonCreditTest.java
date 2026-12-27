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

import java.util.Map;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.openhab.core.energy.objective.CarbonSeries;
import org.openhab.core.energy.objective.ExportShare;
import org.openhab.core.energy.objective.ObjectiveCondition;
import org.openhab.core.energy.objective.ObjectiveInputs;
import org.openhab.core.energy.window.SlotSeries;

/**
 * The <em>Carbon credit for exported energy</em> requirement - a requirement with no production system behind it,
 * which is why this file asserts its <em>reversibility</em> as carefully as it asserts its behavior.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class ExportCarbonCreditTest {

    private static final double LOAD_WATTS = 4000;

    @Test
    public void aNegativeFeedInPriceWithdrawsTheCreditAndLocalConsumptionWins() {
        ObjectiveInputs inputs = ObjectiveFixtures.fullyEquippedSite().withExportShareFor(LOAD_WATTS);
        CarbonSeries carbon = ObjectiveFixtures.carbonIntensity();

        SlotSeries scored = new CarbonObjective().rank(inputs).orElseThrow();

        assertThat("the feed-in price of the afternoon really is negative", ObjectiveFixtures.feedInPrices().valueAt(2),
                lessThan(0.0));
        assertThat("so running the load locally costs less carbon than the hour's own intensity says",
                scored.valueAt(2), lessThan(carbon.valueAt(2)));
        assertThat("and the same holds for the second negative hour", scored.valueAt(3), lessThan(carbon.valueAt(3)));
    }

    @Test
    public void aNonNegativeFeedInPriceLeavesTheCreditAndTheScoreUntouched() {
        ObjectiveInputs inputs = ObjectiveFixtures.fullyEquippedSite().withExportShareFor(LOAD_WATTS);
        CarbonSeries carbon = ObjectiveFixtures.carbonIntensity();

        SlotSeries scored = new CarbonObjective().rank(inputs).orElseThrow();

        for (int slot : new int[] { 0, 1, 4, 5 }) {
            assertThat("slot " + slot + " has a feed-in price of zero or above",
                    ObjectiveFixtures.feedInPrices().valueAt(slot), greaterThanOrEqualTo(0.0));
            assertThat("so its score is its own carbon value, unchanged", scored.valueAt(slot),
                    is(carbon.valueAt(slot)));
        }
    }

    @Test
    public void theRuleIsOneComparisonAgainstZero() {
        ExportCarbonCredit rule = new NegativeFeedInCarbonCredit();

        assertThat(rule.creditFactorAt(-0.01), is(0.0));
        assertThat("zero is above the line, as the requirement words it", rule.creditFactorAt(0), is(1.0));
        assertThat(rule.creditFactorAt(4), is(1.0));
        assertThat(rule.getId(), is(NegativeFeedInCarbonCredit.ID));
    }

    @Test
    public void theAlternativeIsSelectableAndUndoesTheRuleEntirely() {
        Map<String, Object> crediting = Map.of("exportCarbonCredit", UnconditionalExportCredit.ID);
        ObjectiveInputs inputs = ObjectiveFixtures.fullyEquippedSite().withExportShareFor(LOAD_WATTS);

        CarbonObjective naive = new CarbonObjective(crediting);
        SlotSeries scored = naive.rank(inputs).orElseThrow();

        assertThat(naive.getExportCarbonCredit().getId(), is(UnconditionalExportCredit.ID));
        for (int slot = 0; slot < scored.size(); slot++) {
            assertThat("with the credit always applying, the score is the carbon series itself", scored.valueAt(slot),
                    is(ObjectiveFixtures.carbonIntensity().valueAt(slot)));
        }
    }

    @Test
    public void withoutAForecastSurplusTheRuleIsInertAndSaysSo() {
        ObjectiveInputs unknown = ObjectiveFixtures.fullyEquippedSite();

        CarbonObjective objective = new CarbonObjective();
        SlotSeries scored = objective.rank(unknown).orElseThrow();

        assertThat(unknown.exportShare().isDerivedFromData(), is(false));
        for (int slot = 0; slot < scored.size(); slot++) {
            assertThat(scored.valueAt(slot), is(ObjectiveFixtures.carbonIntensity().valueAt(slot)));
        }
        assertThat(objective.conditionsFor(unknown), contains(ObjectiveCondition.EXPORT_SHARE_UNKNOWN));
    }

    @Test
    public void theCreditIsWithdrawnInProportionToWhatWouldHaveBeenExported() {
        SlotSeries surplus = ObjectiveFixtures.surplusForecast();
        ExportShare half = new ExportShare.FromSurplusForecast(surplus, 8000);
        ExportShare whole = new ExportShare.FromSurplusForecast(surplus, 2000);

        assertThat("4 kW of surplus feeds half of an 8 kW load", half.exportedShareAt(2), is(0.5));
        assertThat("and all of a 2 kW one, never more than all of it", whole.exportedShareAt(2), is(1.0));
        assertThat("a night hour has no surplus to lose", whole.exportedShareAt(0), is(0.0));

        ObjectiveInputs inputs = ObjectiveFixtures.fullyEquippedSite();
        double partial = new CarbonObjective().rank(inputs.withExportShare(half)).orElseThrow().valueAt(2);
        double full = new CarbonObjective().rank(inputs.withExportShare(whole)).orElseThrow().valueAt(2);

        assertThat("the more of the load the surplus would have covered, the more the withdrawal bites", full,
                lessThan(partial));
        assertThat(partial, lessThan(ObjectiveFixtures.carbonIntensity().valueAt(2)));
    }

    @Test
    public void theRuleHasADispatchTimeEvaluationPointTheSnapshotCannotFeed() {
        CarbonObjective objective = new CarbonObjective();

        assertThat("the rule answers for right now, given a price", objective.dispatchCreditFactor(-1), is(0.0));
        assertThat(objective.dispatchCreditFactor(2), is(1.0));

        assertThat("but nothing on the cycle snapshot carries a feed-in price to give it",
                java.util.Arrays.stream(org.openhab.core.energy.engine.EnergyContext.class.getRecordComponents())
                        .map(java.lang.reflect.RecordComponent::getName).toList(),
                not(hasItem(containsString("rice"))));

        ExportShare live = new ExportShare.Live(3000, 4000);
        assertThat("the live share is computable the moment something does supply one", live.exportedShareAt(0),
                is(0.75));
        assertThat(live.isDerivedFromData(), is(true));
    }

    @Test
    public void onAShareSeriesTheCreditTermIsDroppedAndReported() {
        ObjectiveInputs inputs = ObjectiveFixtures.fullyEquippedSite().withCarbon(ObjectiveFixtures.renewableShare())
                .withExportShareFor(LOAD_WATTS);

        CarbonObjective objective = new CarbonObjective();
        SlotSeries scored = objective.rank(inputs).orElseThrow();

        for (int slot = 0; slot < scored.size(); slot++) {
            assertThat(scored.valueAt(slot), is(ObjectiveFixtures.renewableShare().valueAt(slot)));
        }
        assertThat(objective.conditionsFor(inputs), contains(ObjectiveCondition.CARBON_SERIES_NOT_INTENSITY));
    }
}
