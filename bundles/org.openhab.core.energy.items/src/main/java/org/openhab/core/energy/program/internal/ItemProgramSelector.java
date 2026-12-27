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
package org.openhab.core.energy.program.internal;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArraySet;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.energy.spi.ProgramSelector;
import org.openhab.core.events.Event;
import org.openhab.core.events.EventSubscriber;
import org.openhab.core.items.Item;
import org.openhab.core.items.ItemRegistry;
import org.openhab.core.items.events.GroupItemStateChangedEvent;
import org.openhab.core.items.events.ItemStateChangedEvent;
import org.openhab.core.types.State;
import org.openhab.core.types.UnDefType;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;

/**
 * Reads the program a program Item names from its state, and reports every change of an Item it was asked about
 * until it is told to stop.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
@Component(service = { ProgramSelector.class, EventSubscriber.class })
public class ItemProgramSelector implements ProgramSelector, EventSubscriber {

    private final ItemRegistry itemRegistry;
    private final Set<String> followed = ConcurrentHashMap.newKeySet();
    private final Set<ProgramListener> listeners = new CopyOnWriteArraySet<>();

    /** Creates the selector. */
    @Activate
    public ItemProgramSelector(final @Reference ItemRegistry itemRegistry) {
        this.itemRegistry = itemRegistry;
    }

    @Override
    public @Nullable String selectedProgram(String itemName) {
        followed.add(itemName);
        Item item = itemRegistry.get(itemName);
        return item == null ? null : programOf(item.getState());
    }

    @Override
    public void stopFollowing(String itemName) {
        followed.remove(itemName);
    }

    @Override
    public void addProgramListener(ProgramListener listener) {
        listeners.add(listener);
    }

    @Override
    public void removeProgramListener(ProgramListener listener) {
        listeners.remove(listener);
    }

    @Override
    public Set<String> getSubscribedEventTypes() {
        return Set.of(ItemStateChangedEvent.TYPE, GroupItemStateChangedEvent.TYPE);
    }

    @Override
    public void receive(Event event) {
        if (event instanceof ItemStateChangedEvent changed && followed.contains(changed.getItemName())) {
            String program = programOf(changed.getItemState());
            listeners.forEach(listener -> listener.programSelected(changed.getItemName(), program));
        }
    }

    private static @Nullable String programOf(State state) {
        return state instanceof UnDefType ? null : state.toString();
    }
}
