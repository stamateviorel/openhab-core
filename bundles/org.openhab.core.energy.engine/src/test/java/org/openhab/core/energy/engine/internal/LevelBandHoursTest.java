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
package org.openhab.core.energy.engine.internal;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.openhab.core.energy.EnergyLevel;
import org.openhab.core.energy.level.LevelCounts;
import org.openhab.core.energy.level.PlannedLevelSchedule;
import org.openhab.core.energy.level.internal.EnergyLevelConfiguration;
import org.openhab.core.energy.window.SlotSeries;

/**
 * The band sizes given in hours instead of price periods.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class LevelBandHoursTest {

    private static final Instant MIDNIGHT = Instant.parse("2026-12-18T23:00:00Z");

    private static SlotSeries day(Duration width) {
        int size = (int) (Duration.ofDays(1).toMillis() / width.toMillis());
        double[] values = new double[size];
        for (int i = 0; i < size; i++) {
            values[i] = i;
        }
        return SlotSeries.uniform(MIDNIGHT, width, values);
    }

    @Test
    public void hoursAreTheSameTimeWhateverTheLengthOfAPricePeriod() {
        EnergyLevelConfiguration config = EnergyLevelConfiguration
                .fromProperties(Map.of("overcapacityHours", 4, "encouragedHours", "2.5", "blockedHours", 1));

        assertThat(config.countsFor(day(Duration.ofHours(1))), is(LevelCounts.of(4, 3, 1)));
        assertThat(config.countsFor(day(Duration.ofMinutes(15))), is(LevelCounts.of(16, 10, 4)));
    }

    @Test
    public void aSlotCountWinsOverHours() {
        EnergyLevelConfiguration config = EnergyLevelConfiguration
                .fromProperties(Map.of("overcapacitySlots", 2, "overcapacityHours", 4, "blockedHours", 2));

        assertThat(config.countsFor(day(Duration.ofMinutes(15))), is(LevelCounts.of(2, 4, 8)));
    }

    @Test
    public void withoutHoursTheSlotsAreUsedAsTheyStand() {
        EnergyLevelConfiguration config = EnergyLevelConfiguration
                .fromProperties(Map.of("overcapacitySlots", 3, "encouragedSlots", 5, "blockedSlots", 6));

        assertThat(config.countsFor(day(Duration.ofMinutes(15))), is(LevelCounts.of(3, 5, 6)));
        assertThat(config, is(EnergyLevelConfiguration
                .fromProperties(Map.of("overcapacitySlots", 3, "encouragedSlots", 5, "blockedSlots", 6))));
    }

    @Test
    public void theDerivationCutsTheBandsInHours() {
        SlotSeries quarters = day(Duration.ofMinutes(15));
        PlannedLevelSchedule plan = EnergyLevelConfiguration
                .fromProperties(Map.of("overcapacityHours", 1, "encouragedHours", 0, "blockedHours", 0))
                .createDerivation().derive(quarters);

        List<EnergyLevel> levels = new ArrayList<>();
        for (int i = 0; i < quarters.size(); i++) {
            levels.add(plan.levelAt(quarters.slotAt(i).start()).orElseThrow());
        }
        assertThat(levels.subList(0, 4), everyItem(is(EnergyLevel.OVERCAPACITY)));
        assertThat(levels.get(4), is(EnergyLevel.NORMAL));
    }

    @Test
    public void aNegativeHourIsReportedAndIgnored() {
        List<String> rejected = new ArrayList<>();
        EnergyLevelConfiguration config = EnergyLevelConfiguration.fromProperties(Map.of("blockedHours", -1),
                rejected::add);

        assertThat(rejected, hasSize(1));
        assertThat(config.countsFor(day(Duration.ofHours(1))), is(LevelCounts.of(4, 4, 4)));
    }
}
