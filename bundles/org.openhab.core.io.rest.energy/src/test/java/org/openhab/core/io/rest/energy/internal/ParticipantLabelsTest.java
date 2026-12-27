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

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.openhab.core.energy.EnergyConsumer;
import org.openhab.core.energy.EnergyParticipant;
import org.openhab.core.energy.EnergyProvider;
import org.openhab.core.energy.ProviderRole;
import org.openhab.core.energy.SimpleProfile;
import org.openhab.core.items.GroupItem;
import org.openhab.core.items.Item;
import org.openhab.core.library.items.NumberItem;

/**
 * Test class for {@link ParticipantLabels}.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class ParticipantLabelsTest {

    private final Map<String, Item> items = new HashMap<>();
    private final List<EnergyParticipant> participants = new ArrayList<>();
    private final ParticipantLabels labels = new ParticipantLabels(items::get, () -> participants);

    private NumberItem number(String name, String label, String... groups) {
        NumberItem item = new NumberItem(name);
        item.setLabel(label);
        for (String group : groups) {
            item.addGroupName(group);
        }
        items.put(name, item);
        return item;
    }

    private GroupItem group(String name, String label, String tag, String... groups) {
        GroupItem item = new GroupItem(name);
        item.setLabel(label);
        if (!tag.isEmpty()) {
            item.addTag(tag);
        }
        for (String group : groups) {
            item.addGroupName(group);
        }
        items.put(name, item);
        return item;
    }

    private static EnergyConsumer consumer(String itemName) {
        return EnergyConsumer.of("c", itemName, SimpleProfile.plain(), 5);
    }

    @Test
    public void theEquipmentOfTheItemNamesTheParticipant() {
        group("Dishwasher", "Dishwasher", "Equipment");
        number("Dish_Switch", "Dishwasher power", "Dishwasher");

        ParticipantLabel label = labels.of(consumer("Dish_Switch"));

        assertThat(label.label(), is("Dishwasher"));
        assertThat(label.equipmentName(), is("Dishwasher"));
    }

    @Test
    public void anEquipmentFurtherUpTheGroupsIsFound() {
        group("Kitchen", "Kitchen", "Location");
        group("Heat_Pump", "Heat pump", "Equipment", "Kitchen");
        group("Heat_Pump_Parts", "Parts", "", "Heat_Pump");
        number("Hp_Mode", "Mode", "Heat_Pump_Parts");

        ParticipantLabel label = labels.of(consumer("Hp_Mode"));

        assertThat(label.label(), is("Heat pump"));
        assertThat(label.equipmentName(), is("Heat_Pump"));
    }

    @Test
    public void theMeasurementItemIsLookedAtWhenTheControlItemHasNoEquipment() {
        group("Boiler", "Boiler", "Equipment");
        number("Boiler_Switch", "Switch");
        number("Boiler_Power", "Power", "Boiler");

        ParticipantLabel label = labels.of(consumer("Boiler_Switch").withMeasurement("Boiler_Power"));

        assertThat(label.label(), is("Boiler"));
        assertThat(label.equipmentName(), is("Boiler"));
    }

    @Test
    public void anItemOutsideAnyEquipmentKeepsItsLabelAndElseItsName() {
        group("Plain_Group", "Plain", "");
        number("Grid_Power", "Grid power", "Plain_Group");
        number("Pv_Power", " ");

        assertThat(labels.of(EnergyProvider.of("grid", "Grid_Power", ProviderRole.GRID)),
                is(new ParticipantLabel("Grid power", null)));
        assertThat(labels.of(EnergyProvider.of("pv", "Pv_Power", ProviderRole.PV)),
                is(new ParticipantLabel("Pv_Power", null)));
        assertThat(labels.of(EnergyProvider.of("ghost", "Ghost", ProviderRole.PV)),
                is(new ParticipantLabel("Ghost", null)));
    }

    @Test
    public void anEquipmentWithoutALabelLeavesTheItemLabelButStillGivesItsName() {
        group("Charger", "", "Equipment");
        number("Ev_Current", "EV charge current", "Charger");

        ParticipantLabel label = labels.of(consumer("Ev_Current"));

        assertThat(label.label(), is("EV charge current"));
        assertThat(label.equipmentName(), is("Charger"));
    }

    @Test
    public void groupsThatLoopDoNotHangTheLookup() {
        group("A", "A", "", "B");
        group("B", "B", "", "A");
        number("Item", "Item", "A");

        assertThat(labels.of(consumer("Item")), is(new ParticipantLabel("Item", null)));
    }

    @Test
    public void providersSharingAnEquipmentKeepTheirItemLabels() {
        group("Inverter", "Solar inverter", "Equipment");
        group("Battery_Pack", "Home battery", "Equipment");
        number("Pv_Power", "Solar power", "Inverter");
        number("Grid_Power", "Grid power", "Inverter");
        number("Battery_Power", "Battery power", "Battery_Pack");
        EnergyProvider pv = EnergyProvider.of("pv", "Pv_Power", ProviderRole.PV);
        EnergyProvider grid = EnergyProvider.of("grid", "Grid_Power", ProviderRole.GRID);
        EnergyProvider battery = EnergyProvider.of("battery", "Battery_Power", ProviderRole.BATTERY);
        participants.addAll(List.of(pv, grid, battery));

        assertThat(labels.of(pv), is(new ParticipantLabel("Solar power", "Inverter")));
        assertThat(labels.of(grid), is(new ParticipantLabel("Grid power", "Inverter")));
        assertThat(labels.of(battery), is(new ParticipantLabel("Home battery", "Battery_Pack")));
    }
}
