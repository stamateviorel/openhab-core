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

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.junit.jupiter.api.Test;
import org.openhab.core.energy.EnergyConsumer;
import org.openhab.core.energy.EnergyParticipant;
import org.openhab.core.energy.EnergyProvider;
import org.openhab.core.energy.ProviderRole;
import org.openhab.core.energy.SimpleProfile;
import org.openhab.core.library.types.DecimalType;
import org.openhab.core.library.types.QuantityType;
import org.openhab.core.library.unit.Units;
import org.openhab.core.types.State;
import org.openhab.core.types.UnDefType;

/**
 * Test class for {@link EnergyFlowCalculator}.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class EnergyFlowCalculatorTest {

    private static final Instant NOW = Instant.parse("2026-12-04T10:00:00Z");

    private static QuantityType<?> kw(double value) {
        return QuantityType.valueOf(value + " kW");
    }

    private static QuantityType<?> watts(double value) {
        return QuantityType.valueOf(value + " W");
    }

    private static EnergyProvider provider(String id, ProviderRole role, boolean invert) {
        return new EnergyProvider(id, id, role, null, null, null, null, EnergyProvider.DEFAULT_PRIORITY, invert,
                Map.of(), null, null, null, null, null, null);
    }

    private static EnergyFlowsDTO compute(Map<String, State> states, EnergyParticipant... participants) {
        return new EnergyFlowCalculator(states::get,
                participant -> new ParticipantLabel(participant.itemName().toUpperCase(Locale.ROOT), null))
                .compute(List.of(participants), NOW);
    }

    @Test
    public void derivesTheHouseLoadFromTheSiteConvention() {
        EnergyFlowsDTO flows = compute(Map.of("grid", watts(-2000), "pv", watts(5000), "bat", watts(1000)),
                provider("grid", ProviderRole.GRID, false), provider("pv", ProviderRole.PV, false),
                provider("bat", ProviderRole.BATTERY, false));

        assertThat(flows.timestamp, is("2026-12-04T10:00:00Z"));
        assertThat(flows.grid, is(-2000.0));
        assertThat(flows.pv, is(5000.0));
        assertThat(flows.battery, is(1000.0));
        assertThat(flows.house, is(6000.0));
    }

    @Test
    public void countsWindAndAGeneratorAsProductionInTheHouseLoad() {
        EnergyFlowsDTO flows = compute(
                Map.of("grid", watts(-500), "pv", watts(1000), "wind", watts(300), "genset", watts(2000)),
                provider("grid", ProviderRole.GRID, false), provider("pv", ProviderRole.PV, false),
                provider("wind", ProviderRole.WIND, false), provider("genset", ProviderRole.GENERATOR, false));

        assertThat(flows.pv, is(1000.0));
        assertThat(flows.production, is(2300.0));
        assertThat(flows.house, is(3800.0));
    }

    @Test
    public void leavesTheHouseLoadOutWhileAGeneratorReadingIsStale() {
        EnergyFlowsDTO flows = compute(Map.of("grid", watts(-500), "genset", UnDefType.UNDEF),
                provider("grid", ProviderRole.GRID, false), provider("genset", ProviderRole.GENERATOR, false));

        assertThat(flows.production, is(nullValue()));
        assertThat(flows.house, is(nullValue()));
    }

    @Test
    public void invertsADeviceThatCountsTheOtherWayRound() {
        EnergyFlowsDTO flows = compute(Map.of("grid", watts(3000)), provider("grid", ProviderRole.GRID, true));

        assertThat(flows.grid, is(-3000.0));
        assertThat(flows.participants.get(0).watts, is(-3000.0));
        assertThat(flows.house, is(3000.0));
    }

    @Test
    public void convertsQuantitiesToWattsAndAcceptsPlainNumbers() {
        EnergyFlowsDTO flows = compute(Map.of("grid", kw(1.5), "pv", new DecimalType(250)),
                provider("grid", ProviderRole.GRID, false), provider("pv", ProviderRole.PV, false));

        assertThat(flows.grid, is(1500.0));
        assertThat(flows.pv, is(250.0));
    }

    @Test
    public void marksUndefinedNullAndMissingItemsStale() {
        EnergyFlowsDTO flows = compute(Map.of("grid", UnDefType.UNDEF, "pv", UnDefType.NULL),
                provider("grid", ProviderRole.GRID, false), provider("pv", ProviderRole.PV, false),
                provider("bat", ProviderRole.BATTERY, false));

        assertThat(flows.participants, hasSize(3));
        flows.participants.forEach(flow -> {
            assertThat(flow.stale, is(true));
            assertThat(flow.watts, is(nullValue()));
        });
        assertThat(flows.grid, is(nullValue()));
        assertThat(flows.pv, is(nullValue()));
        assertThat(flows.battery, is(nullValue()));
        assertThat(flows.house, is(nullValue()));
    }

    @Test
    public void aReadingThatIsNotAPowerIsStale() {
        EnergyFlowsDTO flows = compute(Map.of("grid", new QuantityType<>(16, Units.AMPERE)),
                provider("grid", ProviderRole.GRID, false));

        assertThat(flows.participants.get(0).stale, is(true));
        assertThat(flows.grid, is(nullValue()));
    }

    @Test
    public void aStaleBatteryWithholdsTheHouseLoadButNotTheGrid() {
        EnergyFlowsDTO flows = compute(Map.of("grid", watts(-1000), "pv", watts(0), "bat", UnDefType.UNDEF),
                provider("grid", ProviderRole.GRID, false), provider("pv", ProviderRole.PV, false),
                provider("bat", ProviderRole.BATTERY, false));

        assertThat(flows.grid, is(-1000.0));
        assertThat(flows.house, is(nullValue()));
    }

    @Test
    public void aSiteWithoutPvOrBatteryStillHasAHouseLoad() {
        EnergyFlowsDTO flows = compute(Map.of("grid", watts(-800)), provider("grid", ProviderRole.GRID, false));

        assertThat(flows.pv, is(nullValue()));
        assertThat(flows.battery, is(nullValue()));
        assertThat(flows.house, is(800.0));
    }

    @Test
    public void withoutAGridThereIsNoHouseLoad() {
        EnergyFlowsDTO flows = compute(Map.of("pv", watts(100)), provider("pv", ProviderRole.PV, false));

        assertThat(flows.house, is(nullValue()));
    }

    @Test
    public void sumsProvidersOfOneRole() {
        EnergyFlowsDTO flows = compute(Map.of("pv1", watts(100), "pv2", watts(250), "grid", watts(0)),
                provider("pv1", ProviderRole.PV, false), provider("pv2", ProviderRole.PV, false),
                provider("grid", ProviderRole.GRID, false));

        assertThat(flows.pv, is(350.0));
    }

    @Test
    public void readsAConsumerFromItsMeasurementItem() {
        EnergyConsumer metered = EnergyConsumer
                .of("car", "car_switch", SimpleProfile.plain(), EnergyConsumer.DEFAULT_PRIORITY)
                .withMeasurement("car_power");
        EnergyConsumer unmetered = EnergyConsumer.of("boiler", SimpleProfile.plain());
        EnergyConsumer dead = EnergyConsumer
                .of("heater", "heater_switch", SimpleProfile.plain(), EnergyConsumer.DEFAULT_PRIORITY)
                .withMeasurement("heater_power");
        Map<String, @Nullable State> states = Map.of("car_power", kw(7.4), "heater_power", UnDefType.UNDEF);

        EnergyFlowsDTO flows = new EnergyFlowCalculator(states::get,
                participant -> new ParticipantLabel(participant.itemName().toUpperCase(Locale.ROOT), null))
                .compute(List.of(metered), NOW);
        assertThat(flows.participants.get(0).watts, is(7400.0));
        assertThat(flows.participants.get(0).itemName, is("car_power"));

        flows = compute(Map.of(), unmetered);
        assertThat(flows.participants.get(0).watts, is(nullValue()));
        assertThat(flows.participants.get(0).stale, is(false));
        assertThat(flows.participants.get(0).itemName, is(nullValue()));

        flows = new EnergyFlowCalculator(states::get,
                participant -> new ParticipantLabel(participant.itemName().toUpperCase(Locale.ROOT), null))
                .compute(List.of(dead), NOW);
        assertThat(flows.participants.get(0).stale, is(true));
    }

    @Test
    public void aConsumerWithOnlyAMeterHasNoWattsAndIsNotStale() {
        EnergyConsumer meterOnly = EnergyConsumer
                .of("sauna", "sauna_switch", SimpleProfile.plain(), EnergyConsumer.DEFAULT_PRIORITY)
                .withMeter("sauna_energy");
        Map<String, State> states = Map.of("sauna_energy", new DecimalType(1234));

        ParticipantFlowDTO flow = compute(states, meterOnly).participants.get(0);

        assertThat(flow.watts, is(nullValue()));
        assertThat(flow.stale, is(false));
        assertThat(flow.itemName, is(nullValue()));
    }

    @Test
    public void flowsCarryTheLabelAndTheBatteryStateOfCharge() {
        EnergyProvider battery = EnergyProvider.controllable("bat", "bat", ProviderRole.BATTERY, "bat_ctl", -5000, 5000,
                "soc");
        EnergyConsumer car = EnergyConsumer.of("car", "car_switch", SimpleProfile.plain(),
                EnergyConsumer.DEFAULT_PRIORITY);

        EnergyFlowsDTO flows = compute(Map.of("bat", watts(0), "soc", new DecimalType(63.5)), battery, car);

        assertThat(flows.participants.get(0).label, is("BAT"));
        assertThat(flows.participants.get(0).soc, is(63.5));
        assertThat(flows.participants.get(1).label, is("CAR_SWITCH"));
        assertThat(flows.participants.get(1).soc, is(nullValue()));
    }

    @Test
    public void theStateOfChargeIsAbsentUnlessItIsAPercentage() {
        EnergyProvider battery = EnergyProvider.controllable("bat", "bat", ProviderRole.BATTERY, "bat_ctl", -5000, 5000,
                "soc");

        assertThat(compute(Map.of("bat", watts(0), "soc", UnDefType.UNDEF), battery).participants.get(0).soc,
                is(nullValue()));
        assertThat(compute(Map.of("bat", watts(0)), battery).participants.get(0).soc, is(nullValue()));
        assertThat(compute(Map.of("bat", watts(0), "soc", new DecimalType(140)), battery).participants.get(0).soc,
                is(nullValue()));
        assertThat(
                compute(Map.of("bat", watts(0), "soc", QuantityType.valueOf("80 %")), battery).participants.get(0).soc,
                is(80.0));
    }
}
