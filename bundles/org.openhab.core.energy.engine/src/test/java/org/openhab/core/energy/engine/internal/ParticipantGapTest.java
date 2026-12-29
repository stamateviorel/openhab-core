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
import static org.mockito.Mockito.mock;
import static org.openhab.core.energy.engine.internal.EngineTestFixtures.*;

import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ScheduledExecutorService;

import javax.measure.quantity.Power;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.junit.jupiter.api.Test;
import org.openhab.core.energy.BatchProfile;
import org.openhab.core.energy.ChargeMode;
import org.openhab.core.energy.ControllableProfile;
import org.openhab.core.energy.Deadline;
import org.openhab.core.energy.Demand;
import org.openhab.core.energy.EnergyConsumer;
import org.openhab.core.energy.EnergyParticipant;
import org.openhab.core.energy.EnergyProvider;
import org.openhab.core.energy.LevelGate;
import org.openhab.core.energy.ModeControllableProfile;
import org.openhab.core.energy.ProviderRole;
import org.openhab.core.energy.SimpleProfile;
import org.openhab.core.energy.engine.ActuationSink;
import org.openhab.core.energy.engine.Decision;
import org.openhab.core.energy.engine.EnergyContext;
import org.openhab.core.energy.events.EnergyCycleEvent;
import org.openhab.core.library.types.OnOffType;
import org.openhab.core.library.types.QuantityType;
import org.openhab.core.library.types.StringType;
import org.openhab.core.library.unit.Units;

/**
 * The declaration gaps that tell a site what is wrong with a device and how to fix it.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class ParticipantGapTest {

    private final MutableClock clock = new MutableClock(T0);
    private final MapItemStateReader reader = new MapItemStateReader();
    private final RecordingEventPublisher published = new RecordingEventPublisher();
    private final ScheduledExecutorService scheduler = mock(ScheduledExecutorService.class);

    private final EnergyProvider grid = EnergyProvider.of("grid", "Grid_Power", ProviderRole.GRID);

    private Map<String, String> gaps(Map<String, Object> configuration, EnergyParticipant... participants) {
        return gaps(configuration, new RecordingSink(), participants);
    }

    private Map<String, String> gaps(Map<String, Object> configuration, ActuationSink sink,
            EnergyParticipant... participants) {
        EnergyParticipant[] all = new EnergyParticipant[participants.length + 1];
        all[0] = grid;
        System.arraycopy(participants, 0, all, 1, participants.length);
        EnergyEngine engine = new EnergyEngine(scheduler, clock, reader, withRecordingSink(configuration));
        engine.setParticipantSnapshotSource(new FixedParticipants(all));
        engine.addActuationSink(sink);
        engine.setEventPublisher(published);
        reader.putWatts("Grid_Power", 0);
        clock.advance(Duration.ofMinutes(1));

        engine.runCycleNow();

        return published.events(EnergyCycleEvent.TYPE).stream().map(EnergyCycleEvent.class::cast)
                .reduce((first, second) -> second).orElseThrow().getCycle().participantGaps;
    }

    private static SimpleProfile simple(@Nullable Double onThreshold, @Nullable Double rated) {
        return new SimpleProfile(onThreshold == null ? null : new QuantityType<Power>(onThreshold, Units.WATT),
                rated == null ? null : new QuantityType<Power>(rated, Units.WATT), null, null, null, null,
                LevelGate.always());
    }

    @Test
    public void aWatchOnlyDeviceIsNotAskedToDeclareItsPhases() {
        EnergyConsumer charger = EnergyConsumer.of("charger", "Charger_Current", ControllableProfile.amperes(6, 16), 1);
        reader.put("Watched_Current", new QuantityType<>(10, Units.AMPERE));
        reader.put("Charger_Current", new QuantityType<>(10, Units.AMPERE));

        Map<String, String> gaps = gaps(Map.of("phaseBudgets", "1:5000,2:5000,3:5000"),
                EnergyConsumer.of("watched", "Watched_Current", ControllableProfile.amperes(6, 16), 1).withHandsOff(),
                charger);

        assertThat(gaps, not(hasKey("watched")));
        assertThat(gaps, hasEntry(is("charger"), containsString("declares no phases")));
    }

    @Test
    public void anOnThresholdFarAboveTheRatedPowerIsReported() {
        reader.put("Pump_Switch", OnOffType.OFF);
        reader.put("Boiler_Switch", OnOffType.OFF);

        Map<String, String> gaps = gaps(Map.of(), EnergyConsumer.of("pump", "Pump_Switch", simple(2000.0, 1000.0), 2),
                EnergyConsumer.of("boiler", "Boiler_Switch", simple(1400.0, 1000.0), 2));

        assertThat(gaps, hasEntry(is("pump"), allOf(containsString("onThreshold of 2000 W"),
                containsString("set onThreshold below the power it really draws"))));
        assertThat(gaps, not(hasKey("boiler")));
    }

    @Test
    public void aDeviceWithoutAPowerFigureIsReportedWhileALimitIsDeclared() {
        reader.put("Freezer_Switch", OnOffType.OFF).put("Boiler_Switch", OnOffType.OFF);
        EnergyConsumer freezer = EnergyConsumer.of("freezer", "Freezer_Switch", simple(null, null), 2);
        EnergyConsumer boiler = EnergyConsumer.of("boiler", "Boiler_Switch", simple(null, 2000.0), 2);

        Map<String, String> gaps = gaps(Map.of("phaseCurrentLimit", 25), freezer, boiler);

        assertThat(gaps, hasEntry(is("freezer"), containsString("declare ratedPower")));
        assertThat(gaps.getOrDefault("boiler", ""), not(containsString("declare ratedPower")));
        assertThat(gaps(Map.of(), freezer), not(hasKey("freezer")));
        assertThat(gaps(Map.of("budget", 5000), freezer.withHandsOff()), not(hasKey("freezer")));
    }

    @Test
    public void aProgramThatNothingStartsASecondTimeIsReported() {
        reader.put("Washer_Switch", OnOffType.OFF).put("Washer_Ready", OnOffType.OFF).put("Washer_Mode",
                new StringType("auto"));
        EnergyConsumer washer = EnergyConsumer.of("washer", "Washer_Switch",
                BatchProfile.flat(2000, Duration.ofHours(2)), 2);

        assertThat(gaps(Map.of(), washer), hasEntry(is("washer"),
                allOf(containsString("started once"), containsString("ready"), containsString("deadline"))));
        assertThat(gaps(Map.of(), washer.withReadiness("Washer_Ready")), not(hasKey("washer")));
        assertThat(gaps(Map.of(), washer.withChargeMode(ChargeMode.AUTO, "Washer_Mode")), not(hasKey("washer")));
        assertThat(gaps(Map.of(), washer.withDemand(
                Demand.of(new QuantityType<>(1.5, Units.KILOWATT_HOUR), Deadline.at(T0.plus(Duration.ofHours(8)))))),
                not(hasKey("washer")));
        assertThat(gaps(Map.of(), washer.withHandsOff()), not(hasKey("washer")));
    }

    @Test
    public void modesWithoutADeclaredDrawAreReportedWhileALimitIsDeclared() {
        reader.put("HeatPump_Mode", new StringType("normal"));
        ModeControllableProfile modes = ModeControllableProfile.of("blocked", "normal", "encouraged", "forced");
        QuantityType<Power> draw = new QuantityType<>(2000, Units.WATT);
        EnergyConsumer bare = EnergyConsumer.of("heatpump", "HeatPump_Mode", modes, 1);
        EnergyConsumer partly = EnergyConsumer.of("heatpump", "HeatPump_Mode",
                modes.withModeDraws(Map.of("normal", draw, "encouraged", draw)), 1);
        EnergyConsumer declared = EnergyConsumer.of("heatpump", "HeatPump_Mode",
                modes.withModeDraws(Map.of("normal", draw, "encouraged", draw, "forced", draw)), 1);
        Map<String, Object> limited = Map.of("budget", 5000);

        assertThat(gaps(limited, bare), hasEntry(is("heatpump"),
                allOf(containsString("normal, encouraged, forced"), containsString("modeDraws"))));
        assertThat(gaps(limited, partly),
                hasEntry(is("heatpump"), allOf(containsString("forced"), not(containsString("encouraged")))));
        assertThat(gaps(limited, declared), not(hasKey("heatpump")));
        assertThat(gaps(Map.of(), bare), not(hasKey("heatpump")));
    }

    @Test
    public void aPriceAwareBatteryWithoutACapacityIsReported() {
        EnergyProvider battery = EnergyProvider.controllable("battery", "Battery_Power", ProviderRole.BATTERY,
                "Battery_Setpoint", -5000, 5000, null);
        reader.putWatts("Battery_Power", 0);

        assertThat(gaps(Map.of("batteryStrategy", "price-aware"), battery),
                hasEntry(is("battery"), containsString("set batteryCapacity")));
        assertThat(gaps(Map.of("batteryStrategy", "price-aware", "batteryCapacity", 10), battery),
                not(hasKey("battery")));
        assertThat(gaps(Map.of(), battery), not(hasKey("battery")));
    }

    @Test
    public void aMaximumAboveTheMainFuseIsReported() {
        reader.put("Wallbox_Current", new QuantityType<>(10, Units.AMPERE));
        reader.put("Heater_Power", new QuantityType<>(0, Units.WATT));
        EnergyConsumer wallbox = EnergyConsumer.of("wallbox", "Wallbox_Current", ControllableProfile.amperes(6, 32), 1)
                .withPhases(Set.of(1, 2, 3));
        EnergyConsumer heater = EnergyConsumer.of("heater", "Heater_Power", ControllableProfile.watts(0, 9000), 1)
                .withPhases(Set.of(1, 2, 3));

        Map<String, String> gaps = gaps(Map.of("phaseCurrentLimit", 25), wallbox, heater);

        assertThat(gaps, hasEntry(is("wallbox"),
                allOf(containsString("max of 32 A is above the 25 A"), containsString("lower max to 25 A"))));
        assertThat(gaps, not(hasKey("heater")));
        assertThat(gaps(Map.of("phaseCurrentLimit", 25, "budget", 8000), heater),
                hasEntry(is("heater"), containsString("max of 9000 W is above the site power budget of 8000 W")));
        assertThat(gaps(Map.of("phaseCurrentLimit", 32), wallbox), not(hasKey("wallbox")));
    }

    @Test
    public void aSinkThatCannotSeeItsDeliveriesIsReportedForTheDevicesItSteers() {
        EnergyProvider battery = EnergyProvider.controllable("battery", "Battery_Power", ProviderRole.BATTERY,
                "Battery_Setpoint", -3000, 3000, null);
        EnergyConsumer heater = EnergyConsumer.of("heater", "Heater_Switch", simple(null, 1000.0), 2).withHandsOff();
        reader.putWatts("Battery_Power", 0).put("Heater_Switch", OnOffType.OFF);
        ActuationSink autoupdated = new ActuationSink() {
            @Override
            public String getId() {
                return "recording";
            }

            @Override
            public void dispatch(Decision decision, EnergyContext context) {
            }

            @Override
            public Optional<String> deliveryGap(EnergyParticipant participant) {
                return Optional.of("commands to " + participant.id() + " are confirmed by autoupdate");
            }
        };

        Map<String, String> gaps = gaps(Map.of(), autoupdated, battery, heater);

        assertThat(gaps, hasEntry("battery", "commands to battery are confirmed by autoupdate"));
        assertThat(gaps, not(hasKey("heater")));
        assertThat(gaps(Map.of(), battery), not(hasKey("battery")));
    }
}
