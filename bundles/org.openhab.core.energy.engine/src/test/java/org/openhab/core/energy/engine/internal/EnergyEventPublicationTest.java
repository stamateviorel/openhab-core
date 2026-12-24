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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.openhab.core.energy.engine.internal.EngineTestFixtures.*;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ScheduledExecutorService;

import javax.measure.quantity.Power;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.openhab.core.energy.ControlAction;
import org.openhab.core.energy.ControllableProfile;
import org.openhab.core.energy.EnergyConsumer;
import org.openhab.core.energy.EnergyLevel;
import org.openhab.core.energy.EnergyProvider;
import org.openhab.core.energy.LevelGate;
import org.openhab.core.energy.ProviderRole;
import org.openhab.core.energy.SimpleProfile;
import org.openhab.core.energy.engine.Decision;
import org.openhab.core.energy.events.EnergyCycleEvent;
import org.openhab.core.energy.events.EnergyDecisionEvent;
import org.openhab.core.energy.events.EnergyEventFactory;
import org.openhab.core.energy.events.dto.EnergyCycleDTO;
import org.openhab.core.energy.events.dto.EnergyDecisionDTO;
import org.openhab.core.energy.surplus.internal.DefaultSurplusAlgorithm;
import org.openhab.core.events.Event;
import org.openhab.core.library.types.OnOffType;
import org.openhab.core.library.types.QuantityType;
import org.openhab.core.library.unit.Units;

/**
 * The engine's outward voice, which lives in this bundle rather than in the publishing one.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class EnergyEventPublicationTest {

    private final MutableClock clock = new MutableClock(T0);
    private final MapItemStateReader reader = new MapItemStateReader();
    private final RecordingSink sink = new RecordingSink();
    private final RecordingEventPublisher published = new RecordingEventPublisher();
    private final ScheduledExecutorService scheduler = mock(ScheduledExecutorService.class);

    private final EnergyProvider grid = EnergyProvider.of("grid", "Grid_Power", ProviderRole.GRID);
    private final EnergyConsumer boiler = EnergyConsumer
            .of("boiler", "Boiler_Switch", new SimpleProfile(new QuantityType<Power>(2000, Units.WATT), null, null,
                    null, null, null, LevelGate.always()), 2)
            .withMeasurement("Boiler_Power");
    private final EnergyConsumer wallbox = EnergyConsumer
            .of("wallbox", "Wallbox_Current", ControllableProfile.amperes(6, 32), 1).withMeasurement("Wallbox_Power");

    /** The current the test's own wallbox algorithm asks for. */
    private volatile double wallboxAmperes = 16;

    /** Builds the engine over a two-consumer site, with the recording publisher bound. */
    private EnergyEngine site(Map<String, Object> configuration) {
        EnergyEngine engine = new EnergyEngine(scheduler, clock, reader, withRecordingSink(configuration));
        engine.setParticipantSnapshotSource(new FixedParticipants(grid, boiler, wallbox));
        engine.addActuationSink(sink);
        engine.addAlgorithm(instantSurplus());
        engine.registerAlgorithm("test-wallbox", 1, context -> List.of(
                Decision.of("wallbox", ControlAction.amperes(wallboxAmperes), "test-wallbox", 1, "the test says so")));
        engine.setEventPublisher(published);
        return engine;
    }

    /** Moves the synthetic day on one step. */
    private void nextHour(double gridWatts) {
        reader.putWatts("Grid_Power", gridWatts);
        reader.putWatts("Boiler_Power", 0);
        reader.putWatts("Wallbox_Power", 0);
        clock.advance(Duration.ofHours(1));
    }

    /** Returns the decision events published so far. */
    private List<EnergyDecisionEvent> decisions() {
        return published.events(EnergyDecisionEvent.TYPE).stream().map(EnergyDecisionEvent.class::cast).toList();
    }

    /** Returns the cycle events published so far. */
    private List<EnergyCycleEvent> cycles() {
        return published.events(EnergyCycleEvent.TYPE).stream().map(EnergyCycleEvent.class::cast).toList();
    }

    @Test
    public void everyDecisionIsPublishedWithItsOutcomeAndItsReason() {
        EnergyEngine engine = site(Map.of());
        nextHour(4800);

        CycleOutcome outcome = engine.runCycleNow();

        assertThat(outcome.outcomes(), is(not(empty())));
        assertThat(decisions(), hasSize(outcome.outcomes().size()));
        for (EnergyDecisionEvent event : decisions()) {
            EnergyDecisionDTO decision = event.getDecision();
            assertThat(decision.status, is(not(emptyString())));
            assertThat(decision.reason, is(not(emptyString())));
            assertThat(decision.action, is(not(emptyString())));
            assertThat(decision.algorithmId, is(not(emptyString())));
            assertThat(decision.shadow, is(true));
            assertThat(decision.cycle, is(outcome.context().timestamp().toString()));
            assertThat(event.getTopic(), is("openhab/energy/" + decision.participantId + "/decision"));
        }
        // every outcome the cycle produced reached the bus, and no other did
        assertThat(decisions().stream().map(EnergyDecisionEvent::getParticipantId).sorted().toList(),
                is(outcome.outcomes().stream().map(each -> each.decision().participantId()).sorted().toList()));
        assertThat(decisions().stream().map(EnergyDecisionEvent::getParticipantId).toList(),
                hasItems("boiler", "wallbox"));
    }

    @Test
    public void anUnchangedDecisionIsNotRepublished() {
        EnergyEngine engine = site(Map.of());
        nextHour(4800);
        engine.runCycleNow();
        int first = decisions().size();
        assertThat(first, is(greaterThan(0)));

        published.clear();
        CycleOutcome second = engine.runCycleNow();

        // the cycle still decided the same things ...
        assertThat(second.outcomes(), hasSize(first));
        // ... and said nothing new about any of them
        assertThat(published.events(), is(empty()));
    }

    @Test
    public void aChangedDecisionIsRepublished() {
        EnergyEngine engine = site(Map.of());
        nextHour(4800);
        engine.runCycleNow();
        published.clear();

        // the engine now wants a different current for the same device
        wallboxAmperes = 20;
        engine.runCycleNow();

        assertThat(decisions().stream().map(EnergyDecisionEvent::getParticipantId).toList(), contains("wallbox"));
        assertThat(decisions().get(0).getDecision().action, containsString("20"));
    }

    @Test
    public void twoAlgorithmsAboutOneParticipantAreDeduplicatedSeparately() {
        EnergyEngine engine = site(Map.of());
        engine.registerAlgorithm("rival", 9,
                context -> List.of(Decision.of("boiler", ControlAction.off(), "rival", 9, "the rival wants it off")));
        nextHour(4800);

        engine.runCycleNow();
        assertThat(decisions().stream().map(event -> event.getDecision().algorithmId).toList(),
                hasItems(DefaultSurplusAlgorithm.ID, "rival"));

        published.clear();
        engine.runCycleNow();

        assertThat("neither of the two conclusions about the boiler changed", published.events(), is(empty()));
    }

    @Test
    public void theCycleEventCarriesTheLevelAndTheSummary() {
        EnergyEngine engine = site(Map.of());
        nextHour(4800);

        CycleOutcome outcome = engine.runCycleNow();

        assertThat(cycles(), hasSize(1));
        EnergyCycleEvent event = cycles().get(0);
        EnergyCycleDTO cycle = event.getCycle();
        assertThat(event.getTopic(), is("openhab/energy/engine/cycle"));
        assertThat(cycle.timestamp, is(outcome.context().timestamp().toString()));
        assertThat(event.getLevel(), is(EnergyLevel.NORMAL.name()));
        assertThat(event.isShadow(), is(true));
        assertThat(event.isStopped(), is(false));
        assertThat(cycle.participants, is(3));
        assertThat(cycle.outcomes.get(DecisionStatus.SHADOWED.name()), is(outcome.shadowed().size()));
    }

    @Test
    public void aChangedLevelIsPublishedWithoutTheEngineWritingAnItem() {
        EnergyEngine engine = site(Map.of());
        engine.setCurrentLevelFunction(new FixedLevel(EnergyLevel.OVERCAPACITY));
        nextHour(4800);

        engine.runCycleNow();

        assertThat(cycles().stream().map(EnergyCycleEvent::getLevel).toList(),
                hasItem(EnergyLevel.OVERCAPACITY.name()));
        assertThat(sink.dispatched(), is(empty()));
    }

    @Test
    public void aParticipantConditionRidesOnTheCycleEvent() {
        // an on-threshold and no rated power: the floor books the threshold as the rating, which is a declared gap
        EnergyConsumer unrated = EnergyConsumer.of("unrated", "Unrated_Switch", new SimpleProfile(
                new QuantityType<Power>(500, Units.WATT), null, null, null, null, null, LevelGate.always()), 3);
        EnergyEngine engine = new EnergyEngine(scheduler, clock, reader, withRecordingSink(Map.of()));
        engine.setParticipantSnapshotSource(new FixedParticipants(grid, unrated));
        engine.addActuationSink(sink);
        engine.setEventPublisher(published);
        nextHour(4800);
        reader.put("Unrated_Switch", OnOffType.OFF);

        engine.runCycleNow();

        assertThat(cycles(), hasSize(1));
        assertThat(cycles().get(0).getCycle().participantGaps,
                hasEntry(is("unrated"), containsString("declares no rated power")));
    }

    @Test
    public void aStoppedEngineStillPublishesThatItIsStopped() {
        EnergyEngine engine = site(Map.of());
        nextHour(4800);
        engine.runCycleNow();
        published.clear();

        engine.setStopped(true);
        engine.runCycleNow();

        assertThat(cycles(), hasSize(1));
        assertThat(cycles().get(0).isStopped(), is(true));
        assertThat(decisions(), is(empty()));
    }

    @Test
    public void theEngineDecidesJustTheSameWithNoPublisherBound() {
        EnergyEngine engine = new EnergyEngine(scheduler, clock, reader, withRecordingSink(Map.of()));
        engine.setParticipantSnapshotSource(new FixedParticipants(grid, boiler, wallbox));
        engine.addActuationSink(sink);
        engine.addAlgorithm(instantSurplus());
        nextHour(4800);

        CycleOutcome outcome = engine.runCycleNow();

        assertThat(outcome.outcomes(), is(not(empty())));
        assertThat(published.events(), is(empty()));
    }

    @Test
    public void unbindingThePublisherStopsThePublishingAndNothingElse() {
        EnergyEngine engine = site(Map.of());
        nextHour(4800);
        engine.runCycleNow();
        assertThat(published.events(), is(not(empty())));

        engine.unsetEventPublisher(published);
        published.clear();
        wallboxAmperes = 20;
        CycleOutcome outcome = engine.runCycleNow();

        assertThat(outcome.outcomes(), is(not(empty())));
        assertThat(published.events(), is(empty()));
    }

    @Test
    public void aFailingPublisherDoesNotBreakTheCycle() {
        EnergyEngine engine = site(Map.of());
        engine.setEventPublisher(event -> {
            throw new IllegalStateException("the event bus is not available");
        });
        nextHour(4800);

        CycleOutcome outcome = engine.runCycleNow();

        assertThat(outcome.outcomes(), is(not(empty())));
    }

    @Test
    public void bothEventTypesSurviveTheRoundTripThroughTheBus() throws Exception {
        EnergyEngine engine = site(Map.of());
        nextHour(4800);
        engine.runCycleNow();
        EnergyEventFactory factory = new EnergyEventFactory();
        assertThat(factory.getSupportedEventTypes(),
                containsInAnyOrder(EnergyDecisionEvent.TYPE, EnergyCycleEvent.TYPE));

        EnergyDecisionEvent decision = decisions().get(0);
        Event restoredDecision = factory.createEvent(EnergyDecisionEvent.TYPE, decision.getTopic(),
                decision.getPayload(), null);
        EnergyCycleEvent cycle = cycles().get(0);
        Event restoredCycle = factory.createEvent(EnergyCycleEvent.TYPE, cycle.getTopic(), cycle.getPayload(), null);

        assertThat(restoredDecision, is(instanceOf(EnergyDecisionEvent.class)));
        EnergyDecisionEvent readBack = (EnergyDecisionEvent) restoredDecision;
        assertThat(readBack.getParticipantId(), is(decision.getParticipantId()));
        assertThat(readBack.getStatus(), is(decision.getStatus()));
        assertThat(readBack.getReason(), is(decision.getReason()));
        assertThat(readBack.toString(), is(decision.toString()));

        assertThat(restoredCycle, is(instanceOf(EnergyCycleEvent.class)));
        EnergyCycleEvent cycleReadBack = (EnergyCycleEvent) restoredCycle;
        assertThat(cycleReadBack.getLevel(), is(cycle.getLevel()));
        assertThat(cycleReadBack.getCycle().participants, is(cycle.getCycle().participants));
        assertThat(cycleReadBack.getCycle().outcomes, is(cycle.getCycle().outcomes));
        assertThat(cycleReadBack.toString(), is(cycle.toString()));
    }

    @Test
    public void theFactoryRefusesAnEventTypeItDoesNotOwn() {
        EnergyEventFactory factory = new EnergyEventFactory();

        assertThrows(IllegalArgumentException.class,
                () -> factory.createEvent("ItemCommandEvent", "openhab/items/Boiler/command", "{}", null));
    }
}
