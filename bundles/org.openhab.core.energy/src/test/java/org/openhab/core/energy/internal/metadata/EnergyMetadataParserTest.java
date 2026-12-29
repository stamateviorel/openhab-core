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
package org.openhab.core.energy.internal.metadata;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.openhab.core.energy.ControllableProfile;
import org.openhab.core.energy.EnergyConsumer;
import org.openhab.core.energy.EnergyParticipant;
import org.openhab.core.energy.EnergyProvider;
import org.openhab.core.energy.ProviderRole;
import org.openhab.core.energy.SimpleProfile;
import org.openhab.core.library.types.QuantityType;

/**
 * Tests how one {@code energy} item-metadata entry is read.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class EnergyMetadataParserTest {

    private static EnergyParticipant parse(String itemName, String value, Map<String, Object> configuration)
            throws EnergyMetadataParseException {
        return EnergyMetadataParser.parse(itemName, value, configuration, new ArrayList<>());
    }

    private static String refusal(String value, Map<String, Object> configuration) {
        return String.valueOf(
                assertThrows(EnergyMetadataParseException.class, () -> parse("Battery_Power", value, configuration))
                        .getMessage());
    }

    @Test
    public void gridSolarAndBatteryAreDeclaredAsProviders() throws EnergyMetadataParseException {
        assertThat(parse("Grid_Power", "provider", Map.of("role", "grid")),
                is(new EnergyProvider("Grid_Power", "Grid_Power", ProviderRole.GRID, null, false)));
        assertThat(parse("Solar_Power", "Provider", Map.of("role", "Solar")),
                is(new EnergyProvider("Solar_Power", "Solar_Power", ProviderRole.PV, null, false)));
        assertThat(
                parse("Battery_Power", "provider",
                        Map.of("id", "battery", "role", "battery", "soc", "Battery_Level", "invert", true)),
                is(new EnergyProvider("battery", "Battery_Power", ProviderRole.BATTERY, "Battery_Level", true)));
    }

    @Test
    public void aFlagIsReadFromABooleanOrFromText() throws EnergyMetadataParseException {
        for (Object declared : List.of(true, "true", "TRUE", false, "False", "")) {
            assertThat(parse("Battery_Power", "provider", Map.of("role", "battery", "invert", declared)),
                    is(new EnergyProvider("Battery_Power", "Battery_Power", ProviderRole.BATTERY, null,
                            "true".equalsIgnoreCase(declared.toString()))));
        }
    }

    @Test
    public void aFlagThatIsNeitherTrueNorFalseIsRefused() {
        assertThat(refusal("provider", Map.of("role", "battery", "invert", "yes")),
                is("invert must be true or false, not 'yes'"));
    }

    @Test
    public void aValueOtherThanProviderOrConsumerIsRefused() {
        assertThat(refusal("producer", Map.of()), is("the value must be 'provider' or 'consumer', not 'producer'"));
        assertThat(refusal("", Map.of()), is("the value must be 'provider' or 'consumer', not ''"));
    }

    @Test
    public void aProviderWithoutAReadableRoleIsToldTheRoles() {
        String roles = "grid, pv, battery, wind, generator or producer";
        assertThat(refusal("provider", Map.of()), is("provider needs a role: " + roles));
        assertThat(refusal("provider", Map.of("role", "windmill")), is("unknown role 'windmill', use " + roles));
    }

    @Test
    public void anUnknownKeyIsReportedButDoesNotDropTheDeclaration() throws EnergyMetadataParseException {
        List<String> warnings = new ArrayList<>();
        EnergyMetadataParser.parse("Grid_Power", "provider", Map.of("role", "grid", "Soc", "Some_Item"), warnings);
        assertThat(warnings, contains("unknown key 'Soc' is ignored"));
    }

    @Test
    public void devicesAreDeclaredAsConsumers() throws EnergyMetadataParseException {
        assertThat(parse("Boiler_Switch", "consumer", Map.of("profile", "simple")),
                is(new EnergyConsumer("Boiler_Switch", "Boiler_Switch", new SimpleProfile(), null)));
        assertThat(
                parse("Wallbox_Limit", "Consumer",
                        Map.of("id", "wallbox", "profile", "Controllable", "min", "6 A", "max", "16 A", "measure",
                                "Wallbox_Power")),
                is(new EnergyConsumer("wallbox", "Wallbox_Limit", setpoint("6 A", "16 A"), "Wallbox_Power")));
    }

    @Test
    public void aBareNumberIsWattsAndAUnitIsRead() throws EnergyMetadataParseException {
        for (Object watts : List.of(1400, new BigDecimal("1400"), "1400", "1.4e3", "1400W", "1.4 kW", " 1400.0 W ")) {
            assertThat(parse("Heat_Pump", "consumer", Map.of("profile", "controllable", "min", watts, "max", "2.4 kW")),
                    is(new EnergyConsumer("Heat_Pump", "Heat_Pump", setpoint("1400 W", "2400 W"), null)));
        }
    }

    @Test
    public void aBoundThatCannotBeReadIsRefused() {
        for (String bound : List.of("2,4 kW", "1,400 W", "1 400 W", "6 A 8 A", "6 amps", "NaN", "\u221e", "kW", "0x10",
                "true")) {
            assertThat(refusal("consumer", Map.of("profile", "controllable", "min", bound, "max", "11 kW")),
                    is("min must be a power like '1.4 kW' or a current like '6 A', not '" + bound + "'"));
        }
    }

    @Test
    public void aSetpointDeviceNeedsBothBoundsInOneUnitAndInOrder() {
        assertThat(refusal("consumer", Map.of("profile", "controllable", "min", "6 A")),
                is("controllable consumer needs min and max"));
        assertThat(refusal("consumer", Map.of("profile", "controllable", "min", "6 A", "max", "11 kW")),
                is("min and max must both be powers or both be currents, not 6 A and 11 kW"));
        assertThat(refusal("consumer", Map.of("profile", "controllable", "min", "16 A", "max", "6 A")),
                is("min (16 A) must not exceed max (6 A)"));
        assertThat(refusal("consumer", Map.of("profile", "controllable", "min", "-6 A", "max", "16 A")),
                is("min must not be negative but was -6 A"));
    }

    @Test
    public void aConsumerWithoutAReadableProfileIsToldTheProfiles() {
        assertThat(refusal("consumer", Map.of()), is("consumer needs a profile: simple or controllable"));
        assertThat(refusal("consumer", Map.of("profile", "dimmer")),
                is("unknown profile 'dimmer', use simple or controllable"));
    }

    @Test
    public void aKeyOfAnotherProfileIsIgnoredWithAWarningOnceTheProfileIsKnown() throws EnergyMetadataParseException {
        List<String> warnings = new ArrayList<>();
        EnergyMetadataParser.parse("Boiler_Switch", "consumer", Map.of("profile", "simple", "min", "6 A"), warnings);
        assertThat(warnings, contains("unknown key 'min' is ignored"));

        warnings.clear();
        assertThrows(EnergyMetadataParseException.class, () -> EnergyMetadataParser.parse("Wallbox_Limit", "consumer",
                Map.of("Profile", "controllable", "min", "6 A"), warnings));
        assertThat(warnings, contains("unknown key 'Profile' is ignored"));
    }

    private static ControllableProfile setpoint(String min, String max) {
        return new ControllableProfile(new QuantityType<>(min), new QuantityType<>(max));
    }
}
