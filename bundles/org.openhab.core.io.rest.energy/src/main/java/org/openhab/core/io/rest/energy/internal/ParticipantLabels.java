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
package org.openhab.core.io.rest.energy.internal;

import java.util.ArrayDeque;
import java.util.Collection;
import java.util.Deque;
import java.util.HashSet;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.energy.EnergyConsumer;
import org.openhab.core.energy.EnergyParticipant;
import org.openhab.core.energy.EnergyProvider;
import org.openhab.core.items.Item;
import org.openhab.core.semantics.SemanticsPredicates;

/**
 * Names the participants for a user: by the semantic Equipment their Item belongs to, as a device is known to people,
 * and else by what the Item itself is called.
 * <p>
 * Providers that share one Equipment, such as the grid, PV and battery readings of one inverter, keep the label of
 * their
 * Item: the label of the Equipment would not tell them apart.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
class ParticipantLabels {

    private final Function<String, @Nullable Item> items;
    private final Supplier<Collection<EnergyParticipant>> participants;

    /**
     * @param items returns the named Item, or {@code null} if there is none
     * @param participants returns the participants of the site
     */
    ParticipantLabels(Function<String, @Nullable Item> items, Supplier<Collection<EnergyParticipant>> participants) {
        this.items = items;
        this.participants = participants;
    }

    /** Returns the label of the participant, looking for an Equipment from its own Item and then its measurement. */
    ParticipantLabel of(EnergyParticipant participant) {
        String itemName = participant.itemName();
        String own = labelOf(itemName);
        String measure = participant instanceof EnergyConsumer consumer ? consumer.measureItemName() : null;
        for (String name : measure == null ? new String[] { itemName } : new String[] { itemName, measure }) {
            Item item = items.apply(name);
            Item equipment = item == null ? null : equipmentOf(item);
            if (equipment != null) {
                String label = equipment.getLabel();
                boolean shared = participant instanceof EnergyProvider
                        && sharedWithAnotherProvider(participant, equipment);
                return new ParticipantLabel(label == null || label.isBlank() || shared ? own : label,
                        equipment.getName());
            }
        }
        return new ParticipantLabel(own, null);
    }

    private boolean sharedWithAnotherProvider(EnergyParticipant participant, Item equipment) {
        for (EnergyParticipant other : participants.get()) {
            if (other instanceof EnergyProvider && !other.id().equals(participant.id())) {
                Item item = items.apply(other.itemName());
                Item otherEquipment = item == null ? null : equipmentOf(item);
                if (otherEquipment != null && otherEquipment.getName().equals(equipment.getName())) {
                    return true;
                }
            }
        }
        return false;
    }

    /** Returns the label of the named Item, or the name when there is no such Item or it has no label. */
    String labelOf(String itemName) {
        Item item = items.apply(itemName);
        String label = item == null ? null : item.getLabel();
        return label == null || label.isBlank() ? itemName : label;
    }

    /** Returns the nearest Equipment among the groups the Item is in, directly or through other groups. */
    private @Nullable Item equipmentOf(Item item) {
        Set<String> seen = new HashSet<>();
        Deque<String> queue = new ArrayDeque<>(item.getGroupNames());
        while (!queue.isEmpty()) {
            String name = queue.removeFirst();
            Item group = seen.add(name) ? items.apply(name) : null;
            if (group != null) {
                if (SemanticsPredicates.isEquipment().test(group)) {
                    return group;
                }
                queue.addAll(group.getGroupNames());
            }
        }
        return null;
    }
}
