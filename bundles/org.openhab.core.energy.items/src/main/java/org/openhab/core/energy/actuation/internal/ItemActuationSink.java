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

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import javax.measure.Unit;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.energy.ControlAction;
import org.openhab.core.energy.ControllableProfile;
import org.openhab.core.energy.EnergyConstants;
import org.openhab.core.energy.EnergyConsumer;
import org.openhab.core.energy.EnergyParticipant;
import org.openhab.core.energy.EnergyProvider;
import org.openhab.core.energy.SignConvention;
import org.openhab.core.energy.engine.ActuationSink;
import org.openhab.core.energy.engine.Decision;
import org.openhab.core.energy.engine.EnergyContext;
import org.openhab.core.energy.engine.ParticipantState;
import org.openhab.core.energy.engine.support.EngineUnits;
import org.openhab.core.events.AbstractEvent;
import org.openhab.core.events.Event;
import org.openhab.core.events.EventPublisher;
import org.openhab.core.events.EventSubscriber;
import org.openhab.core.items.Item;
import org.openhab.core.items.ItemNotFoundException;
import org.openhab.core.items.ItemRegistry;
import org.openhab.core.items.events.ItemEventFactory;
import org.openhab.core.items.events.ItemStateUpdatedEvent;
import org.openhab.core.library.items.NumberItem;
import org.openhab.core.library.types.DecimalType;
import org.openhab.core.library.types.OnOffType;
import org.openhab.core.library.types.QuantityType;
import org.openhab.core.library.types.StringType;
import org.openhab.core.library.unit.Units;
import org.openhab.core.types.Command;
import org.openhab.core.types.State;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Sends the energy engine's decisions to the control Items of the participants as commands.
 * <p>
 * It is used when the {@code actuationSink} setting of the engine names it, or when that setting names another command
 * target and the {@code sinkId} of a participant names this one. A {@code sinkId} only chooses among the sinks: while
 * the site names no command target, the engine only logs, whatever a participant names. The engine hands this sink
 * nothing while shadow mode, the master stop or a per-algorithm or per-participant shadow applies.
 * <p>
 * The target is the participant's Item for a consumer and the control Item for a provider. A decision is translated
 * as follows: a switch becomes {@code ON} or {@code OFF}; a mode becomes a string, or a number for an Item that only
 * accepts numbers; a power or current setpoint becomes a quantity in the unit of the Item; a stop becomes zero in the
 * unit of the Item. For an Item without a dimension a setpoint becomes a plain number, in amperes when the participant
 * declares its range as a current and in watts when it declares it as a power. A setpoint of the other dimension is
 * refused there, except zero, because such an Item cannot tell the two apart. A setpoint to a provider that counts the
 * opposite way round is negated.
 * A hold sends nothing.
 * <p>
 * A decision this sink cannot deliver, because the participant has no control Item, the Item does not exist or the
 * Item cannot take the command, is refused with an {@link IllegalStateException} that names the Item and the reason.
 * <p>
 * This sink acknowledges for itself: an identical command is not sent again while the Item does not report the
 * commanded value and the participant's acknowledgement window (60 seconds by default) has not run out. A different
 * command is sent at once. What it remembers about an Item goes when no participant in the cycle is controlled through
 * that Item any more.
 * <p>
 * It watches who updates the state of the control Items it is asked about. Autoupdate sets the state of an Item that no
 * channel reports as soon as the Item receives a command, so for such an Item it reports a delivery gap: the state
 * follows every command whether the device took it or not.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
@Component(service = { ActuationSink.class, EventSubscriber.class })
public class ItemActuationSink implements ActuationSink, EventSubscriber {

    /**
     * The id this sink is selected by.
     */
    public static final String ID = "item";

    /**
     * The source of the commands this sink sends.
     */
    public static final String SOURCE = AbstractEvent.buildSource(EnergyConstants.EVENT_SOURCE, null);

    static final Duration DEFAULT_WINDOW = Duration.ofSeconds(60);

    /** The source of the state updates autoupdate makes in place of a channel. */
    static final String AUTOUPDATE_SOURCE = "org.openhab.core.autoupdate";

    private static final double EPSILON = 1e-9;

    private final Logger logger = LoggerFactory.getLogger(ItemActuationSink.class);
    private final ItemRegistry itemRegistry;
    private final EventPublisher eventPublisher;
    private final Map<String, Sent> lastSent = new ConcurrentHashMap<>();
    private final Map<String, Boolean> setByAutoupdate = new ConcurrentHashMap<>();

    @Activate
    public ItemActuationSink(final @Reference ItemRegistry itemRegistry,
            final @Reference EventPublisher eventPublisher) {
        this.itemRegistry = itemRegistry;
        this.eventPublisher = eventPublisher;
    }

    @Override
    public String getId() {
        return ID;
    }

    @Override
    public boolean tracksAcknowledgements() {
        return true;
    }

    @Override
    public Optional<String> deliveryGap(EnergyParticipant participant) {
        String itemName = controlItemName(participant);
        if (itemName == null || !Boolean.TRUE.equals(setByAutoupdate.computeIfAbsent(itemName, name -> false))) {
            return Optional.empty();
        }
        return Optional.of("commands to " + itemName + " are confirmed by autoupdate, not by the device, so a command "
                + "the device never got goes unnoticed: link " + itemName + " to a channel that reports the device, "
                + "or set autoupdate=\"false\" on it and update it from the device");
    }

    @Override
    public Set<String> getSubscribedEventTypes() {
        return Set.of(ItemStateUpdatedEvent.TYPE);
    }

    @Override
    public void receive(Event event) {
        if (event instanceof ItemStateUpdatedEvent update) {
            setByAutoupdate.computeIfPresent(update.getItemName(),
                    (name, before) -> AUTOUPDATE_SOURCE.equals(update.getSource()));
        }
    }

    @Override
    public void dispatch(Decision decision, EnergyContext context) {
        if (decision.action() instanceof ControlAction.Hold) {
            return;
        }
        Optional<ParticipantState> state = context.participant(decision.participantId());
        if (state.isEmpty()) {
            throw new IllegalStateException("participant '" + decision.participantId() + "' is not in the cycle");
        }
        forgetItemsThatLeft(context);
        EnergyParticipant participant = state.get().participant();
        String itemName = controlItemName(participant);
        if (itemName == null) {
            throw new IllegalStateException("participant '" + participant.id() + "' has no control Item");
        }
        Item item;
        try {
            item = itemRegistry.getItem(itemName);
        } catch (ItemNotFoundException e) {
            throw new IllegalStateException("Item '" + itemName + "' does not exist");
        }
        Command command = toCommand(decision.action(), item, participant);
        if (command == null) {
            throw new IllegalStateException("Item '" + itemName + "' of type " + item.getType() + " cannot take "
                    + decision.action().describe() + refusalNote(decision.action(), item, participant));
        }
        if (reports(item.getState(), command)) {
            logger.debug("Not sending {}: Item '{}' already is {}", decision.describe(), itemName, command);
            lastSent.remove(itemName);
            return;
        }
        Duration declared = participant.ackWindow();
        Duration window = declared == null ? DEFAULT_WINDOW : declared;
        Sent previous = lastSent.get(itemName);
        if (previous != null && previous.command().equals(command)
                && context.timestamp().isBefore(previous.at().plus(window))) {
            logger.debug("Not sending {}: Item '{}' has not yet acknowledged the identical command",
                    decision.describe(), itemName);
            return;
        }
        eventPublisher.post(ItemEventFactory.createCommandEvent(itemName, command, SOURCE));
        lastSent.put(itemName, new Sent(command, context.timestamp()));
        logger.debug("Sent {} to Item '{}' for {}", command, itemName, decision.describe());
    }

    /** Keeps what is remembered by Item name to the control Items of the participants in the cycle. */
    private void forgetItemsThatLeft(EnergyContext context) {
        Set<String> present = new HashSet<>();
        for (ParticipantState state : context.participants().values()) {
            String itemName = controlItemName(state.participant());
            if (itemName != null) {
                present.add(itemName);
            }
        }
        lastSent.keySet().retainAll(present);
        setByAutoupdate.keySet().retainAll(present);
    }

    private static @Nullable String controlItemName(EnergyParticipant participant) {
        if (participant instanceof EnergyProvider provider) {
            return provider.controlItemName();
        }
        return participant instanceof EnergyConsumer consumer ? consumer.itemName() : null;
    }

    private static @Nullable Command toCommand(ControlAction action, Item item, EnergyParticipant participant) {
        boolean inverted = participant instanceof EnergyProvider provider && provider.invert();
        return switch (action) {
            case ControlAction.Switch onOff ->
                item.getAcceptedCommandTypes().contains(OnOffType.class) ? OnOffType.from(onOff.on()) : null;
            case ControlAction.SetMode mode -> modeCommand(mode.mode(), item);
            case ControlAction.SetPower power -> setpoint(power.power(), Units.WATT, inverted, item, participant);
            case ControlAction.SetCurrent current ->
                setpoint(current.current(), Units.AMPERE, inverted, item, participant);
            case ControlAction.Stop stop -> zero(item);
            case ControlAction.Hold hold -> null;
        };
    }

    private static @Nullable Command zero(Item item) {
        if (!(item instanceof NumberItem numberItem)) {
            return null;
        }
        Unit<?> itemUnit = numberItem.getUnit();
        return itemUnit == null ? DecimalType.ZERO : new QuantityType<>(0, itemUnit);
    }

    private static @Nullable Command modeCommand(String mode, Item item) {
        if (item.getAcceptedCommandTypes().contains(StringType.class)) {
            return new StringType(mode);
        }
        if (item.getAcceptedCommandTypes().contains(DecimalType.class)) {
            try {
                return new DecimalType(new BigDecimal(mode.trim()));
            } catch (NumberFormatException e) {
                return null;
            }
        }
        return null;
    }

    private static @Nullable Command setpoint(QuantityType<?> value, Unit<?> unit, boolean inverted, Item item,
            EnergyParticipant participant) {
        if (!(item instanceof NumberItem numberItem)) {
            return null;
        }
        QuantityType<?> signed = inverted ? signedCopy(value, unit) : value;
        if (signed == null) {
            return null;
        }
        Unit<?> itemUnit = numberItem.getUnit();
        return itemUnit == null ? plainSetpoint(signed, participant) : signed.toUnit(itemUnit);
    }

    private static @Nullable Command plainSetpoint(QuantityType<?> value, EnergyParticipant participant) {
        if (value.doubleValue() == 0) {
            return DecimalType.ZERO;
        }
        Unit<?> declared = declaredUnit(participant);
        QuantityType<?> plain = declared == null ? null : value.toUnit(declared);
        return plain == null ? null : new DecimalType(plain.toBigDecimal());
    }

    /** Says what a refused setpoint to an Item without a dimension was held against, empty for any other refusal. */
    private static String refusalNote(ControlAction action, Item item, EnergyParticipant participant) {
        boolean setpoint = action instanceof ControlAction.SetPower || action instanceof ControlAction.SetCurrent;
        if (!setpoint || !(item instanceof NumberItem numberItem) || numberItem.getUnit() != null) {
            return "";
        }
        Unit<?> declared = declaredUnit(participant);
        return ": the Item has no dimension and the participant declares "
                + (declared == null ? "no range" : "its range in " + declared);
    }

    /** Returns amperes or watts, as the participant declares its range, or {@code null} when it declares none. */
    private static @Nullable Unit<?> declaredUnit(EnergyParticipant participant) {
        if (participant instanceof EnergyConsumer consumer) {
            return consumer.profile() instanceof ControllableProfile profile ? EngineUnits.setpointUnit(profile) : null;
        }
        if (participant instanceof EnergyProvider provider && provider.minPower() != null) {
            return provider.isPowerClamped() ? Units.WATT : Units.AMPERE;
        }
        return null;
    }

    private static @Nullable QuantityType<?> signedCopy(QuantityType<?> value, Unit<?> unit) {
        QuantityType<?> converted = value.toUnit(unit);
        return converted == null ? null
                : new QuantityType<>(SignConvention.normalize(converted.doubleValue(), true), converted.getUnit());
    }

    private static boolean reports(State state, Command command) {
        if (command instanceof QuantityType<?> wanted) {
            if (state instanceof QuantityType<?> reported) {
                QuantityType<?> inUnit = reported.toUnit(wanted.getUnit());
                return inUnit != null && Math.abs(inUnit.doubleValue() - wanted.doubleValue()) < EPSILON;
            }
            return false;
        }
        if (command instanceof DecimalType wanted) {
            return state instanceof DecimalType reported && reported.compareTo(wanted) == 0;
        }
        if (command instanceof StringType wanted) {
            return state instanceof StringType && state.toString().equalsIgnoreCase(wanted.toString());
        }
        return command.equals(state);
    }

    private record Sent(Command command, Instant at) {
    }
}
