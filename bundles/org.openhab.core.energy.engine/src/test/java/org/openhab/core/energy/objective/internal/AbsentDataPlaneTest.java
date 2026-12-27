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
import org.openhab.core.energy.objective.ObjectiveCondition;
import org.openhab.core.energy.objective.ObjectiveInput;
import org.openhab.core.energy.objective.ObjectiveInputs;
import org.openhab.core.energy.objective.OptimizationObjective;

/**
 * The open question, kept open.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class AbsentDataPlaneTest {

    /** The site of every one of these tests: prices, and no carbon source at all. */
    private static ObjectiveInputs siteWithoutCarbon() {
        return ObjectiveInputs.ofPrices(ObjectiveFixtures.consumptionPrices());
    }

    @Test
    public void fallingBackToCostKeepsPlanningAndReportsTheDegradation() {
        ObjectivePlane plane = ObjectiveFixtures
                .planeWithBuiltIns(Map.of("objective", CarbonObjective.ID, "absentDataPlane", "fall-back"));

        ObjectiveResolution resolution = plane.resolve(siteWithoutCarbon());

        assertThat(plane.absentDataPlanePolicy(), is(AbsentDataPlanePolicy.FALL_BACK_TO_COST));
        assertThat(resolution.requestedId(), is(CarbonObjective.ID));
        assertThat(resolution.effectiveId().orElseThrow(), is(CostObjective.ID));
        assertThat(resolution.isAsRequested(), is(false));
        assertThat(resolution.ranking().isPresent(), is(true));
        assertThat(resolution.conditions(),
                hasItems(ObjectiveCondition.DATA_PLANE_ABSENT, ObjectiveCondition.DEGRADED_TO_COST));
    }

    @Test
    public void hidingAnUnavailableObjectiveChangesWhatIsOfferedAndNotWhatIsPlanned() {
        ObjectivePlane plane = ObjectiveFixtures
                .planeWithBuiltIns(Map.of("objective", CarbonObjective.ID, "absentDataPlane", "hide"));

        ObjectiveInputs inputs = siteWithoutCarbon();

        assertThat(plane.offeredObjectives(inputs).stream().map(OptimizationObjective::getId).toList(),
                contains(CostObjective.ID));
        assertThat("the carbon and self-consumption objectives are installed but not offered",
                plane.objectives().stream().map(OptimizationObjective::getId).toList(),
                hasItems(CarbonObjective.ID, SelfConsumptionObjective.ID));
        assertThat("a selection made before the source went away still plans",
                plane.resolve(inputs).effectiveId().orElseThrow(), is(CostObjective.ID));
    }

    @Test
    public void refusingTheSelectionPlansNothingAtAll() {
        ObjectivePlane plane = ObjectiveFixtures
                .planeWithBuiltIns(Map.of("objective", CarbonObjective.ID, "absentDataPlane", "refuse"));

        ObjectiveResolution resolution = plane.resolve(siteWithoutCarbon());

        assertThat(resolution.effective().isPresent(), is(false));
        assertThat(resolution.ranking().isPresent(), is(false));
        assertThat(resolution.reports(ObjectiveCondition.SELECTION_REFUSED), is(true));
        assertThat("and it is not silently reported as a cost site",
                resolution.reports(ObjectiveCondition.DEGRADED_TO_COST), is(false));
    }

    @Test
    public void theThreeOptionsAreThreeDifferentBehaviors() {
        ObjectiveInputs inputs = siteWithoutCarbon();

        ObjectiveResolution fallBack = ObjectiveFixtures
                .planeWithBuiltIns(Map.of("objective", CarbonObjective.ID, "absentDataPlane", "fall-back"))
                .resolve(inputs);
        ObjectivePlane hiding = ObjectiveFixtures
                .planeWithBuiltIns(Map.of("objective", CarbonObjective.ID, "absentDataPlane", "hide"));
        ObjectiveResolution refused = ObjectiveFixtures
                .planeWithBuiltIns(Map.of("objective", CarbonObjective.ID, "absentDataPlane", "refuse"))
                .resolve(inputs);

        assertThat(fallBack.ranking().isPresent(), is(true));
        assertThat(refused.ranking().isPresent(), is(false));
        assertThat(hiding.offeredObjectives(inputs), hasSize(1));
        assertThat(ObjectiveFixtures
                .planeWithBuiltIns(Map.of("objective", CarbonObjective.ID, "absentDataPlane", "fall-back"))
                .offeredObjectives(inputs), hasSize(3));
    }

    @Test
    public void withNoDataAtAllNothingRanksAndTheLevelPlaneAnswersForAnAbsentPlan() {
        ObjectiveResolution resolution = ObjectiveFixtures.planeWithBuiltIns(Map.of("objective", CarbonObjective.ID))
                .resolve(ObjectiveInputs.empty());

        assertThat(resolution.effective().isPresent(), is(false));
        assertThat(resolution.ranking().isPresent(), is(false));
        assertThat(resolution.reports(ObjectiveCondition.DATA_PLANE_ABSENT), is(true));
    }

    @Test
    public void anObjectiveNobodyInstalledIsReportedAsUnknownRatherThanAsMissingData() {
        ObjectiveResolution resolution = ObjectiveFixtures.planeWithBuiltIns(Map.of("objective", "no-such-objective"))
                .resolve(ObjectiveFixtures.fullyEquippedSite());

        assertThat(resolution.reports(ObjectiveCondition.OBJECTIVE_UNKNOWN), is(true));
        assertThat(resolution.reports(ObjectiveCondition.DATA_PLANE_ABSENT), is(false));
        assertThat(resolution.effectiveId().orElseThrow(), is(CostObjective.ID));
    }

    @Test
    public void whatIsMissingIsAnswerableByName() {
        assertThat(ObjectivePlane.missingInputs(new CarbonObjective(), siteWithoutCarbon()),
                contains(ObjectiveInput.CARBON));
        assertThat(ObjectivePlane.missingInputs(new SelfConsumptionObjective(), siteWithoutCarbon()),
                contains(ObjectiveInput.SURPLUS_FORECAST));
        assertThat(ObjectivePlane.missingInputs(new CostObjective(), siteWithoutCarbon()), is(empty()));
    }

    @Test
    public void anUnreadablePolicyUsesTheShippedDefaultInsteadOfFailing() {
        ObjectivePlane plane = ObjectiveFixtures.planeWithBuiltIns(Map.of("absentDataPlane", "whatever"));

        assertThat(plane.absentDataPlanePolicy(), is(AbsentDataPlanePolicy.HIDE_UNAVAILABLE));
    }

    @Test
    public void aSiteThatConfiguresNothingIsNotOfferedAnObjectiveItCannotServe() {
        ObjectivePlane plane = ObjectiveFixtures.planeWithBuiltIns(Map.of());

        assertThat(plane.absentDataPlanePolicy(), is(AbsentDataPlanePolicy.HIDE_UNAVAILABLE));
        assertThat(plane.offeredObjectives(siteWithoutCarbon()), hasSize(1));
    }
}
