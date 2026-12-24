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

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasItem;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.Duration;
import java.time.LocalTime;
import java.util.Map;
import java.util.Objects;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.openhab.core.energy.BatchProfile;
import org.openhab.core.energy.Deadline;
import org.openhab.core.energy.Demand;
import org.openhab.core.energy.EnergyConsumer;
import org.openhab.core.energy.EnergyLevel;
import org.openhab.core.energy.internal.metadata.EnergyMetadataParser.ParsedDeclaration;
import org.openhab.core.energy.util.ModelChecks;
import org.openhab.core.library.unit.Units;

/**
 * Tests that the key spellings of earlier builds are still read.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class EarlierKeySpellingsTest {

    private static EnergyConsumer consumer(Map<String, Object> configuration) throws EnergyMetadataParseException {
        return (EnergyConsumer) EnergyMetadataParser.parse("Device", "consumer", configuration).participant();
    }

    @Test
    public void aDemandInKilowattHoursWithADeadlineHourIsRead() throws EnergyMetadataParseException {
        Demand demand = Objects
                .requireNonNull(consumer(Map.of("profile", "simple", "demandKwh", 4, "deadlineHour", 7)).demand());

        assertThat(demand.kilowattHours(), is(4.0));
        assertThat(demand.deadline(), is(Deadline.daily(LocalTime.of(7, 0))));
    }

    @Test
    public void aDeadlineHourOutsideTheDayIsRefused() {
        assertThrows(EnergyMetadataParseException.class,
                () -> consumer(Map.of("profile", "simple", "demandKwh", 4, "deadlineHour", 24)));
    }

    @Test
    public void aRatingInWattsAndARuntimeInHoursAreRead() throws EnergyMetadataParseException {
        BatchProfile batch = (BatchProfile) consumer(Map.of("profile", "batch", "ratedW", 2000, "runtimeHours", 2.5))
                .profile();

        assertThat(ModelChecks.toDouble(batch.ratedPower(), Units.WATT, "ratedPower"), is(2000.0));
        assertThat(batch.runtime(), is(Duration.ofMinutes(150)));
    }

    @Test
    public void theKeysOfAProgramAreReadTheSameWay() throws EnergyMetadataParseException {
        ParsedDeclaration parsed = EnergyMetadataParser.parse("Dishwasher_Start", "consumer",
                Map.of("profile", "batch", "ratedW", 2000, "runtimeHours", 2, "programs", "eco", "programItem",
                        "Dishwasher_Program", "eco_ratedW", 900, "eco_runtimeHours", 3.5));

        BatchProfile eco = (BatchProfile) ((EnergyConsumer) parsed.participantFor("eco")).profile();
        assertThat(ModelChecks.toDouble(eco.ratedPower(), Units.WATT, "ratedPower"), is(900.0));
        assertThat(eco.runtime(), is(Duration.ofMinutes(210)));
    }

    @Test
    public void aRuntimeThatIsNotANumberIsRefused() {
        assertThrows(EnergyMetadataParseException.class,
                () -> consumer(Map.of("profile", "batch", "ratedW", 2000, "runtimeHours", "soon")));
        assertThrows(EnergyMetadataParseException.class,
                () -> consumer(Map.of("profile", "batch", "ratedW", 2000, "runtimeHours", -1)));
    }

    @Test
    public void levelNeverMarksAConsumerHandsOffAndIsReported() throws EnergyMetadataParseException {
        ParsedDeclaration simple = EnergyMetadataParser.parse("Sauna_Switch", "consumer",
                Map.of("profile", "simple", "level", "never"));

        assertThat(((EnergyConsumer) simple.participant()).handsOff(), is(true));
        assertThat(simple.warnings(), hasItem(containsString("handsOff")));

        ParsedDeclaration batch = EnergyMetadataParser.parse("Dishwasher_Start", "consumer",
                Map.of("profile", "batch", "ratedW", 2000, "runtimeHours", 2, "level", "never"));

        assertThat(((EnergyConsumer) batch.participant()).handsOff(), is(true));
        assertThat(batch.warnings(), hasItem(containsString("handsOff")));
    }

    @Test
    public void aLevelCodeAndAlwaysAreRead() throws EnergyMetadataParseException {
        assertThat(consumer(Map.of("profile", "simple", "level", "2")).levelGate().orElseThrow().minimumLevel(),
                is(EnergyLevel.ENCOURAGED));
        assertThat(consumer(Map.of("profile", "simple", "level", "always")).levelGate().orElseThrow().minimumLevel(),
                is(EnergyLevel.BLOCKED));
        assertThrows(EnergyMetadataParseException.class, () -> consumer(Map.of("profile", "simple", "level", "7")));
    }
}
