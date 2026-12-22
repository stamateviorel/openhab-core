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
package org.openhab.core.energy.actuation.internal;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import javax.measure.Unit;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.openhab.core.energy.ControlAction;
import org.openhab.core.energy.ControllableProfile;
import org.openhab.core.energy.EnergyConsumer;
import org.openhab.core.energy.EnergyLevel;
import org.openhab.core.energy.EnergyParticipant;
import org.openhab.core.energy.EnergyProvider;
import org.openhab.core.energy.ModeControllableProfile;
import org.openhab.core.energy.ProviderRole;
import org.openhab.core.energy.SimpleProfile;
import org.openhab.core.energy.engine.Decision;
import org.openhab.core.energy.engine.EnergyContext;
import org.openhab.core.energy.engine.ParticipantState;
import org.openhab.core.events.Event;
import org.openhab.core.events.EventPublisher;
import org.openhab.core.items.Item;
import org.openhab.core.items.ItemNotFoundException;
import org.openhab.core.items.ItemRegistry;
import org.openhab.core.items.events.ItemCommandEvent;
import org.openhab.core.library.items.NumberItem;
import org.openhab.core.library.types.DecimalType;
import org.openhab.core.library.types.OnOffType;
import org.openhab.core.library.types.QuantityType;
import org.openhab.core.library.types.StringType;
import org.openhab.core.library.unit.Units;
import org.openhab.core.types.Command;
import org.openhab.core.types.UnDefType;

/**
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
class ItemActuationSinkTest {

    private static final Instant T0 = Instant.parse("2026-01-01T12:00:00Z");

    private final ItemRegistry itemRegistry = mock(ItemRegistry.class);
    private final EventPublisher eventPublisher = mock(EventPublisher.class);
    private ItemActuationSink sink = new ItemActuationSink(itemRegistry, eventPublisher);

    @BeforeEach
    void setUp() {
        sink = new ItemActuationSink(itemRegistry, eventPublisher);
    }

    @Test
    void identifiesItselfAndTracksAcknowledgements() {
        assertThat(sink.getId(), is("item"));
        assertThat(sink.tracksAcknowledgements(), is(true));
    }

    @Test
    void switchBecomesOnOff() throws Exception {
        item("Heater", List.of(OnOffType.class), UnDefType.NULL);
        EnergyConsumer heater = EnergyConsumer.of("Heater", SimpleProfile.plain());

        sink.dispatch(decision(heater, ControlAction.on()), context(T0, heater));

        assertThat(sent(), contains(OnOffType.ON));
        assertThat(source(), is("org.openhab.core.energy"));
    }

    @Test
    void switchOffBecomesOff() throws Exception {
        item("Heater", List.of(OnOffType.class), OnOffType.ON);
        EnergyConsumer heater = EnergyConsumer.of("Heater", SimpleProfile.plain());

        sink.dispatch(decision(heater, ControlAction.off()), context(T0, heater));

        assertThat(sent(), contains(OnOffType.OFF));
    }

    @Test
    void currentSetpointIsConvertedToTheItemUnit() throws Exception {
        numberItem("Wallbox", Units.AMPERE, UnDefType.NULL);
        EnergyConsumer wallbox = EnergyConsumer.of("Wallbox", ControllableProfile.amperes(6, 32));

        sink.dispatch(decision(wallbox, ControlAction.amperes(16)), context(T0, wallbox));

        assertThat(sent(), contains(new QuantityType<>(16, Units.AMPERE)));
    }

    @Test
    void powerSetpointIsConvertedToKilowatts() throws Exception {
        numberItem("Pump", org.openhab.core.library.unit.MetricPrefix.KILO(Units.WATT), UnDefType.NULL);
        EnergyConsumer pump = EnergyConsumer.of("Pump", ControllableProfile.watts(500, 3000));

        sink.dispatch(decision(pump, ControlAction.watts(2500)), context(T0, pump));

        QuantityType<?> command = (QuantityType<?>) sent().get(0);
        assertThat(command.getUnit(), is(org.openhab.core.library.unit.MetricPrefix.KILO(Units.WATT)));
        assertThat(command.doubleValue(), closeTo(2.5, 1e-9));
    }

    @Test
    void dimensionlessNumberGetsAPlainValueInTheDecisionUnit() throws Exception {
        numberItem("Wallbox", null, UnDefType.NULL);
        EnergyConsumer wallbox = EnergyConsumer.of("Wallbox", ControllableProfile.amperes(6, 32));

        sink.dispatch(decision(wallbox, ControlAction.amperes(10)), context(T0, wallbox));

        assertThat(sent(), contains(new DecimalType(10)));
    }

    @Test
    void stopBecomesZeroInTheItemUnit() throws Exception {
        numberItem("Wallbox", Units.AMPERE, new QuantityType<>(6, Units.AMPERE));
        EnergyConsumer wallbox = EnergyConsumer.of("Wallbox", ControllableProfile.amperes(6, 32));

        sink.dispatch(decision(wallbox, ControlAction.stop()), context(T0, wallbox));

        assertThat(sent(), contains(new QuantityType<>(0, Units.AMPERE)));
    }

    @Test
    void stopOfADimensionlessNumberIsAPlainZero() throws Exception {
        numberItem("Heater", null, new DecimalType(1500));
        EnergyConsumer heater = EnergyConsumer.of("Heater", ControllableProfile.watts(500, 3000));

        sink.dispatch(decision(heater, ControlAction.stop()), context(T0, heater));

        assertThat(sent(), contains(DecimalType.ZERO));
    }

    @Test
    void stopOfAStoppedOrNonNumericItemIsNotSent() throws Exception {
        numberItem("Wallbox", Units.AMPERE, new QuantityType<>(0, Units.AMPERE));
        EnergyConsumer wallbox = EnergyConsumer.of("Wallbox", ControllableProfile.amperes(6, 32));
        item("Heater", List.of(OnOffType.class), OnOffType.ON);
        EnergyConsumer heater = EnergyConsumer.of("Heater", SimpleProfile.plain());

        sink.dispatch(decision(wallbox, ControlAction.stop()), context(T0, wallbox));
        sink.dispatch(decision(heater, ControlAction.stop()), context(T0, heater));

        verifyNoInteractions(eventPublisher);
    }

    @Test
    void incompatibleDimensionIsNotSent() throws Exception {
        numberItem("Wallbox", Units.WATT, UnDefType.NULL);
        EnergyConsumer wallbox = EnergyConsumer.of("Wallbox", ControllableProfile.amperes(6, 32));

        sink.dispatch(decision(wallbox, ControlAction.amperes(10)), context(T0, wallbox));

        verifyNoInteractions(eventPublisher);
    }

    @Test
    void providerSetpointGoesToTheControlItem() throws Exception {
        numberItem("BatteryControl", Units.WATT, UnDefType.NULL);
        EnergyProvider battery = EnergyProvider.controllable("battery", "BatteryPower", ProviderRole.BATTERY,
                "BatteryControl", -5000, 5000, null);

        sink.dispatch(decision(battery, ControlAction.watts(-3000)), context(T0, battery));

        assertThat(sent(), contains(new QuantityType<>(-3000, Units.WATT)));
        assertThat(itemName(), is("BatteryControl"));
    }

    @Test
    void invertedProviderSetpointIsNegated() throws Exception {
        numberItem("BatteryControl", Units.WATT, UnDefType.NULL);
        EnergyProvider battery = EnergyProvider
                .controllable("battery", "BatteryPower", ProviderRole.BATTERY, "BatteryControl", -5000, 5000, null)
                .inverted();

        sink.dispatch(decision(battery, ControlAction.watts(3000)), context(T0, battery));

        assertThat(sent(), contains(new QuantityType<>(-3000, Units.WATT)));
    }

    @Test
    void providerWithoutControlItemIsSkipped() {
        EnergyProvider grid = EnergyProvider.of("Grid", ProviderRole.GRID);

        sink.dispatch(decision(grid, ControlAction.watts(100)), context(T0, grid));

        verifyNoInteractions(eventPublisher);
    }

    @Test
    void modeBecomesAString() throws Exception {
        item("Mode", List.of(StringType.class), UnDefType.NULL);
        EnergyConsumer pump = EnergyConsumer.of("Mode", ModeControllableProfile.of("off", "eco", "boost"));

        sink.dispatch(decision(pump, ControlAction.mode("eco")), context(T0, pump));

        assertThat(sent(), contains(new StringType("eco")));
    }

    @Test
    void modeBecomesANumberForANumericOnlyItem() throws Exception {
        item("Mode", List.of(DecimalType.class), UnDefType.NULL);
        EnergyConsumer pump = EnergyConsumer.of("Mode", ModeControllableProfile.of("0", "1", "2"));

        sink.dispatch(decision(pump, ControlAction.mode("2")), context(T0, pump));

        assertThat(sent(), contains(new DecimalType(2)));
    }

    @Test
    void nonNumericModeIsNotSentToANumericOnlyItem() throws Exception {
        item("Mode", List.of(DecimalType.class), UnDefType.NULL);
        EnergyConsumer pump = EnergyConsumer.of("Mode", ModeControllableProfile.of("off", "eco"));

        sink.dispatch(decision(pump, ControlAction.mode("eco")), context(T0, pump));

        verifyNoInteractions(eventPublisher);
    }

    @Test
    void holdSendsNothing() throws Exception {
        item("Heater", List.of(OnOffType.class), UnDefType.NULL);
        EnergyConsumer heater = EnergyConsumer.of("Heater", SimpleProfile.plain());

        sink.dispatch(decision(heater, ControlAction.hold()), context(T0, heater));

        verifyNoInteractions(eventPublisher);
    }

    @Test
    void missingItemIsSkipped() throws Exception {
        when(itemRegistry.getItem("Heater")).thenThrow(new ItemNotFoundException("Heater"));
        EnergyConsumer heater = EnergyConsumer.of("Heater", SimpleProfile.plain());

        sink.dispatch(decision(heater, ControlAction.on()), context(T0, heater));

        verifyNoInteractions(eventPublisher);
    }

    @Test
    void unsupportedCommandTypeIsSkipped() throws Exception {
        item("Heater", List.of(StringType.class), UnDefType.NULL);
        EnergyConsumer heater = EnergyConsumer.of("Heater", SimpleProfile.plain());

        sink.dispatch(decision(heater, ControlAction.on()), context(T0, heater));

        verifyNoInteractions(eventPublisher);
    }

    @Test
    void setpointToANonNumberItemIsSkipped() throws Exception {
        item("Wallbox", List.of(OnOffType.class), UnDefType.NULL);
        EnergyConsumer wallbox = EnergyConsumer.of("Wallbox", ControllableProfile.amperes(6, 32));

        sink.dispatch(decision(wallbox, ControlAction.amperes(10)), context(T0, wallbox));

        verifyNoInteractions(eventPublisher);
    }

    @Test
    void participantMissingFromTheCycleIsSkipped() {
        EnergyConsumer heater = EnergyConsumer.of("Heater", SimpleProfile.plain());
        EnergyContext empty = EnergyContext.builder(T0, EnergyLevel.NORMAL).build();

        sink.dispatch(decision(heater, ControlAction.on()), empty);

        verifyNoInteractions(eventPublisher);
    }

    @Test
    void identicalCommandIsNotRepeatedInsideTheWindow() throws Exception {
        item("Heater", List.of(OnOffType.class), UnDefType.NULL);
        EnergyConsumer heater = EnergyConsumer.of("Heater", SimpleProfile.plain());

        sink.dispatch(decision(heater, ControlAction.on()), context(T0, heater));
        sink.dispatch(decision(heater, ControlAction.on()), context(T0.plusSeconds(30), heater));

        verify(eventPublisher, times(1)).post(any(Event.class));
    }

    @Test
    void identicalCommandIsRepeatedAfterTheWindowLapses() throws Exception {
        item("Heater", List.of(OnOffType.class), UnDefType.NULL);
        EnergyConsumer heater = EnergyConsumer.of("Heater", SimpleProfile.plain());

        sink.dispatch(decision(heater, ControlAction.on()), context(T0, heater));
        sink.dispatch(decision(heater, ControlAction.on()), context(T0.plusSeconds(61), heater));

        verify(eventPublisher, times(2)).post(any(Event.class));
    }

    @Test
    void theParticipantsOwnWindowApplies() throws Exception {
        item("Heater", List.of(OnOffType.class), UnDefType.NULL);
        EnergyConsumer heater = EnergyConsumer.of("Heater", SimpleProfile.plain()).withAckWindow(Duration.ofSeconds(5));

        sink.dispatch(decision(heater, ControlAction.on()), context(T0, heater));
        sink.dispatch(decision(heater, ControlAction.on()), context(T0.plusSeconds(6), heater));

        verify(eventPublisher, times(2)).post(any(Event.class));
    }

    @Test
    void aDifferentCommandIsSentAtOnce() throws Exception {
        item("Heater", List.of(OnOffType.class), UnDefType.NULL);
        EnergyConsumer heater = EnergyConsumer.of("Heater", SimpleProfile.plain());

        sink.dispatch(decision(heater, ControlAction.on()), context(T0, heater));
        sink.dispatch(decision(heater, ControlAction.off()), context(T0.plusSeconds(1), heater));

        verify(eventPublisher, times(2)).post(any(Event.class));
    }

    @Test
    void nothingIsSentWhenTheItemAlreadyReportsTheValue() throws Exception {
        item("Heater", List.of(OnOffType.class), OnOffType.ON);
        EnergyConsumer heater = EnergyConsumer.of("Heater", SimpleProfile.plain());

        sink.dispatch(decision(heater, ControlAction.on()), context(T0, heater));

        verifyNoInteractions(eventPublisher);
    }

    @Test
    void anAcknowledgedValueInAnotherUnitCountsAsReported() throws Exception {
        numberItem("Pump", Units.WATT,
                new QuantityType<>(2.5, org.openhab.core.library.unit.MetricPrefix.KILO(Units.WATT)));
        EnergyConsumer pump = EnergyConsumer.of("Pump", ControllableProfile.watts(500, 3000));

        sink.dispatch(decision(pump, ControlAction.watts(2500)), context(T0, pump));

        verifyNoInteractions(eventPublisher);
    }

    private static Decision decision(EnergyParticipant participant, ControlAction action) {
        return Decision.of(participant.id(), action, "test", 1);
    }

    private static EnergyContext context(Instant at, EnergyParticipant... participants) {
        EnergyContext.Builder builder = EnergyContext.builder(at, EnergyLevel.NORMAL);
        for (EnergyParticipant participant : participants) {
            builder.participant(ParticipantState.of(participant));
        }
        return builder.build();
    }

    private void item(String name, List<Class<? extends Command>> accepted, org.openhab.core.types.State state)
            throws ItemNotFoundException {
        Item item = mock(Item.class);
        when(item.getAcceptedCommandTypes()).thenReturn(accepted);
        when(item.getState()).thenReturn(state);
        when(itemRegistry.getItem(name)).thenReturn(item);
    }

    private void numberItem(String name, @org.eclipse.jdt.annotation.Nullable Unit<?> unit,
            org.openhab.core.types.State state) throws ItemNotFoundException {
        NumberItem item = mock(NumberItem.class);
        when(item.getAcceptedCommandTypes()).thenReturn(List.of(DecimalType.class, QuantityType.class));
        when(item.getState()).thenReturn(state);
        when(item.getUnit()).thenAnswer(invocation -> unit);
        when(itemRegistry.getItem(name)).thenReturn(item);
    }

    private ItemCommandEvent lastEvent() {
        ArgumentCaptor<Event> captor = ArgumentCaptor.forClass(Event.class);
        verify(eventPublisher, atLeastOnce()).post(captor.capture());
        return (ItemCommandEvent) captor.getValue();
    }

    private List<Command> sent() {
        ArgumentCaptor<Event> captor = ArgumentCaptor.forClass(Event.class);
        verify(eventPublisher, atLeastOnce()).post(captor.capture());
        return captor.getAllValues().stream().map(e -> ((ItemCommandEvent) e).getItemCommand()).toList();
    }

    private String itemName() {
        return lastEvent().getItemName();
    }

    private String source() {
        return String.valueOf(lastEvent().getSource());
    }
}
