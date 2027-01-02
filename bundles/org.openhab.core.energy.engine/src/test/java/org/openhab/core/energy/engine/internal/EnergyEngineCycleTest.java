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
package org.openhab.core.energy.engine.internal;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.openhab.core.energy.engine.internal.EngineTestFixtures.*;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import javax.measure.quantity.Power;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.openhab.core.config.core.status.ConfigStatusMessage;
import org.openhab.core.energy.ChargeMode;
import org.openhab.core.energy.ControlAction;
import org.openhab.core.energy.EnergyConsumer;
import org.openhab.core.energy.EnergyLevel;
import org.openhab.core.energy.EnergyParticipant;
import org.openhab.core.energy.EnergyProvider;
import org.openhab.core.energy.LevelGate;
import org.openhab.core.energy.ModeControllableProfile;
import org.openhab.core.energy.ProviderRole;
import org.openhab.core.energy.SimpleProfile;
import org.openhab.core.energy.engine.ActuationSink;
import org.openhab.core.energy.engine.Decision;
import org.openhab.core.energy.engine.EnergyContext;
import org.openhab.core.energy.engine.support.SteeringSettings;
import org.openhab.core.energy.surplus.internal.ControllableSurplusAlgorithm;
import org.openhab.core.energy.surplus.internal.SurplusAllocation;
import org.openhab.core.library.types.DecimalType;
import org.openhab.core.library.types.OnOffType;
import org.openhab.core.library.types.QuantityType;
import org.openhab.core.library.unit.Units;
import org.openhab.core.types.UnDefType;

/**
 * The engine spine end to end: one snapshot per cycle, the shadow default, the master stop, the acknowledgement
 * window, the electrical-limit floor applied to a script-contributed algorithm, and the fixed cadence.
 * <p>
 * Every test drives the engine through {@code runCycleNow()} on the test thread with a mocked scheduler, so a cycle
 * is a plain function call and nothing is timing-dependent.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class EnergyEngineCycleTest {

    private final MutableClock clock = new MutableClock(T0);
    private final MapItemStateReader reader = new MapItemStateReader();
    private final RecordingSink sink = new RecordingSink();
    private final ScheduledExecutorService scheduler = mock(ScheduledExecutorService.class);

    private final EnergyProvider grid = EnergyProvider.of("grid", "Grid_Power", ProviderRole.GRID);

    private EnergyEngine engine(Map<String, Object> configuration, EnergyParticipant... participants) {
        EnergyEngine engine = new EnergyEngine(scheduler, clock, reader, withRecordingSink(configuration));
        engine.setParticipantSnapshotSource(new FixedParticipants(participants));
        engine.addActuationSink(sink);
        engine.activate();
        return engine;
    }

    @Test
    public void aFreshInstallComputesLogsAndWritesNothing() {
        EnergyConsumer heating = simple("heating", 1, 3000);
        reader.putWatts("Grid_Power", 4000);
        EnergyEngine engine = engine(Map.of(), grid, heating);
        engine.addAlgorithm(instantSurplus());

        CycleOutcome outcome = engine.runCycleNow();

        assertThat(engine.isShadow(), is(true));
        assertThat(outcome.shadowed(), hasSize(1));
        assertThat(outcome.shadowed().get(0).action(), is(ControlAction.on()));
        assertThat(outcome.applied(), is(empty()));
        assertThat(sink.dispatched(), is(empty()));
    }

    @Test
    public void everyAlgorithmOfACycleSeesTheSameSnapshot() {
        EnergyConsumer heating = simple("heating", 1, 3000);
        reader.putWatts("Grid_Power", 4000);
        EnergyEngine engine = engine(Map.of(), grid, heating);
        List<EnergyContext> seen = new ArrayList<>();

        engine.registerAlgorithm("first", 1, context -> {
            seen.add(context);
            // the world moves while the cycle is running; the snapshot must not
            reader.putWatts("Grid_Power", 0);
            return List.of();
        });
        engine.registerAlgorithm("second", 2, context -> {
            seen.add(context);
            return List.of();
        });

        engine.runCycleNow();

        assertThat(seen, hasSize(2));
        assertThat(seen.get(1), sameInstance(seen.get(0)));
        assertThat(seen.get(0).surplusWatts().getAsDouble(), is(4000.0));

        engine.runCycleNow();
        assertThat(seen.get(2).surplusWatts().getAsDouble(), is(0.0));
    }

    @Test
    public void twoConsumersOfOneCycleAreJudgedAgainstTheSameSurplusFigure() {
        EnergyConsumer heating = simple("heating", 1, 3000);
        EnergyConsumer boiler = simple("boiler", 2, 3000);
        reader.putWatts("Grid_Power", 4000);
        EnergyEngine engine = engine(Map.of(), grid, heating, boiler);
        engine.addAlgorithm(instantSurplus());

        CycleOutcome outcome = engine.runCycleNow();

        assertThat(outcome.shadowed(), hasSize(1));
        assertThat(outcome.shadowed().get(0).participantId(), is("heating"));
    }

    @Test
    public void theBudgetIsEnforcedOnWhateverTheAlgorithmProposed() {
        EnergyConsumer heating = simple("heating", 1, 9000);
        EnergyConsumer boiler = simple("boiler", 2, 3000);
        reader.putWatts("Grid_Power", 12000);
        EnergyEngine engine = engine(Map.of("budget", 10000), grid, heating, boiler);
        engine.addAlgorithm(instantSurplus());

        CycleOutcome outcome = engine.runCycleNow();

        assertThat(outcome.shadowed(), hasSize(1));
        assertThat(outcome.shadowed().get(0).participantId(), is("heating"));
        assertThat(outcome.withStatus(DecisionStatus.DEFERRED), hasSize(1));
        assertThat(outcome.withStatus(DecisionStatus.DEFERRED).get(0).participantId(), is("boiler"));
    }

    @Test
    public void aLimitSetFromOutsideIsEnforcedLikeTheBudget() {
        EnergyConsumer heating = simple("heating", 1, 9000);
        EnergyConsumer boiler = simple("boiler", 2, 3000);
        reader.putWatts("Grid_Power", 12000).putWatts("Grid_Limit", 10000);
        EnergyEngine engine = engine(Map.of("limitItem", "Grid_Limit"), grid, heating, boiler);
        engine.addAlgorithm(instantSurplus());

        CycleOutcome limited = engine.runCycleNow();

        assertThat(limited.shadowed(), hasSize(1));
        assertThat(limited.shadowed().get(0).participantId(), is("heating"));
        assertThat(limited.withStatus(DecisionStatus.DEFERRED).get(0).participantId(), is("boiler"));

        reader.put("Grid_Limit", UnDefType.UNDEF);

        assertThat(engine.runCycleNow().withStatus(DecisionStatus.DEFERRED), is(empty()));
    }

    @Test
    public void aLimitSetFromOutsideSwitchesARunningLoadOff() {
        EnergyConsumer boiler = simple("boiler", 2, 3000).withMeasurement("Boiler_Power");
        reader.putWatts("Grid_Power", -5000).putWatts("Boiler_Power", 3000).put("boiler_Switch", OnOffType.ON);
        EnergyEngine engine = engine(Map.of("shadow", false, "limitItem", "Grid_Limit"), grid, boiler);
        engine.addAlgorithm(new PhaseOverloadAlgorithm(SteeringSettings.defaults()));

        engine.runCycleNow();
        assertThat(sink.dispatched(), is(empty()));

        reader.putWatts("Grid_Limit", 4200);
        engine.runCycleNow();

        assertThat(sink.dispatched(), hasSize(1));
        assertThat(sink.dispatched().get(0).action(), is(ControlAction.off()));
    }

    @Test
    public void aCarTheSunCarriesIsReducedByTheImportThatIsTooMuchAndNotStopped() {
        EnergyConsumer car = wallbox("car", 1, 6, 32).withPhases(Set.of(1, 2, 3)).withMeasurement("Car_Power");
        EnergyProvider pv = EnergyProvider.of("pv", "Pv_Power", ProviderRole.PV);
        // 4000 W of house load and 11040 W of charging, 10000 W of it from the sun
        reader.putWatts("Grid_Power", -5040).putWatts("Pv_Power", 10000).putWatts("Car_Power", 11040).put("car_Current",
                new QuantityType<>(16, Units.AMPERE));
        EnergyEngine engine = engine(Map.of("shadow", false, "budget", 4000), grid, pv, car);
        engine.addAlgorithm(new PhaseOverloadAlgorithm(SteeringSettings.defaults()));

        engine.runCycleNow();

        // 1040 W off 11040 W is 14 A on three phases
        assertThat(sink.dispatched(), hasSize(1));
        assertThat(sink.dispatched().get(0).action(), is(ControlAction.amperes(14)));
    }

    /** Files what a car at this current draws and what a site with 4000 W of house load and 10000 W of sun imports. */
    private void sunnySiteWithCarAt(double amperes) {
        reader.putWatts("Grid_Power", -(4000 + amperes * 690 - 10000)).putWatts("Pv_Power", 10000)
                .putWatts("Car_Power", amperes * 690).put("car_Current", new QuantityType<>(amperes, Units.AMPERE));
    }

    private double lastCurrent(double before) {
        List<ControlAction> commands = commands();
        if (commands.isEmpty()) {
            return before;
        }
        return commands.getLast() instanceof ControlAction.SetCurrent current
                ? current.current().toUnit(Units.AMPERE).doubleValue()
                : 0;
    }

    @Test
    public void aCarTheSunCarriesIsTurnedDownToWhatTheSunGivesAndNeverStopped() {
        EnergyConsumer car = wallbox("car", 1, 6, 32).withPhases(Set.of(1, 2, 3)).withMeasurement("Car_Power");
        EnergyProvider pv = EnergyProvider.of("pv", "Pv_Power", ProviderRole.PV);
        EnergyEngine engine = engine(Map.of("shadow", false, "budget", 4000), grid, pv, car);
        engine.addAlgorithm(new PhaseOverloadAlgorithm(SteeringSettings.defaults()));
        engine.addAlgorithm(new ControllableSurplusAlgorithm(SurplusAllocation.withSettings(instantSwitching())));

        double amperes = 16;
        for (int cycle = 0; cycle < 6; cycle++) {
            sunnySiteWithCarAt(amperes);
            engine.runCycleNow();
            amperes = lastCurrent(amperes);
            clock.advance(Duration.ofSeconds(60));
        }

        // the sun leaves 6000 W next to the house, 8 A on three phases
        assertThat(commands(), contains(ControlAction.amperes(8)));
    }

    @Test
    public void aReductionOnASunnySiteIsNotTurnedIntoAStopByTheBooks() {
        EnergyConsumer car = wallbox("car", 1, 6, 32).withPhases(Set.of(1, 2, 3)).withMeasurement("Car_Power");
        EnergyProvider pv = EnergyProvider.of("pv", "Pv_Power", ProviderRole.PV);
        EnergyEngine engine = engine(Map.of("shadow", false, "budget", 4000), grid, pv, car);
        engine.addAlgorithm(new PhaseOverloadAlgorithm(SteeringSettings.defaults()));
        engine.registerAlgorithm("less", 5,
                context -> List.of(Decision.of("car", ControlAction.amperes(10), "less", 5)));

        double amperes = 14;
        for (int cycle = 0; cycle < 4; cycle++) {
            sunnySiteWithCarAt(amperes);
            engine.runCycleNow();
            amperes = lastCurrent(amperes);
            clock.advance(Duration.ofSeconds(60));
        }

        assertThat(commands(), not(empty()));
        assertThat(commands(), everyItem(is(ControlAction.amperes(10))));
    }

    @Test
    public void aBoilerSwitchedOffForTheFuseIsNotSwitchedOnAgainTheNextMinute() {
        EnergyConsumer boiler = simple("boiler", 2, 2000).withMeasurement("Boiler_Power")
                .withChargeMode(ChargeMode.FAST, null);
        EnergyEngine engine = engine(Map.of("shadow", false, "budget", 10000), grid, boiler);
        engine.addAlgorithm(new PhaseOverloadAlgorithm(SteeringSettings.defaults()));
        engine.addAlgorithm(instantSurplus());
        // the boiler draws 200 W more than it declares, next to 8000 W of house load
        reader.putWatts("Grid_Power", -10200).putWatts("Boiler_Power", 2200).put("boiler_Switch", OnOffType.ON);

        engine.runCycleNow();
        assertThat(commands(), contains(ControlAction.off()));

        reader.putWatts("Grid_Power", -8000).putWatts("Boiler_Power", 0).put("boiler_Switch", OnOffType.OFF);
        for (int cycle = 0; cycle < 4; cycle++) {
            clock.advance(Duration.ofSeconds(60));
            CycleOutcome outcome = engine.runCycleNow();
            assertThat(outcome.outcomes().stream().map(made -> made.decision().reason()).toList(),
                    hasItem(startsWith("switched off for the fuse at")));
        }
        assertThat(commands(), contains(ControlAction.off()));

        // the wait is over, and the house uses 300 W less, so that the 2200 W of the boiler fit
        clock.advance(Duration.ofSeconds(60));
        reader.putWatts("Grid_Power", -7700);
        engine.runCycleNow();
        assertThat(commands(), contains(ControlAction.off(), ControlAction.on()));
    }

    @Test
    public void aBoilerThatDrawsMoreThanItsRatingIsNotSwitchedOnAndOffAllDay() {
        EnergyConsumer boiler = simple("boiler", 2, 2000).withMeasurement("Boiler_Power")
                .withChargeMode(ChargeMode.FAST, null);
        EnergyEngine engine = engine(Map.of("shadow", false, "budget", 10000), grid, boiler);
        engine.addAlgorithm(new PhaseOverloadAlgorithm(SteeringSettings.defaults()));
        engine.addAlgorithm(instantSurplus());

        boolean on = true;
        int starts = 0;
        for (int minute = 0; minute < 30; minute++) {
            // the boiler draws 200 W more than it declares, and fits next to the house load every other minute only
            double house = minute % 2 == 0 ? 8000 : 7700;
            reader.putWatts("Grid_Power", -house - (on ? 2200 : 0)).putWatts("Boiler_Power", on ? 2200 : 0)
                    .put("boiler_Switch", on ? OnOffType.ON : OnOffType.OFF);
            int sent = commands().size();
            engine.runCycleNow();
            for (ControlAction command : commands().subList(sent, commands().size())) {
                on = ControlAction.on().equals(command);
                starts += on ? 1 : 0;
            }
            clock.advance(Duration.ofSeconds(60));
        }

        assertThat(starts, is(2));
        assertThat(on, is(false));
    }

    private EnergyEngine fastCarOnABudgetOf17250() {
        EnergyConsumer car = wallbox("car", 1, 6, 32).withPhases(Set.of(1, 2, 3)).withMeasurement("Car_Power")
                .withChargeMode(ChargeMode.FAST, null);
        EnergyEngine engine = engine(Map.of("shadow", false, "budget", 17250), grid, car);
        engine.addAlgorithm(new PhaseOverloadAlgorithm(SteeringSettings.defaults()));
        engine.addAlgorithm(new ControllableSurplusAlgorithm(SurplusAllocation.withSettings(instantSwitching())));
        return engine;
    }

    @Test
    public void aCarInFastModeDoesNotSwingWhereTheMainsIsAboveItsNominalVoltage() {
        EnergyEngine engine = fastCarOnABudgetOf17250();

        double amperes = 22;
        for (int minute = 0; minute < 15; minute++) {
            // 1700 W of other load, and 241 V on every phase of the car
            reader.putWatts("Grid_Power", -1700 - amperes * 723).putWatts("Car_Power", amperes * 723).put("car_Current",
                    new QuantityType<>(amperes, Units.AMPERE));
            engine.runCycleNow();
            amperes = lastCurrent(amperes);
            clock.advance(Duration.ofSeconds(60));
        }

        assertThat(commands(), not(empty()));
        assertThat(commands(), everyItem(is(ControlAction.amperes(21))));
    }

    @Test
    public void aCarWhoseFullCurrentFitsOnPaperOnlyIsNotRaisedIntoAnOverloadAgain() {
        EnergyConsumer car = wallbox("car", 1, 6, 32).withPhases(Set.of(1, 2, 3)).withMeasurement("Car_Power")
                .withChargeMode(ChargeMode.FAST, null);
        EnergyEngine engine = engine(Map.of("shadow", false, "budget", 36570), grid, car);
        engine.addAlgorithm(new PhaseOverloadAlgorithm(SteeringSettings.defaults()));
        engine.addAlgorithm(new ControllableSurplusAlgorithm(SurplusAllocation.withSettings(instantSwitching())));

        double amperes = 32;
        for (int minute = 0; minute < 15; minute++) {
            // 14000 W of other load, and 240 V on every phase: 32 A are 22080 W on paper and 23040 W at the meter
            reader.putWatts("Grid_Power", -14000 - amperes * 720).putWatts("Car_Power", amperes * 720)
                    .put("car_Current", new QuantityType<>(amperes, Units.AMPERE));
            engine.runCycleNow();
            amperes = lastCurrent(amperes);
            clock.advance(Duration.ofSeconds(60));
        }

        assertThat(commands(), not(empty()));
        assertThat(commands(), everyItem(is(ControlAction.amperes(31))));
    }

    @Test
    public void aCarTurnedDownWhileAnOvenRunsIsNotRaisedAgainForFiveMinutes() {
        EnergyEngine engine = fastCarOnABudgetOf17250();

        double amperes = 22;
        List<Integer> raisedAt = new ArrayList<>();
        for (int minute = 0; minute < 12; minute++) {
            // 1700 W of other load, and an oven of 2300 W in the first minute
            reader.putWatts("Grid_Power", -1700 - (minute == 0 ? 2300 : 0) - amperes * 690)
                    .putWatts("Car_Power", amperes * 690).put("car_Current", new QuantityType<>(amperes, Units.AMPERE));
            engine.runCycleNow();
            if (lastCurrent(amperes) > amperes) {
                raisedAt.add(minute);
            }
            amperes = lastCurrent(amperes);
            clock.advance(Duration.ofSeconds(60));
        }

        assertThat(commands().get(0), is(ControlAction.amperes(19)));
        assertThat(raisedAt, contains(5));
        assertThat(amperes, is(22.0));
    }

    @Test
    public void aCarWhoseOwnMeterLagsIsNotRaisedIntoAnOverloadedPhase() {
        EnergyConsumer car = wallbox("car", 1, 6, 32).withMeasurement("Car_Power").withChargeMode(ChargeMode.FAST,
                null);
        EnergyEngine engine = engine(Map.of("shadow", false, "phaseCurrentLimit", 25),
                grid.withPhaseItems(Map.of(1, "Grid_L1", 2, "Grid_L2", 3, "Grid_L3")), car);
        engine.addAlgorithm(new PhaseOverloadAlgorithm(SteeringSettings.defaults()));
        engine.addAlgorithm(new ControllableSurplusAlgorithm(SurplusAllocation.withSettings(instantSwitching())));

        double amperes = 7;
        for (int minute = 0; minute < 10; minute++) {
            // 1000 W on every phase and an oven of 3000 W on the first; the car was turned down from 20 A to 7 A,
            // and its own meter shows that only after five minutes
            double onAPhase = 1000 + amperes * 230;
            reader.putWatts("Grid_L1", -onAPhase - 3000).putWatts("Grid_L2", -onAPhase).putWatts("Grid_L3", -onAPhase)
                    .putWatts("Grid_Power", -3 * onAPhase - 3000)
                    .putWatts("Car_Power", minute < 5 ? 13800 : amperes * 690)
                    .put("car_Current", new QuantityType<>(amperes, Units.AMPERE));
            engine.runCycleNow();
            amperes = lastCurrent(amperes);
            assertThat(amperes, is(7.0));
            clock.advance(Duration.ofSeconds(60));
        }
    }

    @Test
    public void aChargerThatHoldsItsMinimumChargesAgainAfterTheCookingThatStoppedIt() {
        EnergyConsumer car = holdingWallbox("car", 1, 6, 16).withPhases(Set.of(1)).withMeasurement("Car_Power");
        EnergyEngine engine = engine(Map.of("shadow", false, "budget", 8000), grid, car);
        engine.addAlgorithm(new PhaseOverloadAlgorithm(SteeringSettings.defaults()));
        engine.addAlgorithm(new ControllableSurplusAlgorithm(SurplusAllocation.withSettings(instantSwitching())));

        double amperes = 16;
        for (int minute = 0; minute < 45; minute++) {
            // cooking takes 7000 W for half an hour and 500 W is used after it, without any sun
            reader.putWatts("Grid_Power", -(minute < 30 ? 7000 : 500) - amperes * 230)
                    .putWatts("Car_Power", amperes * 230).put("car_Current", new QuantityType<>(amperes, Units.AMPERE));
            engine.runCycleNow();
            amperes = lastCurrent(amperes);
            if (minute == 29) {
                assertThat(amperes, is(0.0));
            }
            clock.advance(Duration.ofSeconds(60));
        }

        assertThat(commands(), contains(ControlAction.amperes(6), ControlAction.stop(), ControlAction.amperes(6)));
        assertThat(amperes, is(6.0));
    }

    @Test
    public void aMasterStopEndsTheWaitOfALoadSwitchedOffForTheFuse() {
        EnergyConsumer boiler = simple("boiler", 2, 2000).withMeasurement("Boiler_Power")
                .withChargeMode(ChargeMode.FAST, null);
        EnergyEngine engine = engine(Map.of("shadow", false, "budget", 10000), grid, boiler);
        engine.addAlgorithm(new PhaseOverloadAlgorithm(SteeringSettings.defaults()));
        engine.addAlgorithm(instantSurplus());
        reader.putWatts("Grid_Power", -10200).putWatts("Boiler_Power", 2200).put("boiler_Switch", OnOffType.ON);
        engine.runCycleNow();
        reader.putWatts("Grid_Power", -8000).putWatts("Boiler_Power", 0).put("boiler_Switch", OnOffType.OFF);

        engine.setStopped(true);
        engine.setStopped(false);
        clock.advance(Duration.ofSeconds(60));
        engine.runCycleNow();

        assertThat(commands(), contains(ControlAction.off(), ControlAction.on()));
    }

    @Test
    public void aCarWithoutDeclaredPhasesSettlesOnOneCurrentWhereEveryPhaseIsRead() {
        EnergyConsumer car = wallbox("car", 1, 6, 32).withMeasurement("Car_Power");
        EnergyEngine engine = engine(Map.of("shadow", false, "phaseCurrentLimit", 25),
                grid.withPhaseItems(Map.of(1, "Grid_L1", 2, "Grid_L2", 3, "Grid_L3")), car);
        engine.registerAlgorithm("fast", 1,
                context -> List.of(Decision.of("car", ControlAction.amperes(32), "fast", 1)));

        double amperes = 16;
        for (int cycle = 0; cycle < 6; cycle++) {
            // 1000 W of other load on every phase, and the car on all three
            reader.putWatts("Grid_Power", -3000 - amperes * 690).putWatts("Car_Power", amperes * 690).put("car_Current",
                    new QuantityType<>(amperes, Units.AMPERE));
            for (int phase = 1; phase <= 3; phase++) {
                reader.putWatts("Grid_L" + phase, -1000 - amperes * 230);
            }
            engine.runCycleNow();
            amperes = sink.dispatched().getLast().action() instanceof ControlAction.SetCurrent sent
                    ? sent.current().doubleValue()
                    : 0;
            clock.advance(Duration.ofSeconds(60));
        }

        // 4750 W is free on every phase next to the other load, 20 A
        assertThat(sink.dispatched().stream().map(Decision::action).distinct().toList(),
                contains(ControlAction.amperes(20)));
    }

    /** What was sent to one device, leaving out the decisions that only keep it as it is. */
    private List<ControlAction> commandsTo(String id) {
        return sink.dispatched().stream().filter(decision -> decision.participantId().equals(id)).map(Decision::action)
                .filter(action -> !(action instanceof ControlAction.Hold)).toList();
    }

    @Test
    public void aChargerThatStoppedAnsweringDoesNotKeepTheSecondCarFromBeingTurnedDown() {
        EnergyConsumer first = wallbox("car1", 1, 6, 32).withPhases(Set.of(1, 2, 3)).withMeasurement("Car1_Power");
        EnergyConsumer second = wallbox("car2", 2, 6, 32).withPhases(Set.of(1, 2, 3)).withMeasurement("Car2_Power");
        EnergyEngine engine = engine(Map.of("shadow", false, "phaseCurrentLimit", 53, "ackWindow", 30),
                grid.withPhaseItems(Map.of(1, "Grid_L1", 2, "Grid_L2", 3, "Grid_L3")), first, second);
        engine.addAlgorithm(new PhaseOverloadAlgorithm(SteeringSettings.defaults()));
        // the first charger has lost its connection: it goes on charging at 32 A and its Item never changes
        reader.putWatts("Car1_Power", 22080).put("car1_Current", new QuantityType<>(32, Units.AMPERE));

        double amperes = 32;
        double onEveryPhase = 0;
        for (int cycle = 0; cycle < 40; cycle++) {
            // 5 A of house load next to both cars on every phase of 53 A
            onEveryPhase = 5 + 32 + amperes;
            reader.putWatts("Grid_Power", -3 * 230 * onEveryPhase).putLastUpdate("Grid_Power", clock.instant());
            for (int phase = 1; phase <= 3; phase++) {
                reader.putWatts("Grid_L" + phase, -230 * onEveryPhase).putLastUpdate("Grid_L" + phase, clock.instant());
            }
            reader.putWatts("Car2_Power", amperes * 690).put("car2_Current", new QuantityType<>(amperes, Units.AMPERE));
            engine.runCycleNow();
            List<ControlAction> sent = commandsTo("car2");
            amperes = sent.isEmpty() ? amperes : ((ControlAction.SetCurrent) sent.getLast()).current().doubleValue();
            if (cycle == 3) {
                // 45 s: the acknowledgement window of the first charger is over, and it still reports 32 A
                assertThat(sent, contains(ControlAction.amperes(16)));
            }
            clock.advance(Duration.ofSeconds(15));
        }

        assertThat(commandsTo("car2"), contains(ControlAction.amperes(16)));
        assertThat(onEveryPhase, is(53.0));
    }

    /** Two cars on three phases of 53 A each, with the overload response. */
    private EnergyEngine twoCarsOn53A(Map<String, Object> configuration) {
        EnergyConsumer first = wallbox("car1", 1, 6, 32).withPhases(Set.of(1, 2, 3)).withMeasurement("Car1_Power");
        EnergyConsumer second = wallbox("car2", 2, 6, 32).withPhases(Set.of(1, 2, 3)).withMeasurement("Car2_Power");
        EnergyEngine engine = engine(configuration,
                grid.withPhaseItems(Map.of(1, "Grid_L1", 2, "Grid_L2", 3, "Grid_L3")), first, second);
        engine.addAlgorithm(new PhaseOverloadAlgorithm(SteeringSettings.defaults()));
        return engine;
    }

    /** Files a grid reading taken just now that shows this many amperes on every phase. */
    private void gridReads(double amperesOnEveryPhase) {
        reader.putWatts("Grid_Power", -690 * amperesOnEveryPhase).putLastUpdate("Grid_Power", clock.instant());
        for (int phase = 1; phase <= 3; phase++) {
            reader.putWatts("Grid_L" + phase, -230 * amperesOnEveryPhase).putLastUpdate("Grid_L" + phase,
                    clock.instant());
        }
    }

    @Test
    public void aCarThatDrawsMoreThanItsLimitSaysDoesNotCostTheOtherCarItsCurrent() {
        EnergyEngine engine = twoCarsOn53A(Map.of("shadow", false, "phaseCurrentLimit", 53));
        engine.registerAlgorithm("fast", 1,
                context -> List.of(Decision.of("car2", ControlAction.amperes(32), "fast", 1)));
        // the limit Item of the first car says 6 A, and the car goes on drawing 32 A
        reader.putWatts("Car1_Power", 22080).put("car1_Current", new QuantityType<>(6, Units.AMPERE));

        double amperes = 16;
        for (int cycle = 0; cycle < 6; cycle++) {
            // 1000 W of house load on every phase next to both cars: 12040 W on a phase of 12190 W
            gridReads(1000.0 / 230 + 32 + amperes);
            reader.putWatts("Car2_Power", amperes * 690).put("car2_Current", new QuantityType<>(amperes, Units.AMPERE));
            engine.runCycleNow();
            List<ControlAction> sent = commandsTo("car2");
            amperes = sent.isEmpty() ? amperes
                    : sent.getLast() instanceof ControlAction.SetCurrent current ? current.current().doubleValue() : 0;
            clock.advance(Duration.ofSeconds(60));
        }

        // 11490 W is free next to the house and what the first car draws, 16 A
        assertThat(commandsTo("car2"), everyItem(is(ControlAction.amperes(16))));
        assertThat(commandsTo("car1"), is(empty()));
        assertThat(amperes, is(16.0));
    }

    @Test
    public void whatTheResponseNotedWhileEverythingWasInShadowIsNotCarriedIntoLiveOperation() {
        EnergyEngine engine = twoCarsOn53A(Map.of("shadow", true, "phaseCurrentLimit", 53));
        reader.putWatts("Car1_Power", 22080).put("car1_Current", new QuantityType<>(32, Units.AMPERE));
        reader.putWatts("Car2_Power", 22080).put("car2_Current", new QuantityType<>(32, Units.AMPERE));

        // both cars at 32 A next to 5 A of house load, and nothing is sent: the report goes on asking the first car
        for (int cycle = 0; cycle < 6; cycle++) {
            gridReads(5 + 32 + 32);
            CycleOutcome outcome = engine.runCycleNow();
            assertThat(outcome.shadowed().stream().map(Decision::participantId).distinct().toList(), contains("car1"));
            clock.advance(Duration.ofSeconds(60));
        }
        assertThat(sink.dispatched(), is(empty()));

        engine.setShadow(false);
        gridReads(5 + 32 + 32);
        engine.runCycleNow();

        // 16 A too much on every phase: the first car gives them, and nothing else is touched
        assertThat(sink.dispatched(), hasSize(1));
        assertThat(sink.dispatched().get(0).participantId(), is("car1"));
        assertThat(sink.dispatched().get(0).action(), is(ControlAction.amperes(16)));
    }

    @Test
    public void whatTheResponseNotedWhileCommandsWereOnlyLoggedIsGoneOnceATargetIsChosen() {
        Map<String, Object> settings = Map.of("shadow", false, "phaseCurrentLimit", 53);
        EnergyEngine engine = twoCarsOn53A(settings);
        Map<String, Object> logged = new HashMap<>(settings);
        logged.put("actuationSink", LoggingActuationSink.ID);
        engine.modified(logged);
        reader.putWatts("Car1_Power", 22080).put("car1_Current", new QuantityType<>(32, Units.AMPERE));
        reader.putWatts("Car2_Power", 22080).put("car2_Current", new QuantityType<>(32, Units.AMPERE));

        // both cars at 32 A next to 5 A of house load, and no command reaches them
        for (int cycle = 0; cycle < 6; cycle++) {
            gridReads(5 + 32 + 32);
            engine.runCycleNow();
            clock.advance(Duration.ofSeconds(60));
        }
        assertThat(sink.dispatched(), is(empty()));

        engine.modified(withRecordingSink(settings));
        gridReads(5 + 32 + 32);
        engine.runCycleNow();

        // 16 A too much on every phase: the first car gives them, and nothing else is touched
        assertThat(sink.dispatched(), hasSize(1));
        assertThat(sink.dispatched().get(0).participantId(), is("car1"));
        assertThat(sink.dispatched().get(0).action(), is(ControlAction.amperes(16)));
    }

    @Test
    public void aCarThatDrawsFarMoreThanItsSetpointIsNotStoppedForBeingAskedOneAmpereMore() {
        EnergyConsumer car = wallbox("car", 1, 6, 32).withPhases(Set.of(1, 2, 3)).withMeasurement("Car_Power");
        EnergyEngine engine = engine(Map.of("shadow", false, "budget", 17250), grid,
                EnergyProvider.of("solar", "Solar_Power", ProviderRole.PV), car);
        engine.registerAlgorithm("surplus", 1,
                context -> List.of(Decision.of("car", ControlAction.amperes(14), "surplus", 1)));
        // 3000 W of house load and a car that says 13 A and draws 32 A, 12000 W of it from the sun
        reader.putWatts("Grid_Power", -13080).putWatts("Solar_Power", 12000).putWatts("Car_Power", 22080)
                .put("car_Current", new QuantityType<>(13, Units.AMPERE));

        engine.runCycleNow();

        assertThat(commandsTo("car"), contains(ControlAction.amperes(14)));
    }

    @Test
    public void anAlgorithmInShadowDoesNotSteerThroughTheAnswerToAnOverload() {
        EnergyConsumer car = wallbox("car", 1, 6, 32).withPhases(Set.of(1, 2, 3)).withMeasurement("Car_Power");
        EnergyProvider pv = EnergyProvider.of("pv", "Pv_Power", ProviderRole.PV);
        EnergyEngine engine = engine(
                Map.of("shadow", false, "budget", 4000, "shadowedAlgorithms", ControllableSurplusAlgorithm.ID), grid,
                pv, car);
        engine.addAlgorithm(new PhaseOverloadAlgorithm(SteeringSettings.defaults()));
        engine.addAlgorithm(new ControllableSurplusAlgorithm(SurplusAllocation.withSettings(instantSwitching())));

        double amperes = 16;
        for (int cycle = 0; cycle < 8; cycle++) {
            sunnySiteWithCarAt(amperes);
            engine.runCycleNow();
            amperes = lastCurrent(amperes);
            clock.advance(Duration.ofSeconds(60));
        }

        // 1040 W too much is imported, 14 A; the 8 A the watched algorithm would set are only logged
        assertThat(commands(), contains(ControlAction.amperes(14)));
        assertThat(sink.dispatched().stream().map(Decision::algorithmId).distinct().toList(),
                contains(PhaseOverloadAlgorithm.ID));
    }

    @Test
    public void aLoadThatMissedItsSwitchOffForTheFuseIsStillSwitchedOffByAnotherAlgorithm() {
        EnergyConsumer boiler = simple("boiler", 2, 2000).withMeasurement("Boiler_Power");
        EnergyEngine engine = engine(Map.of("shadow", false, "budget", 10000, "ackWindow", 30), grid, boiler);
        engine.addAlgorithm(new PhaseOverloadAlgorithm(SteeringSettings.defaults()));
        engine.registerAlgorithm("timer", 5,
                context -> List.of(Decision.of("boiler", ControlAction.off(), "timer", 5)));
        reader.putWatts("Grid_Power", -10400).putWatts("Boiler_Power", 2000).put("boiler_Switch", OnOffType.ON);
        engine.runCycleNow();
        assertThat(sink.dispatched().stream().map(Decision::algorithmId).toList(), contains(PhaseOverloadAlgorithm.ID));

        // the telegram was lost: the boiler is still on, and the oven that caused the overload is off
        reader.putWatts("Grid_Power", -8500);
        clock.advance(Duration.ofSeconds(60));
        engine.runCycleNow();

        assertThat(commands(), contains(ControlAction.off(), ControlAction.off()));
        assertThat(sink.dispatched().getLast().algorithmId(), is("timer"));
    }

    /** What was sent to a device, leaving out the decisions that only keep one as it is. */
    private List<ControlAction> commands() {
        return sink.dispatched().stream().map(Decision::action)
                .filter(action -> !(action instanceof ControlAction.Hold)).toList();
    }

    @Test
    public void aPhaseTheSunFeedsIsLeftAloneWhileItsImportIsWithinTheBudget() {
        EnergyConsumer first = simple("first", 1, 3000).withPhases(Set.of(1)).withMeasurement("First_Power");
        EnergyConsumer second = simple("second", 2, 3200).withPhases(Set.of(1)).withMeasurement("Second_Power");
        // 6200 W of heating and 300 W of other load on phase 1, 3000 W of it from the sun
        reader.putWatts("Grid_Power", -3500).putWatts("Grid_L1", -3500).putWatts("First_Power", 3000)
                .putWatts("Second_Power", 3200).put("first_Switch", OnOffType.ON).put("second_Switch", OnOffType.ON);
        EnergyEngine engine = engine(Map.of("shadow", false, "phaseBudgets", "1:5750"),
                grid.withPhaseItems(Map.of(1, "Grid_L1")), first, second);
        engine.addAlgorithm(new PhaseOverloadAlgorithm(SteeringSettings.defaults()));

        for (int cycle = 0; cycle < 3; cycle++) {
            engine.runCycleNow();
            clock.advance(Duration.ofSeconds(60));
        }

        assertThat(sink.dispatched(), is(empty()));
    }

    @Test
    public void aGridMeterThatLagsTheSwitchDoesNotCostTheNextLoad() {
        EnergyConsumer boiler = simple("boiler", 2, 3000).withMeasurement("Boiler_Power");
        EnergyConsumer car = wallbox("car", 1, 6, 32).withPhases(Set.of(1, 2, 3)).withMeasurement("Car_Power");
        reader.putWatts("Grid_Power", -12000).putLastUpdate("Grid_Power", T0.minusSeconds(10));
        reader.putWatts("Boiler_Power", 3000).put("boiler_Switch", OnOffType.ON).putWatts("Car_Power", 4140)
                .put("car_Current", new QuantityType<>(6, Units.AMPERE));
        EnergyEngine engine = engine(Map.of("shadow", false, "budget", 10000), grid, boiler, car);
        engine.addAlgorithm(new PhaseOverloadAlgorithm(SteeringSettings.defaults()));

        engine.runCycleNow();
        assertThat(commands(), contains(ControlAction.off()));

        // the boiler is off, and the grid meter has not been read again
        reader.putWatts("Boiler_Power", 0).put("boiler_Switch", OnOffType.OFF);
        for (int cycle = 0; cycle < 3; cycle++) {
            clock.advance(Duration.ofSeconds(60));
            engine.runCycleNow();
        }
        assertThat(commands(), contains(ControlAction.off()));

        clock.advance(Duration.ofSeconds(60));
        reader.putWatts("Grid_Power", -9000).putLastUpdate("Grid_Power", clock.instant().minusSeconds(5));
        engine.runCycleNow();
        assertThat(commands(), contains(ControlAction.off()));
    }

    @Test
    public void aDeviceInShadowIsPassedOverAndTheNextLoadEndsTheOverload() {
        EnergyConsumer boiler = simple("boiler", 2, 3000).withMeasurement("Boiler_Power");
        EnergyConsumer car = wallbox("car", 3, 6, 32).withPhases(Set.of(1, 2, 3)).withMeasurement("Car_Power");
        reader.putWatts("Grid_Power", -12000).putWatts("Boiler_Power", 3000).put("boiler_Switch", OnOffType.ON)
                .putWatts("Car_Power", 7360).put("car_Current", new QuantityType<>(16, Units.AMPERE));
        EnergyEngine engine = engine(Map.of("shadow", false, "budget", 10000, "shadowedParticipants", "car"), grid,
                boiler, car);
        engine.addAlgorithm(new PhaseOverloadAlgorithm(SteeringSettings.defaults()));

        engine.runCycleNow();
        reader.putWatts("Grid_Power", -9000).putWatts("Boiler_Power", 0).put("boiler_Switch", OnOffType.OFF);
        for (int cycle = 0; cycle < 3; cycle++) {
            clock.advance(Duration.ofSeconds(60));
            engine.runCycleNow();
        }

        assertThat(commands(), contains(ControlAction.off()));
        assertThat(sink.dispatched().get(0).participantId(), is("boiler"));
    }

    /**
     * The master stop halts the whole engine, not just its writes: a cycle started while it is engaged takes no
     * snapshot, invokes no algorithm and therefore produces no decision at all. Releasing it resumes normal
     * operation from the next cycle without any reconfiguration.
     */
    @Test
    public void theMasterStopHaltsEverythingAndReleasingItResumes() {
        EnergyConsumer wallbox = wallbox("wallbox", 1, 6, 32);
        EnergyEngine engine = engine(Map.of("shadow", false, "ackHandling", AdapterAcknowledgementTracker.ID), wallbox);
        engine.registerAlgorithm("charger", 1,
                context -> List.of(Decision.of("wallbox", ControlAction.amperes(16), "charger", 1)));

        assertThat(engine.runCycleNow().applied(), hasSize(1));
        assertThat(sink.dispatched(), hasSize(1));

        engine.setStopped(true);
        CycleOutcome stopped = engine.runCycleNow();
        assertThat(stopped.stopped(), is(true));
        assertThat(stopped.outcomes(), is(empty()));
        assertThat(stopped.context().participants().keySet(), is(empty()));
        assertThat(sink.dispatched(), hasSize(1));

        engine.setStopped(false);
        assertThat(engine.runCycleNow().applied(), hasSize(1));
        assertThat(sink.dispatched(), hasSize(2));
    }

    @Test
    public void aCommandSentWhileTheConfigurationChangesIsNotSentAgain() throws InterruptedException {
        CountDownLatch sending = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        List<Decision> sent = new CopyOnWriteArrayList<>();
        ActuationSink slow = new ActuationSink() {
            @Override
            public String getId() {
                return "recording";
            }

            @Override
            public void dispatch(Decision decision, EnergyContext context) {
                sent.add(decision);
                sending.countDown();
                try {
                    release.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        };
        Map<String, Object> configuration = withRecordingSink(Map.of("shadow", false));
        reader.put("wallbox_Current", new DecimalType(10));
        EnergyEngine engine = new EnergyEngine(scheduler, clock, reader, configuration);
        engine.setParticipantSnapshotSource(new FixedParticipants(wallbox("wallbox", 1, 6, 32)));
        engine.addActuationSink(slow);
        engine.activate();
        engine.registerAlgorithm("charger", 1,
                context -> List.of(Decision.of("wallbox", ControlAction.amperes(16), "charger", 1)));

        Thread cycle = new Thread(engine::runCycleNow);
        cycle.start();
        assertThat(sending.await(10, TimeUnit.SECONDS), is(true));
        Thread reconfigure = new Thread(() -> engine.modified(configuration));
        reconfigure.start();
        // the change either waits for the cycle or has gone through: in both cases it met the cycle mid-send
        for (int tries = 0; tries < 500 && reconfigure.getState() != Thread.State.WAITING
                && reconfigure.getState() != Thread.State.TERMINATED; tries++) {
            Thread.sleep(10);
        }
        release.countDown();
        cycle.join(10_000);
        reconfigure.join(10_000);

        clock.advance(Duration.ofSeconds(30));
        assertThat(engine.runCycleNow().withStatus(DecisionStatus.SUPPRESSED), hasSize(1));
        assertThat(sent, hasSize(1));
    }

    @Test
    public void aChargerWhoseStateLagsIsNotCommandedEveryCycle() {
        EnergyConsumer wallbox = wallbox("wallbox", 1, 6, 32);
        reader.put("wallbox_Current", new DecimalType(10));
        EnergyEngine engine = engine(Map.of("shadow", false), wallbox);
        engine.registerAlgorithm("charger", 1,
                context -> List.of(Decision.of("wallbox", ControlAction.amperes(16), "charger", 1)));

        assertThat(engine.runCycleNow().applied(), hasSize(1));

        clock.advance(Duration.ofSeconds(30));
        CycleOutcome second = engine.runCycleNow();
        assertThat(second.withStatus(DecisionStatus.SUPPRESSED), hasSize(1));
        assertThat(sink.dispatched(), hasSize(1));

        reader.put("wallbox_Current", new DecimalType(16));
        clock.advance(Duration.ofSeconds(30));
        assertThat(engine.runCycleNow().applied(), hasSize(1));
        assertThat(sink.dispatched(), hasSize(2));
    }

    @Test
    public void aMinimumOnTimeIsCutShortForTheFuseAndTheMinimumOffTimeThenHolds() {
        SimpleProfile profile = new SimpleProfile(new QuantityType<Power>(3000, Units.WATT), null,
                Duration.ofMinutes(15), null, Duration.ofMinutes(10), null, LevelGate.always());
        EnergyConsumer heater = EnergyConsumer.of("heater", "Heater_Switch", profile, 1).withPhases(Set.of(1))
                .withMeasurement("Heater_Power");
        reader.putWatts("Grid_Power", -6800).putWatts("Grid_L1", -6800).putWatts("Heater_Power", 3000)
                .put("Heater_Switch", OnOffType.ON);
        reader.putLastChange("Heater_Switch", T0.minus(Duration.ofMinutes(2)));
        EnergyEngine engine = engine(Map.of("shadow", false, "phaseBudgets", "1:5750"),
                grid.withPhaseItems(Map.of(1, "Grid_L1")), heater);
        engine.addAlgorithm(new DeviceProtectionAlgorithm());
        engine.addAlgorithm(new PhaseOverloadAlgorithm(SteeringSettings.defaults()));
        engine.registerAlgorithm("script", 1,
                context -> List.of(Decision.of("heater", ControlAction.on(), "script", 1)));

        engine.runCycleNow();

        // one reading above the budget cuts no minimum on time
        assertThat(sink.dispatched(), is(empty()));

        clock.advance(Duration.ofSeconds(60));
        engine.runCycleNow();

        assertThat(sink.dispatched(), hasSize(1));
        assertThat(sink.dispatched().get(0).action(), is(ControlAction.off()));

        reader.putWatts("Grid_Power", 0).putWatts("Grid_L1", 0).putWatts("Heater_Power", 0).put("Heater_Switch",
                OnOffType.OFF);
        reader.putLastChange("Heater_Switch", clock.instant());
        clock.advance(Duration.ofMinutes(5));
        engine.runCycleNow();

        assertThat(sink.dispatched().stream().map(Decision::action).toList(), everyItem(is(ControlAction.off())));

        clock.advance(Duration.ofMinutes(6));
        engine.runCycleNow();

        assertThat(sink.dispatched().getLast().action(), is(ControlAction.on()));
    }

    @Test
    public void aQuietSensorOnAnotherPhaseDoesNotKeepAMinimumOnTimeFromBeingCut() {
        SimpleProfile profile = new SimpleProfile(new QuantityType<Power>(3000, Units.WATT), null,
                Duration.ofMinutes(15), null, null, null, LevelGate.always());
        EnergyConsumer heater = EnergyConsumer.of("heater", "Heater_Switch", profile, 1).withPhases(Set.of(1))
                .withMeasurement("Heater_Power");
        reader.put("Heater_Switch", OnOffType.ON).putLastChange("Heater_Switch", T0.minus(Duration.ofMinutes(2)));
        // the sensors report only when their value changes, and phase 3 has been steady for three hours
        reader.putWatts("Grid_L3", -500).putLastUpdate("Grid_L3", T0.minus(Duration.ofHours(3)));
        EnergyEngine engine = engine(Map.of("shadow", false, "phaseCurrentLimit", 25, "staleAfter", 0),
                grid.withPhaseItems(Map.of(1, "Grid_L1", 2, "Grid_L2", 3, "Grid_L3")), heater);
        engine.addAlgorithm(new PhaseOverloadAlgorithm(SteeringSettings.defaults()));

        double onFirstPhase = 0;
        for (int cycle = 0; cycle < 10; cycle++) {
            boolean on = commands().isEmpty();
            // 3800 W of other load next to the heater on a phase of 5750 W
            onFirstPhase = 3800 + (on ? 3000 : 0);
            reader.putWatts("Grid_L1", -onFirstPhase).putLastUpdate("Grid_L1", clock.instant());
            reader.putWatts("Grid_L2", -500).putLastUpdate("Grid_L2", clock.instant());
            reader.putWatts("Grid_Power", -onFirstPhase - 1000).putLastUpdate("Grid_Power", clock.instant());
            reader.putWatts("Heater_Power", on ? 3000 : 0).put("Heater_Switch", on ? OnOffType.ON : OnOffType.OFF);
            engine.runCycleNow();
            assertThat(commands(), cycle == 0 ? is(empty()) : contains(ControlAction.off()));
            clock.advance(Duration.ofSeconds(60));
        }

        assertThat(onFirstPhase, is(3800.0));
    }

    @Test
    public void aScriptAlgorithmMeetsTheSameGuardrailsAsTheBuiltInOne() {
        // the phases are declared on the device, not assigned centrally: a phase is a property of the wallbox
        EnergyConsumer wallbox = wallbox("wallbox", 1, 6, 32).withPhases(Set.of(1, 2, 3));
        reader.putWatts("Grid_Power", 0);
        EnergyEngine engine = engine(Map.of("budget", 6000), grid, wallbox);
        engine.registerAlgorithm("night-script", 1,
                context -> List.of(Decision.of("wallbox", ControlAction.amperes(32), "night-script", 1, "cheap hour")));

        CycleOutcome outcome = engine.runCycleNow();

        assertThat(outcome.applied(), is(empty()));
        assertThat(sink.dispatched(), is(empty()));
        assertThat(outcome.shadowed(), hasSize(1));
        Decision shadowed = outcome.shadowed().get(0);
        assertThat(shadowed.algorithmId(), is("night-script"));
        assertThat(shadowed.action(), instanceOf(ControlAction.SetCurrent.class));
        // 6000 W over three phases is 8.7 A, rounded down to the 1 A step
        assertThat(((ControlAction.SetCurrent) shadowed.action()).current().doubleValue(), is(8.0));
        assertThat(outcome.outcomes().get(0).trimmed(), is(true));
    }

    @Test
    public void theEngineDrivesItselfOnTheConfiguredCadenceWithoutCreatingThreads() {
        engine(Map.of());
        verify(scheduler).scheduleWithFixedDelay(any(Runnable.class), eq(60_000L), eq(60_000L),
                eq(TimeUnit.MILLISECONDS));

        engine(Map.of("cycleInterval", 15));
        verify(scheduler).scheduleWithFixedDelay(any(Runnable.class), eq(15_000L), eq(15_000L),
                eq(TimeUnit.MILLISECONDS));
    }

    @Test
    public void anEvaluationRequestIsHonoredOnAFixedCadenceAndQueuedInsideTheDebounce() {
        EnergyEngine fixedCadence = engine(Map.of("triggerDebounce", 5));
        assertThat(fixedCadence.triggerEvaluation(), is(true));
        verify(scheduler).submit(any(Runnable.class));

        // a request inside the debounce window is queued once, not refused
        assertThat(fixedCadence.triggerEvaluation(), is(true));
        assertThat(fixedCadence.triggerEvaluation(), is(true));
        verify(scheduler, times(1)).schedule(any(Runnable.class), anyLong(), eq(TimeUnit.MILLISECONDS));

        // and a stopped engine refuses one
        fixedCadence.setStopped(true);
        assertThat(fixedCadence.triggerEvaluation(), is(false));
        fixedCadence.setStopped(false);

        clock.advance(Duration.ofSeconds(6));
        assertThat(fixedCadence.triggerEvaluation(), is(true));
        verify(scheduler, times(2)).submit(any(Runnable.class));
    }

    @Test
    public void theStatusSaysWhetherCommandsReallyReachTheDevices() {
        EnergyEngine shadow = engine(Map.of());
        assertThat(shadow.isActuating(), is(false));
        assertThat(shadow.getActuationNote(), containsString("shadow mode"));

        EnergyEngine live = engine(Map.of("shadow", false));
        assertThat(live.isActuating(), is(true));
        assertThat(live.getActuationNote(), is(""));
        live.setStopped(true);
        assertThat(live.isActuating(), is(false));
        assertThat(live.getActuationNote(), containsString("master stop"));

        EnergyEngine loggingOnly = new EnergyEngine(scheduler, clock, reader, Map.of("shadow", false));
        assertThat(loggingOnly.isActuating(), is(false));
        assertThat(loggingOnly.getActuationNote(), containsString("actuationSink"));

        EnergyEngine missing = new EnergyEngine(scheduler, clock, reader,
                Map.of("shadow", false, "actuationSink", "item"));
        assertThat(missing.isActuating(), is(false));
        assertThat(missing.getActuationNote(), containsString("'item' is not installed"));
    }

    @Test
    public void aDecisionIsTheSameDecisionWhateverItsReasonSays() {
        Decision first = Decision.of("heater", new ControlAction.Switch(false), "device-protection", 1,
                "on for 11 min");
        Decision later = Decision.of("heater", new ControlAction.Switch(false), "device-protection", 1,
                "on for 12 min");

        assertThat(EnergyEngine.decisionIdentity(first, DecisionStatus.SHADOWED),
                is(EnergyEngine.decisionIdentity(later, DecisionStatus.SHADOWED)));
    }

    @Test
    public void anImportingSiteHasNoSurplusToHandOut() {
        EnergyConsumer heating = simple("heating", 1, 3000);
        // the participant model fixes the grid sign convention: negative means import
        reader.putWatts("Grid_Power", -900);
        reader.put("heating_Switch", OnOffType.OFF);
        EnergyEngine engine = engine(Map.of(), grid, heating);
        engine.addAlgorithm(instantSurplus());

        CycleOutcome outcome = engine.runCycleNow();

        assertThat(outcome.context().surplusWatts().getAsDouble(), is(0.0));
        assertThat(outcome.outcomes(), is(empty()));
    }

    @Test
    public void aRunningLoadIsShedWhenTheImportExceedsWhatItsOwnDrawWouldFree() {
        EnergyConsumer heating = simple("heating", 1, 3000);
        // importing 5 kW with the 3 kW load on: off, it would still import 2 kW - the clamped surplus read 0 and
        // the add-back of the load's own draw made it look affordable forever
        reader.putWatts("Grid_Power", -5000);
        reader.put("heating_Switch", OnOffType.ON);
        EnergyEngine engine = engine(Map.of(), grid, heating);
        engine.addAlgorithm(instantSurplus());

        CycleOutcome outcome = engine.runCycleNow();

        assertThat(outcome.outcomes(), hasSize(1));
        assertThat(outcome.outcomes().get(0).decision().participantId(), is("heating"));
        assertThat(outcome.outcomes().get(0).decision().action(), is(ControlAction.off()));
    }

    @Test
    public void aRunningLoadStaysOnWhileNothingIsImported() {
        EnergyConsumer heating = simple("heating", 1, 3000);
        reader.putWatts("Grid_Power", 0);
        reader.put("heating_Switch", OnOffType.ON);
        EnergyEngine engine = engine(Map.of(), grid, heating);
        engine.addAlgorithm(instantSurplus());

        CycleOutcome outcome = engine.runCycleNow();

        assertThat(outcome.outcomes(), is(empty()));
    }

    /**
     * Scenario "Battery charging is part of the surplus": nothing exported and 3 kW absorbed by a battery the engine
     * may reclaim, and a solar-first consumer is started on it rather than starved.
     * <p>
     * This is the composition half of the requirement - that the engine builds the figure out of the grid reading and
     * the battery reading under the one sign convention. The level plane's half, that a policy handed the number
     * cannot tell reclaimed charge from export, is pinned separately by the level scenarios.
     */
    @Test
    public void batteryChargingIsPartOfTheSurplus() {
        EnergyProvider battery = EnergyProvider.of("battery", "Battery_Power", ProviderRole.BATTERY);
        EnergyConsumer heating = simple("heating", 1, 3000);
        // grid + = export, battery + = charging: the site exports nothing and puts 3 kW into storage
        reader.putWatts("Grid_Power", 0);
        reader.putWatts("Battery_Power", 3000);
        reader.put("heating_Switch", OnOffType.OFF);
        EnergyEngine engine = engine(Map.of(), grid, battery, heating);
        engine.addAlgorithm(instantSurplus());

        CycleOutcome outcome = engine.runCycleNow();

        assertThat("the charge the engine can reclaim counts exactly as exported power would",
                outcome.context().surplusWatts().getAsDouble(), is(3000.0));
        assertThat(outcome.outcomes(), is(not(empty())));
        assertThat(outcome.outcomes().get(0).decision().participantId(), is("heating"));
    }

    /**
     * Scenario "Battery charging is part of the surplus", the discriminating half: the charge is surplus to a
     * consumer that outranks the battery and is not surplus to one that does not.
     * <p>
     * A tie does not outrank - the requirement says a better-priority consumer, which is a strictly lower priority
     * number.
     */
    @Test
    public void whoseChargeIsReclaimableDependsOnWhoIsAsking() {
        EnergyProvider battery = EnergyProvider.of("battery", "Battery_Power", ProviderRole.BATTERY).withPriority(100);
        reader.putWatts("Grid_Power", 0);
        reader.putWatts("Battery_Power", 3000);
        EnergyEngine engine = engine(Map.of(), grid, battery);

        EnergyContext context = engine.runCycleNow().context();

        assertThat("a better-priority consumer may reclaim it", context.surplusWattsFor(40).getAsDouble(), is(3000.0));
        assertThat("a worse-priority consumer may not", context.surplusWattsFor(140).getAsDouble(), is(0.0));
        assertThat("a tie does not outrank", context.surplusWattsFor(100).getAsDouble(), is(0.0));
        assertThat("and the site-wide figure counts it all", context.surplusWatts().getAsDouble(), is(3000.0));
    }

    /**
     * A discharging battery is not surplus: the sign convention says battery + = charging, so a negative reading is
     * storage being drained and there is nothing to reclaim.
     */
    @Test
    public void aDischargingBatteryContributesNoSurplus() {
        EnergyProvider battery = EnergyProvider.of("battery", "Battery_Power", ProviderRole.BATTERY);
        reader.putWatts("Grid_Power", 500);
        reader.putWatts("Battery_Power", -2000);
        EnergyEngine engine = engine(Map.of(), grid, battery);

        EnergyContext context = engine.runCycleNow().context();

        assertThat(context.surplusWatts().getAsDouble(), is(500.0));
        assertThat(context.surplusWattsFor(1).getAsDouble(), is(500.0));
    }

    /**
     * Scenario "Importing while the battery charges" - the vector that discriminates the two readings of the
     * composition. The site imports 1 kW while 3 kW goes into the battery: the
     * literal sum of two non-negative terms reports 3 kW, and stopping the battery would actually free 2 kW.
     * <p>
     * Everything else in this file agrees under either reading - the other battery scenario has the grid at exactly
     * zero - so without this test the difference is unobservable.
     */
    @Test
    public void importingWhileTheBatteryChargesReportsOnlyWhatStoppingItWouldFree() {
        EnergyProvider battery = EnergyProvider.of("battery", "Battery_Power", ProviderRole.BATTERY).withPriority(100);
        reader.putWatts("Grid_Power", -1000);
        reader.putWatts("Battery_Power", 3000);
        EnergyEngine engine = engine(Map.of(), grid, battery);

        EnergyContext context = engine.runCycleNow().context();

        assertThat("the import is netted off the reclaimable charge before anything is handed out",
                context.surplusWatts().getAsDouble(), is(2000.0));
        assertThat("and the per-consumer figure composes the same way", context.surplusWattsFor(40).getAsDouble(),
                is(2000.0));
        assertThat("a consumer that may not reclaim the battery sees an importing site with nothing to spare",
                context.surplusWattsFor(140).getAsDouble(), is(0.0));
    }

    /**
     * Scenario "Surplus is never negative": the clamp keeps the figure a magnitude, so the escalation thresholds it
     * feeds stay comparable and a deficit is read from the grid figure that carries it.
     */
    @Test
    public void surplusIsNeverNegative() {
        reader.putWatts("Grid_Power", -2000);

        EnergyContext context = engine(Map.of(), grid).runCycleNow().context();

        assertThat(context.surplusWatts().getAsDouble(), is(0.0));
        assertThat(context.gridPower(), is(new QuantityType<Power>(-2000, Units.WATT)));
    }

    /**
     * The netting reaches the level plane too, because the level is resolved from the very figure the snapshot was
     * built with. A site importing 1 kW while 3 kW charges the battery does not escalate past a 2500 W threshold -
     * under the literal sum it would have, and the consumer started on that would have pushed the site further into
     * import.
     */
    @Test
    public void theNettedSurplusIsWhatTheLevelPlaneIsHandedForTheSameCycle() {
        EnergyProvider battery = EnergyProvider.of("battery", "Battery_Power", ProviderRole.BATTERY);
        reader.putWatts("Grid_Power", -1000);
        reader.putWatts("Battery_Power", 3000);
        List<Double> handed = new ArrayList<>();
        EnergyEngine engine = engine(Map.of(), grid, battery);
        engine.setCurrentLevelFunction((moment, surplus) -> {
            handed.add(surplus.getAsDouble());
            return surplus.getAsDouble() >= 2500 ? EnergyLevel.ENCOURAGED : EnergyLevel.NORMAL;
        });

        CycleOutcome outcome = engine.runCycleNow();

        assertThat(handed, contains(2000.0));
        assertThat(outcome.context().level(), is(EnergyLevel.NORMAL));
    }

    /**
     * The battery a worse-priority consumer cannot reclaim does not start it either - the pool each consumer is
     * served from is its own, not the site-wide figure.
     */
    @Test
    public void aWorsePriorityConsumerIsNotStartedOnChargeItDoesNotOutrank() {
        EnergyProvider battery = EnergyProvider.of("battery", "Battery_Power", ProviderRole.BATTERY).withPriority(100);
        EnergyConsumer trickle = simple("trickle", 140, 2000);
        reader.putWatts("Grid_Power", 0);
        reader.putWatts("Battery_Power", 3000);
        reader.put("trickle_Switch", OnOffType.OFF);
        EnergyEngine engine = engine(Map.of(), grid, battery, trickle);
        engine.addAlgorithm(instantSurplus());

        CycleOutcome outcome = engine.runCycleNow();

        assertThat("the battery outranks it, so the charge is not its to take", outcome.outcomes(), is(empty()));
    }

    /**
     * Scenario "Declared age exceeded": a participant declaring a maximum reading age of 30 seconds has its reading
     * treated as stale once it has not updated for longer than that, on an engine configured with no age of its own.
     * <p>
     * The declaration is what does the work here - without it the same frozen reading is not stale, which is the
     * discriminating half.
     */
    @Test
    public void aReadingOlderThanTheDeclaredAgeIsStale() {
        EnergyProvider aging = EnergyProvider.of("grid", "Grid_Power", ProviderRole.GRID)
                .withMaxReadingAge(Duration.ofSeconds(30));
        reader.putWatts("Grid_Power", 4000);
        reader.putLastUpdate("Grid_Power", clock.instant().minusSeconds(45));

        assertThat(engine(Map.of(), aging).runCycleNow().context().measurementsStale(), is(true));

        EnergyProvider silent = EnergyProvider.of("grid", "Grid_Power", ProviderRole.GRID);
        assertThat("the same frozen reading, undeclared, is not judged by its age",
                engine(Map.of(), silent).runCycleNow().context().measurementsStale(), is(false));
    }

    /**
     * Scenario "Undefined state with no declared age": an {@code UNDEF} reading counts as stale anyway, which is what
     * makes the age optional rather than load-bearing.
     * <p>
     * Scenario "A frozen item made observable" rides on the same rule: a site that puts core's {@code expire}
     * namespace on a source that stops updating without going undefined turns it into exactly this case.
     */
    @Test
    public void anUndefinedReadingIsStaleWithNoDeclaredAge() {
        EnergyProvider provider = EnergyProvider.of("grid", "Grid_Power", ProviderRole.GRID);
        reader.put("Grid_Power", UnDefType.UNDEF);

        assertThat(provider.maxReadingAge(), is(nullValue()));
        assertThat(engine(Map.of(), provider).runCycleNow().context().measurementsStale(), is(true));
    }

    /**
     * A PV reading that stops updating, as it does while the rule that fills it is reloaded, leaves the site running on
     * the grid reading: a running load is neither switched off nor frozen, and a load is only started on what the grid
     * exports.
     */
    @Test
    public void aLatePvReadingLeavesTheSiteRunningOnTheGridReading() {
        EnergyProvider pv = EnergyProvider.of("pv", "PV_Power", ProviderRole.PV)
                .withMaxReadingAge(Duration.ofMinutes(5));
        EnergyConsumer heating = simple("heating", 1, 3000);
        reader.putWatts("Grid_Power", 0).putLastUpdate("Grid_Power", clock.instant()).putWatts("PV_Power", 4000)
                .putLastUpdate("PV_Power", clock.instant().minus(Duration.ofMinutes(7)));
        reader.put("heating_Switch", OnOffType.ON);
        EnergyEngine engine = engine(Map.of(), grid, pv, heating);
        engine.addAlgorithm(instantSurplus());

        CycleOutcome running = engine.runCycleNow();

        assertThat(running.context().measurementsStale(), is(false));
        assertThat(running.outcomes(), is(empty()));

        reader.put("heating_Switch", OnOffType.OFF);
        assertThat("the late PV figure is no surplus", engine.runCycleNow().outcomes(), is(empty()));

        reader.putWatts("Grid_Power", 4000);
        CycleOutcome exporting = engine.runCycleNow();
        assertThat(exporting.outcomes(), hasSize(1));
        assertThat(exporting.outcomes().get(0).decision().action(), is(ControlAction.on()));
    }

    /**
     * A participant's declared age overrides the engine-wide setting for that participant alone: a grid clamp
     * updating twice a second and a battery reporting once a minute cannot share one number.
     */
    @Test
    public void aDeclaredAgeOverridesTheEngineWideSettingForThatParticipantAlone() {
        EnergyProvider patient = EnergyProvider.of("grid", "Grid_Power", ProviderRole.GRID)
                .withMaxReadingAge(Duration.ofMinutes(5));
        reader.putWatts("Grid_Power", 4000);
        reader.putLastUpdate("Grid_Power", clock.instant().minusSeconds(60));

        // the engine would call this stale after 30 s; the participant says five minutes and is believed
        assertThat(engine(Map.of("staleAfter", 30), patient).runCycleNow().context().measurementsStale(), is(false));

        EnergyProvider quiet = EnergyProvider.of("grid", "Grid_Power", ProviderRole.GRID);
        assertThat("a participant declaring nothing still falls under the engine-wide setting",
                engine(Map.of("staleAfter", 30), quiet).runCycleNow().context().measurementsStale(), is(true));
    }

    @Test
    public void aModeControllableConsumerIsNeverHandedAPowerValue() {
        EnergyConsumer heatPump = EnergyConsumer.of("heatpump", "HeatPump_Mode",
                ModeControllableProfile.of("off", "eco", "comfort"), 1);
        reader.putWatts("Grid_Power", 9000);
        EnergyEngine engine = engine(Map.of(), grid, heatPump);
        engine.addAlgorithm(instantSurplus());
        engine.addAlgorithm(new DeviceProtectionAlgorithm());

        CycleOutcome outcome = engine.runCycleNow();

        // neither core-shipped algorithm understands a mode, so neither invents a power for one
        assertThat(outcome.outcomes(), is(empty()));
    }

    /**
     * A gap in an <em>accepted</em> declaration reaches the configuration status surface, not only the log: a Simple
     * consumer that declares no rated power is managed on its on-threshold, and a participant naming an actuation
     * sink nothing installed is steered by nothing at all. Both are things an operator can only fix if they can see
     * them.
     */
    @Test
    public void aGapInAnAcceptedDeclarationIsReportedAsConfigurationStatus() {
        EnergyConsumer heating = simple("heating", 1, 3000).withSink("ocpp");
        reader.putWatts("Grid_Power", 4000);
        EnergyConfigStatus status = new EnergyConfigStatus();
        EnergyEngine engine = engine(Map.of(), grid, heating);
        engine.setConfigStatus(status);

        engine.runCycleNow();

        List<ConfigStatusMessage> reported = List.copyOf(status.getConfigStatus());
        assertThat(reported, hasSize(1));
        assertThat(reported.getFirst().parameterName, is("heating"));
        assertThat(reported.getFirst().type, is(ConfigStatusMessage.Type.WARNING));

        // and it clears when the declaration stops having a gap
        SimpleProfile declared = new SimpleProfile(new QuantityType<Power>(3000, Units.WATT),
                new QuantityType<Power>(3200, Units.WATT), null, null, null, null, LevelGate.always());
        engine.setParticipantSnapshotSource(
                new FixedParticipants(grid, EnergyConsumer.of("heating", "heating_Switch", declared, 1)));
        engine.runCycleNow();

        assertThat(status.getConfigStatus(), is(empty()));
    }

    @Test
    public void aMistypedCapacityActionIsReportedAsConfigurationStatus() {
        EnergyConfigStatus status = new EnergyConfigStatus();
        EnergyEngine engine = engine(Map.of("capacityAction", "observ"), grid);
        engine.setConfigStatus(status);

        List<ConfigStatusMessage> reported = List.copyOf(status.getConfigStatus());
        assertThat(reported, hasSize(1));
        assertThat(reported.getFirst().parameterName, is("capacityAction"));
        assertThat(reported.getFirst().type, is(ConfigStatusMessage.Type.WARNING));

        // and it clears when the setting is corrected
        engine.modified(Map.of("capacityAction", "observe"));

        assertThat(status.getConfigStatus(), is(empty()));
    }

    @Test
    public void anEngineWithoutAParticipantSourceEvaluatesAnEmptySite() {
        EnergyEngine engine = new EnergyEngine(scheduler, clock, reader, Map.of());
        engine.addAlgorithm(instantSurplus());

        CycleOutcome outcome = engine.runCycleNow();

        assertThat(outcome.context().participants().keySet(), is(empty()));
        assertThat(outcome.outcomes(), is(empty()));
    }
}
