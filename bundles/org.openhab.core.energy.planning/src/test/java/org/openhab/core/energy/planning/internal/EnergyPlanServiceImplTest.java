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
package org.openhab.core.energy.planning.internal;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;
import static org.openhab.core.energy.engine.internal.EngineTestFixtures.T0;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.openhab.core.energy.BatchProfile;
import org.openhab.core.energy.Deadline;
import org.openhab.core.energy.Demand;
import org.openhab.core.energy.EnergyConsumer;
import org.openhab.core.energy.EnergyLevel;
import org.openhab.core.energy.engine.EnergyContext;
import org.openhab.core.energy.engine.EnergyPlanService;
import org.openhab.core.energy.engine.ParticipantState;
import org.openhab.core.energy.engine.dto.EnergyPlanDTO;
import org.openhab.core.energy.engine.internal.EnergyPlanServiceImpl;
import org.openhab.core.energy.engine.internal.EngineTestFixtures;
import org.openhab.core.energy.engine.support.SteeringSettings;
import org.openhab.core.energy.forecast.ForecastRole;
import org.openhab.core.energy.forecast.ForecastSeries;
import org.openhab.core.energy.forecast.internal.SolarForecastCorrection;
import org.openhab.core.energy.forecast.internal.SolarForecastCorrector;
import org.openhab.core.energy.level.PlannedLevelSchedule;
import org.openhab.core.energy.level.PlannedLevelSchedule.PlannedLevel;
import org.openhab.core.energy.level.internal.EnergyLevelPlane;
import org.openhab.core.energy.price.EnergyPriceSeries;
import org.openhab.core.energy.price.EnergyPriceUnits;
import org.openhab.core.energy.price.PriceDirection;
import org.openhab.core.energy.surplus.internal.DefaultSurplusAlgorithm;
import org.openhab.core.energy.surplus.internal.SurplusAllocation;
import org.openhab.core.energy.window.Slot;
import org.openhab.core.energy.window.SlotSeries;
import org.openhab.core.library.types.QuantityType;
import org.openhab.core.library.unit.Units;

/**
 * Tests {@link EnergyPlanServiceImpl}.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class EnergyPlanServiceImplTest {

    private static final Duration HOUR = Duration.ofHours(1);

    private final EnergyPlanServiceImpl service = new EnergyPlanServiceImpl();

    private static Instant at(int hours) {
        return T0.plus(Duration.ofHours(hours));
    }

    private static PlannedLevelSchedule levels() {
        return new PlannedLevelSchedule(List.of(new PlannedLevel(at(-1), at(0), EnergyLevel.NORMAL),
                new PlannedLevel(at(0), at(1), EnergyLevel.ENCOURAGED),
                new PlannedLevel(at(1), at(2), EnergyLevel.BLOCKED),
                new PlannedLevel(at(2), at(3), EnergyLevel.NORMAL)));
    }

    private static EnergyPriceSeries prices() {
        return EnergyPriceSeries.of(at(-1), HOUR, EnergyPriceUnits.currency("EUR"), Units.KILOWATT_HOUR, ZoneOffset.UTC,
                PriceDirection.CONSUMPTION, 0.20, 0.05, 0.40);
    }

    private static ForecastSeries solar() {
        return ForecastSeries.of(ForecastRole.SOLAR_PRODUCTION, "test", Units.WATT, at(-1),
                SlotSeries.hourly(at(-1), 0, 1000, 3000));
    }

    @Test
    public void aReplacedLevelPlaneLeavingDoesNotTakeTheLevelsWithIt() {
        EnergyLevelPlane old = new EnergyLevelPlane(java.util.Map.of());
        EnergyLevelPlane replacement = new EnergyLevelPlane(java.util.Map.of());
        replacement.setPlan(levels());
        service.setLevelPublisher(old);
        service.setLevelPublisher(replacement);
        service.unsetLevelPublisher(old);

        assertThat(service.plan(T0, Duration.ofHours(3)).levels, hasSize(3));

        service.unsetLevelPublisher(replacement);

        assertThat(service.plan(T0, Duration.ofHours(3)).levels, is(empty()));
    }

    @Test
    public void thePlanReportsTheLevelsAheadWithTheirPrices() {
        service.setSources(EnergyPlanServiceImplTest::levels, () -> Optional.of(prices()), Optional::empty, null);

        EnergyPlanDTO plan = service.plan(at(0).plusSeconds(600), Duration.ofHours(36));

        assertThat(plan.currency, is("EUR"));
        assertThat(plan.levels, hasSize(3));
        assertThat(plan.levels.get(0).level, is("ENCOURAGED"));
        assertThat(plan.levels.get(0).price, is(0.05));
        assertThat(plan.levels.get(1).level, is("BLOCKED"));
        assertThat(plan.levels.get(1).price, is(0.40));
        // the prices end before the last slot: no price is made up for it
        assertThat(plan.levels.get(2).price, is(nullValue()));
    }

    @Test
    public void theSolarForecastIsReportedRawAndCorrected() {
        SolarForecastCorrector corrector = new SolarForecastCorrector(new SolarForecastCorrection(learnedHalf()));
        corrector.setSources(() -> Optional.of(solar()), () -> ZoneOffset.UTC);
        service.setSources(PlannedLevelSchedule::empty, Optional::empty, () -> Optional.of(solar()), corrector);

        EnergyPlanDTO plan = service.plan(at(0), Duration.ofHours(36));

        assertThat(plan.solar, hasSize(2));
        assertThat(plan.solar.get(1).start, is(at(1).toString()));
        assertThat(plan.solar.get(1).rawW, is(3000.0));
        assertThat(plan.solar.get(1).rawKWh, is(3.0));
        assertThat(plan.solar.get(1).correctedW, is(lessThan(3000.0)));
        assertThat(plan.levels, is(empty()));
        assertThat(plan.currency, is(nullValue()));
    }

    @Test
    public void withNothingToReportEverySectionIsEmpty() {
        EnergyPlanDTO plan = service.plan(at(0), Duration.ofHours(36));

        assertThat(plan.levels, is(empty()));
        assertThat(plan.batteries, is(empty()));
        assertThat(plan.starts, is(empty()));
        assertThat(plan.solar, is(empty()));
        assertThat(plan.to, is(at(36).toString()));
    }

    @Test
    public void theHorizonIsCapped() {
        EnergyPlanDTO plan = service.plan(at(0), Duration.ofDays(30));

        assertThat(plan.to, is(at(0).plus(EnergyPlanService.MAX_HORIZON).toString()));
    }

    @Test
    public void thePlanningAlgorithmsAddTheirPlans() {
        BatchWindowAlgorithm programs = new BatchWindowAlgorithm(SteeringSettings.defaults(), () -> ZoneOffset.UTC,
                SurplusAllocation.withSettings(EngineTestFixtures.instantSwitching()));
        programs.setSeriesSources(() -> Optional.of(SlotSeries.hourly(at(0), 30, 30, 5, 5, 30, 30)), Optional::empty);
        EnergyConsumer dishwasher = EnergyConsumer
                .of("dish", "Dish_Start", BatchProfile.flat(1800, HOUR.multipliedBy(2)), 60)
                .withDemand(Demand.of(new QuantityType<>(1.5, Units.KILOWATT_HOUR), Deadline.at(at(6))));
        programs.evaluate(EnergyContext.builder(at(0), EnergyLevel.NORMAL).gridWatts(0)
                .participant(ParticipantState.of(dishwasher).withReportedState("OFF").withLastChangedAt(at(-1)))
                .build());
        service.addAlgorithm(programs);
        service.addAlgorithm(
                new DefaultSurplusAlgorithm(SurplusAllocation.withSettings(EngineTestFixtures.instantSwitching())));

        EnergyPlanDTO plan = service.plan(at(0), Duration.ofHours(36));

        assertThat(plan.starts, hasSize(1));
        assertThat(plan.starts.get(0).participantId, is("dish"));
        assertThat(plan.starts.get(0).start, is(at(2).toString()));

        service.removeAlgorithm(programs);
        assertThat(service.plan(at(0), Duration.ofHours(36)).starts, is(empty()));
    }

    @Test
    public void aMeanPriceNeedsTheWholeSpanPriced() {
        List<Slot> slots = List.of(new Slot(at(0), at(1), 0.10), new Slot(at(1), at(2), 0.30));

        assertThat(EnergyPlanServiceImpl.meanPrice(slots, at(0), at(2)), is(0.2));
        assertThat(EnergyPlanServiceImpl.meanPrice(slots, at(1), at(3)), is(nullValue()));
    }

    private static SolarForecastCorrection.State learnedHalf() {
        SolarForecastCorrection.State state = new SolarForecastCorrection.State();
        state.learned = 0.5;
        state.days = 10;
        return state;
    }
}
