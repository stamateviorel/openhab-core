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
import static org.hamcrest.Matchers.is;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.openhab.core.energy.ControllableProfile;
import org.openhab.core.energy.EnergyConsumer;
import org.openhab.core.energy.EnergyParticipantRegistry;
import org.openhab.core.energy.EnergyProvider;
import org.openhab.core.energy.ProviderRole;
import org.openhab.core.energy.SimpleProfile;
import org.openhab.core.items.Item;
import org.openhab.core.items.ItemRegistry;
import org.openhab.core.library.types.QuantityType;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import jakarta.ws.rs.core.Response;

/**
 * Tests the answers of {@link EnergyResource} as a client gets them.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class EnergyResourceTest {

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    private final EnergyParticipantRegistry registryMock = mock(EnergyParticipantRegistry.class);
    private final ItemRegistry itemRegistryMock = mock(ItemRegistry.class);
    private final EnergyResource resource = new EnergyResource(registryMock, itemRegistryMock);

    private void state(String itemName, String state) {
        Item itemMock = mock(Item.class);
        when(itemMock.getState()).thenReturn(new QuantityType<>(state));
        when(itemRegistryMock.get(itemName)).thenReturn(itemMock);
    }

    private void declare() {
        when(registryMock.getParticipants()).thenReturn(
                List.of(new EnergyProvider("battery", "Battery_Power", ProviderRole.BATTERY, "Battery_Level", true),
                        new EnergyConsumer("boiler", "Boiler_Switch", new SimpleProfile(), null),
                        new EnergyProvider("grid", "Grid_Power", ProviderRole.GRID, null, false),
                        new EnergyConsumer("wallbox", "Wallbox_Limit",
                                new ControllableProfile(new QuantityType<>("6 A"), new QuantityType<>("16 A")),
                                "Wallbox_Power")));
    }

    private static void assertAnswer(Response response, String expected) {
        assertThat(response.getStatus(), is(200));
        assertThat(GSON.toJson(response.getEntity()), is(expected.strip()));
    }

    @Test
    public void participantsAreDescribedByWhatTheyDeclare() {
        declare();

        assertAnswer(resource.getParticipants(), """
                {
                  "participants": [
                    {
                      "id": "battery",
                      "type": "provider",
                      "itemName": "Battery_Power",
                      "role": "battery",
                      "invert": true,
                      "socItemName": "Battery_Level"
                    },
                    {
                      "id": "boiler",
                      "type": "consumer",
                      "itemName": "Boiler_Switch",
                      "profileType": "simple"
                    },
                    {
                      "id": "grid",
                      "type": "provider",
                      "itemName": "Grid_Power",
                      "role": "grid",
                      "invert": false
                    },
                    {
                      "id": "wallbox",
                      "type": "consumer",
                      "itemName": "Wallbox_Limit",
                      "profileType": "controllable",
                      "measureItemName": "Wallbox_Power"
                    }
                  ]
                }
                """);
    }

    @Test
    public void flowsAreReadFromTheItemStates() {
        declare();
        state("Battery_Power", "1.2 kW");
        state("Battery_Level", "64 %");
        state("Grid_Power", "-3000 W");

        assertAnswer(resource.getFlows(), """
                {
                  "grid": -3000.0,
                  "battery": -1200.0,
                  "house": 4200.0,
                  "participants": [
                    {
                      "id": "battery",
                      "type": "provider",
                      "role": "battery",
                      "itemName": "Battery_Power",
                      "watts": -1200.0,
                      "soc": 64.0,
                      "stale": false
                    },
                    {
                      "id": "boiler",
                      "type": "consumer",
                      "stale": false
                    },
                    {
                      "id": "grid",
                      "type": "provider",
                      "role": "grid",
                      "itemName": "Grid_Power",
                      "watts": -3000.0,
                      "stale": false
                    },
                    {
                      "id": "wallbox",
                      "type": "consumer",
                      "itemName": "Wallbox_Power",
                      "stale": true
                    }
                  ]
                }
                """);
    }

    @Test
    public void nothingDeclaredIsAnEmptyAnswer() {
        when(registryMock.getParticipants()).thenReturn(List.of());

        assertAnswer(resource.getParticipants(), """
                {
                  "participants": []
                }
                """);
        assertAnswer(resource.getFlows(), """
                {
                  "participants": []
                }
                """);
    }
}
