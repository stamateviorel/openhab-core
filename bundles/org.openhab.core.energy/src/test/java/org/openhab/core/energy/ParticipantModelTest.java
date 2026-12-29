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
package org.openhab.core.energy;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Arrays;
import java.util.List;
import java.util.Optional;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.openhab.core.library.types.QuantityType;

/**
 * Tests the invariants of the participant model data types.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class ParticipantModelTest {

    @Test
    public void everyRoleButTheGridAndABatteryIsProduction() {
        assertThat(Arrays.stream(ProviderRole.values()).filter(ProviderRole::isProduction).toList(),
                contains(ProviderRole.PV, ProviderRole.WIND, ProviderRole.GENERATOR, ProviderRole.PRODUCER));
    }

    @Test
    public void providerRolesParseTheirAliasesInAnyCase() {
        for (ProviderRole role : ProviderRole.values()) {
            role.names().forEach(name -> assertThat(ProviderRole.parse(name), is(Optional.of(role))));
        }
        assertThat(ProviderRole.parse(" Solar "), is(Optional.of(ProviderRole.PV)));
        assertThat(ProviderRole.parse("windmill"), is(Optional.empty()));
    }

    @Test
    public void aProviderRefusesABlankName() {
        assertThrows(IllegalArgumentException.class,
                () -> new EnergyProvider(" ", "Grid_Power", ProviderRole.GRID, null, false));
        assertThrows(IllegalArgumentException.class,
                () -> new EnergyProvider("grid", "", ProviderRole.GRID, null, false));
        assertThrows(IllegalArgumentException.class,
                () -> new EnergyProvider("battery", "Battery_Power", ProviderRole.BATTERY, " ", false));
    }

    @Test
    public void aConsumerRefusesABlankName() {
        SimpleProfile simple = new SimpleProfile();
        assertThrows(IllegalArgumentException.class, () -> new EnergyConsumer("", "Boiler_Switch", simple, null));
        assertThrows(IllegalArgumentException.class, () -> new EnergyConsumer("boiler", " ", simple, null));
        assertThrows(IllegalArgumentException.class, () -> new EnergyConsumer("boiler", "Boiler_Switch", simple, " "));
    }

    @Test
    public void theBoundsOfASetpointAreKeptInWattsOrAmperes() {
        ControllableProfile power = new ControllableProfile(new QuantityType<>("1.4 kW"), new QuantityType<>("11 kW"));
        assertThat(power.min(), is(new QuantityType<>("1400 W")));
        assertThat(power.max().toString(), is("11000 W"));

        ControllableProfile current = new ControllableProfile(new QuantityType<>("6000 mA"),
                new QuantityType<>("16 A"));
        assertThat(current.min().toString(), is("6 A"));
        assertThat(current.max().toString(), is("16 A"));
    }

    @Test
    public void theBoundsOfASetpointAreOfOneKindNotNegativeAndInOrder() {
        for (List<String> bounds : List.of(List.of("6 A", "11 kW"), List.of("1.4 kW", "16 A"),
                List.of("5 kWh", "11 kWh"), List.of("-1 W", "10 W"), List.of("16 A", "6 A"))) {
            assertThrows(IllegalArgumentException.class,
                    () -> new ControllableProfile(new QuantityType<>(bounds.getFirst()),
                            new QuantityType<>(bounds.getLast())),
                    bounds.toString());
        }
        assertThat(new ControllableProfile(new QuantityType<>("0 W"), new QuantityType<>("0 W")).kind(),
                is(PowerProfile.Kind.CONTROLLABLE));
    }
}
