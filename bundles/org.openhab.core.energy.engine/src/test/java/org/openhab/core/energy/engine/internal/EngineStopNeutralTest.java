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
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.openhab.core.energy.engine.internal.EngineTestFixtures.*;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.openhab.core.energy.ControlAction;
import org.openhab.core.energy.EnergyConsumer;
import org.openhab.core.energy.EnergyProvider;
import org.openhab.core.energy.ProviderRole;
import org.openhab.core.energy.engine.ActuationSink;
import org.openhab.core.energy.engine.Decision;
import org.openhab.core.energy.engine.DecisionKind;
import org.openhab.core.energy.engine.EnergyContext;
import org.openhab.core.energy.engine.support.NeutralOnStop;
import org.openhab.core.library.types.DecimalType;
import org.openhab.core.types.UnDefType;
import org.slf4j.LoggerFactory;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;

/**
 * A battery the engine writes to is sent to neutral whenever the engine stops writing to it: at deactivation, when the
 * algorithm steering it goes away, when it becomes watch only, and when its command target goes away or another one is
 * configured. And a decision that is only logged does not keep a participant off the safe-state floor.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class EngineStopNeutralTest {

    private static final ControlAction CHARGE = ControlAction.watts(2000);
    private static final ControlAction NEUTRAL = ControlAction.watts(0);

    private final MutableClock clock = new MutableClock(T0);
    private final MapItemStateReader reader = new MapItemStateReader();
    private final RecordingSink sink = new RecordingSink();
    private final ScheduledExecutorService scheduler = mock(ScheduledExecutorService.class);

    private final EnergyProvider grid = EnergyProvider.of("grid", "Grid_Power", ProviderRole.GRID);
    private final EnergyProvider battery = EnergyProvider.controllable("battery", "Battery_Power", ProviderRole.BATTERY,
            "Battery_Setpoint", -4000, 4000, "Battery_SoC");

    /** Charges the battery on every cycle, optionally waiting in the middle of one. */
    private static final class SteeringBattery implements NeutralOnStop {

        private final CountDownLatch evaluating = new CountDownLatch(1);
        private volatile CountDownLatch release = new CountDownLatch(0);
        private final List<String> toldNeutral = new ArrayList<>();

        @Override
        public String getId() {
            return "battery-steering";
        }

        @Override
        public int getPriority() {
            return 50;
        }

        @Override
        public List<Decision> evaluate(EnergyContext context) {
            evaluating.countDown();
            try {
                release.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return List.of(Decision.of("battery", CHARGE, getId(), getPriority()));
        }

        @Override
        public List<Decision> neutralDecisions(EnergyContext context) {
            return List.of(new Decision("battery", NEUTRAL, getId(), getPriority(), DecisionKind.DEVICE_PROTECTION,
                    "back to neutral"));
        }

        @Override
        public void neutralSent(String participantId, Instant at) {
            toldNeutral.add(participantId + "@" + at);
        }
    }

    private final SteeringBattery steering = new SteeringBattery();

    private EnergyEngine engine(Map<String, Object> configuration) {
        return engine(configuration, sink);
    }

    private EnergyEngine engine(Map<String, Object> configuration, ActuationSink target) {
        reader.putWatts("Grid_Power", 0).putWatts("Battery_Power", 0).put("Battery_SoC", new DecimalType(50));
        EnergyEngine engine = new EnergyEngine(scheduler, clock, reader, withRecordingSink(configuration));
        engine.setParticipantSnapshotSource(new FixedParticipants(grid, battery));
        engine.addActuationSink(target);
        engine.addAlgorithm(steering);
        engine.activate();
        return engine;
    }

    /** A command target that holds the charge setpoint it is handed until released, as a slow device does. */
    private static final class SlowSink implements ActuationSink {

        private final List<ControlAction> written = Collections.synchronizedList(new ArrayList<>());
        private final CountDownLatch writing = new CountDownLatch(1);
        private final CountDownLatch release = new CountDownLatch(1);

        @Override
        public String getId() {
            return "recording";
        }

        @Override
        public void dispatch(Decision decision, EnergyContext context) {
            if (CHARGE.equals(decision.action())) {
                writing.countDown();
                try {
                    release.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            written.add(decision.action());
        }
    }

    private Runnable scheduledCycle() {
        ArgumentCaptor<Runnable> cycle = ArgumentCaptor.forClass(Runnable.class);
        verify(scheduler).scheduleWithFixedDelay(cycle.capture(), anyLong(), anyLong(), any(TimeUnit.class));
        return cycle.getValue();
    }

    private List<ControlAction> sent() {
        return sink.dispatched().stream().map(Decision::action).toList();
    }

    private static Map<String, Object> live(String key, Object value) {
        Map<String, Object> configuration = new HashMap<>();
        configuration.put("shadow", false);
        configuration.put(key, value);
        return withRecordingSink(configuration);
    }

    @Test
    public void deactivationWaitsForTheRunningCycleAndHasTheLastWord() throws InterruptedException {
        EnergyEngine engine = engine(Map.of("shadow", false));
        steering.release = new CountDownLatch(1);
        Thread cycle = new Thread(scheduledCycle());
        cycle.start();
        assertThat(steering.evaluating.await(10, TimeUnit.SECONDS), is(true));

        Thread stop = new Thread(engine::deactivate);
        stop.start();
        for (int tries = 0; tries < 500 && stop.getState() != Thread.State.TIMED_WAITING
                && stop.getState() != Thread.State.TERMINATED; tries++) {
            Thread.sleep(10);
        }
        steering.release.countDown();
        cycle.join(10_000);
        stop.join(10_000);

        assertThat(sent(), contains(CHARGE, NEUTRAL));
    }

    @Test
    public void theMasterStopWaitsForTheRunningCycleAndHasTheLastWord() throws InterruptedException {
        SlowSink slow = new SlowSink();
        EnergyEngine engine = engine(Map.of("shadow", false), slow);
        Thread cycle = new Thread(scheduledCycle());
        cycle.start();
        assertThat(slow.writing.await(10, TimeUnit.SECONDS), is(true));

        Thread stop = new Thread(() -> engine.setStopped(true));
        stop.start();
        for (int tries = 0; tries < 500 && stop.getState() != Thread.State.TIMED_WAITING
                && stop.getState() != Thread.State.TERMINATED; tries++) {
            Thread.sleep(10);
        }
        slow.release.countDown();
        cycle.join(10_000);
        stop.join(10_000);

        assertThat(slow.written, contains(CHARGE, NEUTRAL));
    }

    @Test
    public void aMasterStopReleasedWhileItWaitsForTheCycleSendsNoNeutral() throws InterruptedException {
        SlowSink slow = new SlowSink();
        EnergyEngine engine = engine(Map.of("shadow", false), slow);
        Thread cycle = new Thread(scheduledCycle());
        cycle.start();
        assertThat(slow.writing.await(10, TimeUnit.SECONDS), is(true));

        Thread stop = new Thread(() -> engine.setStopped(true));
        stop.start();
        for (int tries = 0; tries < 500 && stop.getState() != Thread.State.TIMED_WAITING; tries++) {
            Thread.sleep(10);
        }
        engine.setStopped(false);
        slow.release.countDown();
        cycle.join(10_000);
        stop.join(10_000);

        assertThat(slow.written, contains(CHARGE));
        assertThat(engine.runCycleNow().context().participant("battery").orElseThrow().pendingCommand(), is(CHARGE));
    }

    @Test
    public void theMasterStopWaitsForARunningCycleOnlyUpToItsLimit() throws InterruptedException {
        EnergyEngine engine = engine(Map.of("shadow", false));
        engine.setStopWait(Duration.ofMillis(100));
        Thread cycle = hungCycle();

        boolean returned = returnsSoon(() -> engine.setStopped(true));
        List<ControlAction> whileHung = sent();
        steering.release.countDown();
        cycle.join(10_000);

        assertThat(returned, is(true));
        assertThat(whileHung, contains(NEUTRAL));
        assertThat("the cycle that was running sends nothing after the stop", sent(), contains(NEUTRAL));
    }

    @Test
    public void theNeutralOfAMasterStopCountsAsAnOutstandingCommand() {
        EnergyEngine engine = engine(Map.of("shadow", false));
        engine.runCycleNow();

        engine.setStopped(true);
        engine.setStopped(false);
        CycleOutcome next = engine.runCycleNow();

        assertThat(next.context().participant("battery").orElseThrow().pendingCommand(), is(NEUTRAL));
        assertThat(sent(), contains(CHARGE, NEUTRAL, CHARGE));
    }

    @Test
    public void deactivationWaitsForARunningCycleOnlyUpToItsLimit() throws InterruptedException {
        EnergyEngine engine = engine(Map.of("shadow", false));
        engine.setStopWait(Duration.ofMillis(100));
        steering.release = new CountDownLatch(1);
        Thread cycle = new Thread(scheduledCycle());
        cycle.start();
        assertThat(steering.evaluating.await(10, TimeUnit.SECONDS), is(true));

        engine.deactivate();
        List<ControlAction> atDeactivation = sent();
        steering.release.countDown();
        cycle.join(10_000);

        assertThat(atDeactivation, contains(NEUTRAL));
    }

    /** Starts a cycle that waits in the middle until the test releases it. */
    private Thread hungCycle() throws InterruptedException {
        steering.release = new CountDownLatch(1);
        Thread cycle = new Thread(scheduledCycle());
        cycle.start();
        assertThat(steering.evaluating.await(10, TimeUnit.SECONDS), is(true));
        return cycle;
    }

    /** Runs the call and tells whether it returned within three seconds. */
    private static boolean returnsSoon(Runnable call) throws InterruptedException {
        Thread caller = new Thread(call);
        caller.start();
        caller.join(3_000);
        return !caller.isAlive();
    }

    @Test
    public void theUnbindsAfterDeactivationDoNotWaitForAHungCycle() throws InterruptedException {
        EnergyEngine engine = engine(Map.of("shadow", false));
        engine.setStopWait(Duration.ofMillis(100));
        Thread cycle = hungCycle();

        boolean returned = returnsSoon(() -> {
            engine.deactivate();
            engine.removeAlgorithm(steering);
            engine.removeActuationSink(sink);
        });
        List<ControlAction> whileHung = sent();
        steering.release.countDown();
        cycle.join(10_000);

        assertThat(returned, is(true));
        assertThat(whileHung, contains(NEUTRAL));
    }

    @Test
    public void withdrawingTheBatteryAlgorithmWaitsForAHungCycleOnlyUpToTheStopWait() throws InterruptedException {
        EnergyEngine engine = engine(Map.of("shadow", false));
        engine.setStopWait(Duration.ofMillis(100));
        Thread cycle = hungCycle();

        boolean returned = returnsSoon(() -> engine.removeAlgorithm(steering));
        List<ControlAction> whileHung = sent();
        steering.release.countDown();
        cycle.join(10_000);

        assertThat(returned, is(true));
        assertThat(whileHung, contains(NEUTRAL));
    }

    @Test
    public void losingTheCommandTargetWaitsForAHungCycleOnlyUpToTheStopWait() throws InterruptedException {
        EnergyEngine engine = engine(Map.of("shadow", false));
        engine.setStopWait(Duration.ofMillis(100));
        Thread cycle = hungCycle();

        boolean returned = returnsSoon(() -> engine.removeActuationSink(sink));
        List<ControlAction> whileHung = sent();
        steering.release.countDown();
        cycle.join(10_000);

        assertThat(returned, is(true));
        assertThat(whileHung, contains(NEUTRAL));
    }

    @Test
    public void theAlgorithmIsToldOfANeutralThatReachedACommandTarget() {
        EnergyEngine engine = engine(Map.of("shadow", false));

        engine.setShadow(true);

        assertThat(steering.toldNeutral, contains("battery@" + T0));
    }

    @Test
    public void theAlgorithmIsNotToldOfANeutralThatWasOnlyLogged() {
        EnergyEngine engine = engine(Map.of("shadow", false));
        engine.removeActuationSink(sink);
        steering.toldNeutral.clear();

        engine.deactivate();

        assertThat(steering.toldNeutral, is(empty()));
    }

    /** Starts a cycle that waits in the middle until released, then runs the call once it waits for that cycle. */
    private void whileACycleRuns(Runnable call) throws InterruptedException {
        steering.release = new CountDownLatch(1);
        Thread cycle = new Thread(scheduledCycle());
        cycle.start();
        assertThat(steering.evaluating.await(10, TimeUnit.SECONDS), is(true));
        Thread waiting = new Thread(call);
        waiting.start();
        for (int tries = 0; tries < 500 && waiting.getState() != Thread.State.WAITING
                && waiting.getState() != Thread.State.TIMED_WAITING
                && waiting.getState() != Thread.State.TERMINATED; tries++) {
            Thread.sleep(10);
        }
        steering.release.countDown();
        cycle.join(10_000);
        waiting.join(10_000);
    }

    @Test
    public void withdrawingTheBatteryAlgorithmDuringACycleSendsTheNeutralAfterIt() throws InterruptedException {
        EnergyEngine engine = engine(Map.of("shadow", false));

        whileACycleRuns(() -> engine.removeAlgorithm(steering));

        assertThat(sent(), contains(CHARGE, NEUTRAL));
    }

    @Test
    public void turningShadowOnDuringACycleSendsTheNeutralAfterIt() throws InterruptedException {
        EnergyEngine engine = engine(Map.of("shadow", false));

        whileACycleRuns(() -> engine.setShadow(true));

        assertThat(sent(), contains(CHARGE, NEUTRAL));
    }

    @Test
    public void withdrawingABatteryAlgorithmThatIsWatchOnlySendsNothing() {
        EnergyEngine engine = engine(live("shadowedAlgorithms", "battery-steering"));

        engine.removeAlgorithm(steering);

        assertThat(sent(), is(empty()));
    }

    @Test
    public void aWatchOnlyChangeThatAlsoMovesTheCommandTargetSendsTheNeutralThroughTheOldOne() {
        EnergyEngine engine = engine(Map.of("shadow", false));
        RecordingSink other = new RecordingSink("other");
        engine.addActuationSink(other);

        Map<String, Object> changed = live("shadowedParticipants", "battery");
        changed.put("actuationSink", "other");
        engine.modified(changed);
        engine.runCycleNow();

        assertThat(sent(), contains(NEUTRAL));
        assertThat(other.dispatched(), is(empty()));
    }

    @Test
    public void onceTheCommandTargetIsGoneALaterNeutralIsOnlyLogged() {
        Logger engineLogger = (Logger) LoggerFactory.getLogger(EnergyEngine.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        engineLogger.addAppender(appender);
        Level level = engineLogger.getLevel();
        engineLogger.setLevel(Level.INFO);
        try {
            EnergyEngine engine = engine(Map.of("shadow", false));
            engine.removeActuationSink(sink);

            engine.removeAlgorithm(steering);

            assertThat(sent(), contains(NEUTRAL));
            assertThat(appender.list.stream().map(ILoggingEvent::getFormattedMessage).toList(),
                    hasItem(allOf(containsString("lost algorithm 'battery-steering'"), containsString("only logged"))));
        } finally {
            engineLogger.setLevel(level);
            engineLogger.detachAppender(appender);
        }
    }

    @Test
    public void stoppingTheEngineSendsNeutralOverAnOverrideOfTheBattery() {
        EnergyEngine engine = engine(Map.of("shadow", false));
        OverrideAlgorithm overrides = new OverrideAlgorithm(clock);
        engine.addAlgorithm(overrides);
        overrides.override("battery", ControlAction.watts(3000), Duration.ofHours(1), "test");
        engine.runCycleNow();

        engine.deactivate();

        assertThat(sent(), contains(ControlAction.watts(3000), NEUTRAL));
    }

    @Test
    public void aCycleTheTimerFiresAfterDeactivationSendsNothing() {
        EnergyEngine engine = engine(Map.of("shadow", false));
        Runnable cycle = scheduledCycle();

        engine.deactivate();
        cycle.run();

        assertThat(sent(), contains(NEUTRAL));
    }

    @Test
    public void withdrawingTheBatteryAlgorithmSendsItsBatteryToNeutral() {
        EnergyEngine engine = engine(Map.of("shadow", false));

        engine.removeAlgorithm(steering);

        assertThat(sent(), contains(NEUTRAL));
        assertThat(engine.algorithms(), is(empty()));
    }

    @Test
    public void theLateUnbindOfAReplacedBatteryAlgorithmLeavesTheBatteryToItsReplacement() {
        EnergyEngine engine = engine(Map.of("shadow", false));
        SteeringBattery replacement = new SteeringBattery();

        engine.addAlgorithm(replacement);
        engine.removeAlgorithm(steering);

        assertThat(sent(), is(empty()));
        assertThat(engine.algorithms(), contains(replacement));
    }

    @Test
    public void withdrawingItInShadowModeWritesNothing() {
        EnergyEngine engine = engine(Map.of("shadow", true));

        engine.removeAlgorithm(steering);

        assertThat(sent(), is(empty()));
        assertThat(engine.algorithms(), is(empty()));
    }

    @Test
    public void withdrawingItAfterDeactivationDoesNotSendNeutralAgain() {
        EnergyEngine engine = engine(Map.of("shadow", false));

        engine.deactivate();
        engine.removeAlgorithm(steering);

        assertThat(sent(), contains(NEUTRAL));
    }

    @Test
    public void turningShadowOnInTheConfigurationSendsTheBatteryToNeutralFirst() {
        EnergyEngine engine = engine(Map.of("shadow", false));
        engine.runCycleNow();

        engine.modified(withRecordingSink(Map.of("shadow", true)));
        engine.runCycleNow();

        assertThat(sent(), contains(CHARGE, NEUTRAL));
    }

    @Test
    public void aMasterStopSetInTheConfigurationSendsTheBatteryToNeutralAtOnce() {
        EnergyEngine engine = engine(Map.of("shadow", false));
        engine.runCycleNow();

        engine.modified(live("stopped", true));

        assertThat(sent(), contains(CHARGE, NEUTRAL));
        engine.runCycleNow();
        assertThat("and once only", sent(), contains(CHARGE, NEUTRAL));
    }

    @Test
    public void aMasterStopSetInTheConfigurationForgetsTheCommandsThatWereOutstanding() {
        EnergyEngine engine = engine(Map.of("shadow", false));
        engine.runCycleNow();

        engine.modified(live("stopped", true));
        engine.modified(live("stopped", false));
        engine.runCycleNow();

        assertThat("the setpoint the stop replaced is sent again, not held back as unacknowledged", sent(),
                contains(CHARGE, NEUTRAL, CHARGE));
    }

    @Test
    public void anEngineThatStartsStoppedSendsTheBatteryToNeutralInItsFirstCycle() {
        EnergyEngine engine = engine(live("stopped", true));
        assertThat(sent(), is(empty()));

        engine.runCycleNow();

        assertThat(sent(), contains(NEUTRAL));
    }

    @Test
    public void listingTheBatteryAsWatchOnlySendsItToNeutral() {
        EnergyEngine engine = engine(Map.of("shadow", false));

        engine.modified(live("shadowedParticipants", "battery"));
        engine.runCycleNow();

        assertThat(sent(), contains(NEUTRAL));
    }

    @Test
    public void listingTheBatteryAlgorithmAsWatchOnlySendsItToNeutral() {
        EnergyEngine engine = engine(Map.of("shadow", false));

        engine.modified(live("shadowedAlgorithms", "battery-steering"));
        engine.runCycleNow();

        assertThat(sent(), contains(NEUTRAL));
    }

    @Test
    public void aWatchOnlyChangeThatKeepsWritingTheBatterySendsNothing() {
        EnergyEngine engine = engine(Map.of("shadow", false));

        engine.modified(live("shadowedParticipants", "heating"));

        assertThat(sent(), is(empty()));
        engine.runCycleNow();
        assertThat(sent(), contains(CHARGE));
    }

    @Test
    public void aBatteryTheEngineDidNotWriteToIsLeftAlone() {
        EnergyEngine engine = engine(live("shadowedParticipants", "battery"));

        engine.modified(withRecordingSink(Map.of("shadow", true)));

        assertThat(sent(), is(empty()));
    }

    @Test
    public void turningShadowOnAtRuntimeSendsTheBatteryToNeutralFirst() {
        EnergyEngine engine = engine(Map.of("shadow", false));

        engine.setShadow(true);
        engine.runCycleNow();

        assertThat(sent(), contains(NEUTRAL));
    }

    @Test
    public void losingTheCommandTargetSendsTheBatteryToNeutralThroughItFirst() {
        EnergyEngine engine = engine(Map.of("shadow", false));
        engine.runCycleNow();

        engine.removeActuationSink(sink);
        engine.runCycleNow();

        assertThat(sent(), contains(CHARGE, NEUTRAL));
    }

    @Test
    public void losingACommandTargetTheBatteryDoesNotGoThroughSendsNothing() {
        EnergyEngine engine = engine(Map.of("shadow", false));
        RecordingSink other = new RecordingSink("other");
        engine.addActuationSink(other);

        engine.removeActuationSink(other);

        assertThat(sent(), is(empty()));
        assertThat(other.dispatched(), is(empty()));
    }

    @Test
    public void losingAReplacedCommandTargetSendsNothing() {
        EnergyEngine engine = engine(Map.of("shadow", false));
        RecordingSink replacement = new RecordingSink();
        engine.addActuationSink(replacement);

        engine.removeActuationSink(sink);

        assertThat(sent(), is(empty()));
        assertThat(replacement.dispatched(), is(empty()));
    }

    @Test
    public void losingTheCommandTargetInShadowModeOrAfterDeactivationSendsNothing() {
        EnergyEngine shadowed = engine(Map.of("shadow", true));
        shadowed.removeActuationSink(sink);
        assertThat(sent(), is(empty()));

        RecordingSink second = new RecordingSink();
        EnergyEngine stopped = new EnergyEngine(scheduler, clock, reader, withRecordingSink(Map.of("shadow", false)));
        stopped.setParticipantSnapshotSource(new FixedParticipants(grid, battery));
        stopped.addActuationSink(second);
        stopped.addAlgorithm(new SteeringBattery());
        stopped.activate();
        stopped.deactivate();
        stopped.removeActuationSink(second);
        assertThat(second.dispatched(), hasSize(1));
    }

    @Test
    public void configuringAnotherCommandTargetSendsTheBatteryToNeutralThroughTheOldOne() {
        EnergyEngine engine = engine(Map.of("shadow", false));
        RecordingSink other = new RecordingSink("other");
        engine.addActuationSink(other);
        engine.runCycleNow();

        Map<String, Object> moved = new HashMap<>(Map.of("shadow", false));
        moved.put("actuationSink", "other");
        engine.modified(moved);

        assertThat(sent(), contains(CHARGE, NEUTRAL));
        assertThat(other.dispatched(), is(empty()));
    }

    @Test
    public void configuringACommandTargetWhereThereWasNoneSendsNothingThroughTheOldOne() {
        reader.putWatts("Grid_Power", 0).putWatts("Battery_Power", 0).put("Battery_SoC", new DecimalType(50));
        EnergyEngine engine = new EnergyEngine(scheduler, clock, reader, Map.of("shadow", false));
        engine.setParticipantSnapshotSource(new FixedParticipants(grid, battery));
        engine.addActuationSink(sink);
        engine.addAlgorithm(steering);
        engine.activate();
        engine.runCycleNow();

        engine.modified(withRecordingSink(Map.of("shadow", false)));

        assertThat(sent(), is(empty()));
    }

    @Test
    public void theNeutralLeavesWhatTheLogSaysAboutStaleReadingsAsItIs() {
        Logger factoryLogger = (Logger) LoggerFactory.getLogger(EnergyContextFactory.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        factoryLogger.addAppender(appender);
        Level level = factoryLogger.getLevel();
        factoryLogger.setLevel(Level.INFO);
        try {
            reader.put("Amps_L1", new DecimalType(3)).putLastUpdate("Amps_L1", T0.minus(Duration.ofMinutes(5)));
            Map<String, Object> configuration = new HashMap<>(Map.of("shadow", false));
            configuration.put("phaseCurrentItems", "1:Amps_L1");
            configuration.put("phaseCurrentLimit", 53);
            EnergyEngine engine = engine(configuration);
            engine.runCycleNow();

            engine.setShadow(true);
            engine.runCycleNow();

            assertThat(sent(), hasItem(NEUTRAL));
            assertThat(appender.list.stream().filter(event -> event.getLevel() == Level.INFO)
                    .map(ILoggingEvent::getFormattedMessage).toList(), contains(containsString("Amps_L1")));
        } finally {
            factoryLogger.setLevel(level);
            factoryLogger.detachAppender(appender);
        }
    }

    private EnergyEngine staleSite(Map<String, Object> configuration, ControlAction proposal) {
        EnergyConsumer wallbox = wallbox("wallbox", 1, 6, 32);
        reader.put("Grid_Power", UnDefType.UNDEF);
        reader.put("wallbox_Current", new DecimalType(32));
        EnergyEngine engine = new EnergyEngine(scheduler, clock, reader, withRecordingSink(configuration));
        engine.setParticipantSnapshotSource(new FixedParticipants(grid, wallbox));
        engine.addActuationSink(sink);
        engine.activate();
        engine.registerAlgorithm("trial", 1, context -> List.of(Decision.of("wallbox", proposal, "trial", 1)));
        return engine;
    }

    @Test
    public void aProposalOnlyLoggedForItsAlgorithmDoesNotKeepTheFloorAway() {
        EnergyEngine engine = staleSite(live("shadowedAlgorithms", "trial"), ControlAction.amperes(10));

        CycleOutcome outcome = engine.runCycleNow();

        assertThat(outcome.shadowed().stream().map(Decision::action).toList(), contains(ControlAction.amperes(10)));
        assertThat(outcome.applied().stream().map(Decision::algorithmId).toList(), contains(SafeStatePass.ID));
        assertThat(sent(), contains(ControlAction.amperes(6)));
    }

    @Test
    public void aProposalBelowTheFloorOnlyLoggedForItsAlgorithmDoesNotKeepTheFloorAwayEither() {
        EnergyEngine engine = staleSite(live("shadowedAlgorithms", "trial"), ControlAction.stop());

        engine.runCycleNow();

        assertThat(sent(), contains(ControlAction.amperes(6)));
    }

    @Test
    public void aParticipantKeptWatchOnlyGetsNoFloorOfItsOwn() {
        Map<String, Object> configuration = live("shadowedAlgorithms", "trial");
        configuration.put("shadowedParticipants", "wallbox");
        EnergyEngine engine = staleSite(configuration, ControlAction.amperes(10));

        CycleOutcome outcome = engine.runCycleNow();

        assertThat(outcome.outcomes(), hasSize(1));
        assertThat(outcome.shadowed(), hasSize(1));
        assertThat(sent(), is(empty()));
    }

    @Test
    public void aBatteryTheSinkCannotReachDoesNotKeepTheNextOneFromNeutral() {
        EnergyProvider second = EnergyProvider.controllable("battery2", "Battery2_Power", ProviderRole.BATTERY,
                "Battery2_Setpoint", -4000, 4000, null);
        reader.putWatts("Grid_Power", 0).putWatts("Battery_Power", 0).putWatts("Battery2_Power", 0);
        List<String> delivered = new ArrayList<>();
        ActuationSink refusingTheFirst = new ActuationSink() {
            @Override
            public String getId() {
                return "recording";
            }

            @Override
            public void dispatch(Decision decision, EnergyContext context) {
                if ("battery".equals(decision.participantId())) {
                    throw new IllegalStateException("Item 'Battery_Setpoint' does not exist");
                }
                delivered.add(decision.participantId());
            }
        };
        NeutralOnStop both = new NeutralOnStop() {
            @Override
            public String getId() {
                return "both-batteries";
            }

            @Override
            public int getPriority() {
                return 50;
            }

            @Override
            public List<Decision> evaluate(EnergyContext context) {
                return List.of();
            }

            @Override
            public List<Decision> neutralDecisions(EnergyContext context) {
                return List.of(Decision.of("battery", NEUTRAL, getId(), getPriority()),
                        Decision.of("battery2", NEUTRAL, getId(), getPriority()));
            }
        };
        EnergyEngine engine = new EnergyEngine(scheduler, clock, reader, withRecordingSink(Map.of("shadow", false)));
        engine.setParticipantSnapshotSource(new FixedParticipants(grid, battery, second));
        engine.addActuationSink(refusingTheFirst);
        engine.addAlgorithm(both);
        engine.activate();

        engine.deactivate();

        assertThat(delivered, contains("battery2"));
    }
}
