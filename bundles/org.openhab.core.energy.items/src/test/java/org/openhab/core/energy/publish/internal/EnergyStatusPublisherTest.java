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
package org.openhab.core.energy.publish.internal;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.junit.jupiter.api.Test;
import org.openhab.core.energy.events.EnergyCycleEvent;
import org.openhab.core.energy.events.EnergyDecisionEvent;
import org.openhab.core.energy.events.dto.EnergyCycleDTO;
import org.openhab.core.energy.events.dto.EnergyDecisionDTO;
import org.openhab.core.events.Event;
import org.openhab.core.events.EventFilter;
import org.openhab.core.events.EventPublisher;
import org.openhab.core.items.events.ItemCommandEvent;
import org.openhab.core.items.events.ItemStateEvent;

/**
 * The status Items are written only from cycle and decision events: never a command, never an Item the component does
 * not own, never an unchanged value.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class EnergyStatusPublisherTest {

    private final RecordingBus bus = new RecordingBus();
    private final EnergyStatusPublisher publisher = new EnergyStatusPublisher(bus);

    private static EnergyCycleDTO cycle(String level, int participants, Map<String, Integer> outcomes) {
        EnergyCycleDTO dto = new EnergyCycleDTO();
        dto.timestamp = "2026-07-01T10:00:00Z";
        dto.level = level;
        dto.shadow = true;
        dto.participants = participants;
        dto.outcomes = new TreeMap<>(outcomes);
        return dto;
    }

    private static EnergyCycleEvent cycleEvent(EnergyCycleDTO dto) {
        return new EnergyCycleEvent("openhab/energy/engine/cycle", "{}", null, dto);
    }

    private static EnergyDecisionEvent decisionEvent(String participantId, String status, String action) {
        EnergyDecisionDTO dto = new EnergyDecisionDTO();
        dto.participantId = participantId;
        dto.algorithmId = "default-surplus";
        dto.status = status;
        dto.action = action;
        dto.reason = "surplus covers its threshold";
        dto.kind = "OPTIMIZATION";
        return new EnergyDecisionEvent("openhab/energy/" + participantId + "/decision", "{}", null, dto);
    }

    private List<String> statesOf(String itemName) {
        return bus.posted().stream().filter(ItemStateEvent.class::isInstance).map(ItemStateEvent.class::cast)
                .filter(event -> itemName.equals(event.getItemName())).map(event -> event.getItemState().toString())
                .toList();
    }

    @Test
    public void nothingIsWrittenWhileTheItemsAreSwitchedOffAndTheLastCycleFollowsWhenTheyAreOn() {
        RecordingBus quiet = new RecordingBus();
        EnergyStatusPublisher off = new EnergyStatusPublisher(quiet, EnergyTexts.english(), Map.of());

        off.receive(cycleEvent(cycle("NORMAL", 3, Map.of())));
        assertThat(quiet.posted(), is(empty()));

        off.modified(Map.of(EnergyItemProvider.CONFIG_ENABLED, true));
        assertThat(quiet.posted(), hasSize(2));

        quiet.clear();
        off.modified(Map.of(EnergyItemProvider.CONFIG_ENABLED, false));
        off.receive(cycleEvent(cycle("ENCOURAGED", 3, Map.of())));
        assertThat(quiet.posted(), is(empty()));
    }

    @Test
    public void itSubscribesToExactlyTheFrameworksTwoEventTypes() {
        assertThat(publisher.getSubscribedEventTypes(),
                containsInAnyOrder(EnergyCycleEvent.TYPE, EnergyDecisionEvent.TYPE));
    }

    @Test
    public void theTopicFilterAcceptsEnergyEventsAndNothingElse() {
        EventFilter filter = Objects.requireNonNull(publisher.getEventFilter(),
                "the component has to filter, or it sees every event on the bus");

        assertThat(filter.apply(cycleEvent(cycle("NORMAL", 3, Map.of()))), is(true));
        assertThat(filter.apply(decisionEvent("boiler", "SHADOWED", "ON")), is(true));
        assertThat(filter.apply(new EnergyCycleEvent("openhab/items/Boiler/state", "{}", null, new EnergyCycleDTO())),
                is(false));
    }

    @Test
    public void aReportedCycleWritesTheLevelAndTheStatus() {
        publisher.receive(cycleEvent(cycle("OVERCAPACITY", 5, Map.of("SHADOWED", 2))));

        assertThat(statesOf(EnergyItems.CURRENT_LEVEL), contains("OVERCAPACITY"));
        assertThat(statesOf(EnergyItems.ENGINE_STATUS),
                contains("OVERCAPACITY · shadow · 5 participants · 2 shadowed"));
    }

    @Test
    public void anUnchangedCycleWritesNothingASecondTime() {
        publisher.receive(cycleEvent(cycle("NORMAL", 3, Map.of("SHADOWED", 1))));
        int first = bus.posted().size();
        assertThat(first, is(2));

        publisher.receive(cycleEvent(cycle("NORMAL", 3, Map.of("SHADOWED", 1))));

        assertThat(bus.posted(), hasSize(first));
    }

    @Test
    public void onlyTheItemThatChangedIsWritten() {
        publisher.receive(cycleEvent(cycle("NORMAL", 3, Map.of("SHADOWED", 1))));
        bus.clear();

        // the level is the same, the cycle is not
        publisher.receive(cycleEvent(cycle("NORMAL", 3, Map.of("SHADOWED", 1, "DEFERRED", 1))));

        assertThat(statesOf(EnergyItems.CURRENT_LEVEL), is(empty()));
        assertThat(statesOf(EnergyItems.ENGINE_STATUS),
                contains("NORMAL · shadow · 3 participants · 1 deferred, 1 shadowed"));
    }

    @Test
    public void aStoppedEngineIsReportedAsStoppedRatherThanAsItsLastLevel() {
        publisher.receive(cycleEvent(cycle("OVERCAPACITY", 5, Map.of("SHADOWED", 2))));
        bus.clear();

        EnergyCycleDTO stopped = cycle("NORMAL", 0, Map.of());
        stopped.stopped = true;
        publisher.receive(cycleEvent(stopped));

        assertThat(statesOf(EnergyItems.CURRENT_LEVEL), contains(EnergyItems.UNKNOWN_WHILE_STOPPED));
        assertThat(statesOf(EnergyItems.ENGINE_STATUS),
                contains("Master stop engaged - no evaluation runs and no device protection is enforced"));
    }

    @Test
    public void aDecisionArrivingBeforeAnyCycleIsNotEnoughToPublish() {
        publisher.receive(decisionEvent("boiler", "SHADOWED", "ON"));

        assertThat(bus.posted(), is(empty()));
    }

    @Test
    public void theMostRecentDecisionAppearsInTheStatusLine() {
        publisher.receive(cycleEvent(cycle("NORMAL", 3, Map.of("SHADOWED", 1))));
        bus.clear();

        publisher.receive(decisionEvent("boiler", "SHADOWED", "ON"));

        assertThat(statesOf(EnergyItems.ENGINE_STATUS),
                contains("NORMAL · shadow · 3 participants · 1 shadowed · last: SHADOWED boiler ON"));
    }

    @Test
    public void participantConditionsAreSummarizedOnTheStatusItem() {
        EnergyCycleDTO withGaps = cycle("NORMAL", 3, Map.of());
        withGaps.participantGaps = new TreeMap<>(Map.of("boiler", "it declares no rated power"));
        publisher.receive(cycleEvent(withGaps));

        assertThat(statesOf(EnergyItems.ENGINE_STATUS),
                contains("NORMAL · shadow · 3 participants · 1 participant condition · nothing to decide"));
    }

    @Test
    public void aFrozenSiteSaysSo() {
        EnergyCycleDTO frozen = cycle("NORMAL", 3, Map.of("DEFERRED", 2));
        frozen.measurementsStale = true;
        publisher.receive(cycleEvent(frozen));

        assertThat(statesOf(EnergyItems.ENGINE_STATUS),
                contains("NORMAL · shadow · 3 participants · measurements stale · 2 deferred"));
    }

    @Test
    public void everythingItWritesIsAStateUpdateToOneOfItsOwnTwoItems() {
        publisher.receive(cycleEvent(cycle("NORMAL", 3, Map.of("SHADOWED", 1))));
        publisher.receive(decisionEvent("boiler", "SHADOWED", "ON"));
        publisher.receive(cycleEvent(cycle("OVERCAPACITY", 3, Map.of("APPLIED", 1))));

        assertThat(bus.posted(), is(not(empty())));
        for (Event event : bus.posted()) {
            assertThat(event, is(instanceOf(ItemStateEvent.class)));
            assertThat(event, is(not(instanceOf(ItemCommandEvent.class))));
            assertThat(((ItemStateEvent) event).getItemName(),
                    is(in(List.of(EnergyItems.ENGINE_STATUS, EnergyItems.CURRENT_LEVEL))));
        }
    }

    @Test
    public void aFailingBusIsAReportingProblemAndNotACrash() {
        EnergyStatusPublisher failing = new EnergyStatusPublisher(event -> {
            throw new IllegalStateException("the event bus is not available");
        });

        failing.receive(cycleEvent(cycle("NORMAL", 3, Map.of())));
    }

    @Test
    public void anEventOfNeitherTypeIsIgnored() {
        publisher.receive(new Event() {

            @Override
            public String getType() {
                return "SomethingElseEntirely";
            }

            @Override
            public String getTopic() {
                return "openhab/energy/whatever";
            }

            @Override
            public String getPayload() {
                return "{}";
            }

            @Override
            public @Nullable String getSource() {
                return null;
            }
        });

        assertThat(bus.posted(), is(empty()));
    }

    /**
     * An event bus that records what it was posted and delivers it nowhere.
     *
     * @author Stamate Viorel - Initial contribution
     */
    private static final class RecordingBus implements EventPublisher {

        private final List<Event> posted = new ArrayList<>();

        @Override
        public void post(Event event) {
            posted.add(event);
        }

        List<Event> posted() {
            return List.copyOf(posted);
        }

        void clear() {
            posted.clear();
        }
    }
}
