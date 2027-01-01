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
import static org.openhab.core.energy.engine.internal.EngineTestFixtures.*;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.junit.jupiter.api.Test;
import org.openhab.core.energy.ElectricalLimits;
import org.openhab.core.energy.EnergyConsumer;
import org.openhab.core.energy.EnergyLevel;
import org.openhab.core.energy.EnergyParticipant;
import org.openhab.core.energy.EnergyProvider;
import org.openhab.core.energy.ProviderRole;
import org.openhab.core.energy.engine.BatteryDischarge;
import org.openhab.core.energy.engine.EnergyContext;
import org.openhab.core.energy.engine.StaleReading;
import org.openhab.core.library.types.DecimalType;
import org.openhab.core.library.types.QuantityType;
import org.openhab.core.library.types.StringType;
import org.openhab.core.library.unit.Units;
import org.openhab.core.types.UnDefType;

/**
 * What the snapshot reads for the electrical-limit floor: the uncontrolled load per phase, and what
 * it does with a reading that is missing, stale or in an unknown unit.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class EnergyContextFactoryTest {

    private static final ElectricalLimits PHASES = ElectricalLimits.ofWatts(30000).withPhaseWatts(1, 5750)
            .withPhaseWatts(2, 5750).withPhaseWatts(3, 5750);

    private final MutableClock clock = new MutableClock(T0);
    private final MapItemStateReader reader = new MapItemStateReader();
    private final EnergyContextFactory factory = new EnergyContextFactory(reader, clock);

    private final EnergyProvider grid = EnergyProvider.of("grid", "Grid_Power", ProviderRole.GRID);
    private final EnergyProvider phasedGrid = grid.withPhaseItems(Map.of(1, "Grid_L1", 2, "Grid_L2", 3, "Grid_L3"));
    private final EnergyConsumer ev = wallbox("ev", 1, 6, 32).withPhases(Set.of(1, 2, 3)).withMeasurement("EV_Power");

    private EnergyContext snapshot(ElectricalLimits limits, @Nullable Duration staleAfter,
            EnergyParticipant... participants) {
        return factory.createSnapshot(List.of(participants), EnergyLevel.NORMAL,
                new EnergyContextFactory.SnapshotRequest(limits, Set.of(), staleAfter));
    }

    @Test
    public void thePhaseLoadIsTheImportOnThePhaseLessTheMeasuredConsumersShare() {
        reader.putWatts("Grid_Power", -9900).putWatts("Grid_L1", -5300).putWatts("Grid_L2", -2300)
                .putWatts("Grid_L3", -2300).putWatts("EV_Power", 6900);

        EnergyContext context = snapshot(PHASES, null, phasedGrid, ev);

        assertThat(context.uncontrolledPhaseWatts(1), is(3000.0));
        assertThat(context.uncontrolledPhaseWatts(2), is(0.0));
        assertThat(context.uncontrolledLoadWatts(), is(3000.0));
    }

    @Test
    public void aCarIsTakenOutOfTheReadingsForNoMoreThanItsSetpointExplains() {
        // the car was turned down from 20 A to 7 A, and its own meter still shows the 13800 W it drew
        reader.putWatts("Grid_Power", -10830).putWatts("Grid_L1", -5610).putWatts("Grid_L2", -2610)
                .putWatts("Grid_L3", -2610).putWatts("EV_Power", 13800)
                .put("ev_Current", new QuantityType<>(7, Units.AMPERE));

        EnergyContext context = snapshot(PHASES, null, phasedGrid, ev);

        // 7 A on three phases is 5313 W with the mains at the top of its tolerance, 1771 W on a phase
        assertThat(context.uncontrolledPhaseWatts(1), is(closeTo(3839, 0.5)));
        assertThat(context.uncontrolledLoadWatts(), is(closeTo(5517, 0.5)));
    }

    @Test
    public void theImportOfAPhaseIsFiledAsItWasReadWhateverTheMeasuredConsumersDraw() {
        // the sun delivers part of what the car draws on every phase
        reader.putWatts("Grid_Power", -3000).putWatts("Grid_L1", -1500).putWatts("Grid_L2", -1500)
                .putWatts("Grid_L3", 0).putWatts("EV_Power", 6900);

        EnergyContext context = snapshot(PHASES, null, phasedGrid, ev);

        assertThat(context.uncontrolledPhaseWatts(1), is(0.0));
        assertThat(context.phaseImportWatts(1).getAsDouble(), is(1500.0));
        assertThat(context.phaseImportWatts(3).getAsDouble(), is(0.0));
    }

    @Test
    public void everyGridReadingKeepsItsOwnTimeAndOneWhoseTimeIsUnknownHasNone() {
        reader.putWatts("Grid_Power", -3000).putWatts("Grid_L1", -1000).putWatts("Grid_L2", -1000)
                .putWatts("Grid_L3", -1000).putWatts("EV_Power", 0);
        reader.putLastUpdate("Grid_Power", T0.minusSeconds(5)).putLastUpdate("Grid_L1", T0.minusSeconds(20))
                .putLastUpdate("Grid_L2", T0.minusSeconds(8));

        EnergyContext context = snapshot(PHASES, null, phasedGrid, ev);

        assertThat(context.gridReadAt(), is(T0.minusSeconds(5)));
        assertThat(context.phaseReadAt(), is(Map.of(1, T0.minusSeconds(20), 2, T0.minusSeconds(8))));
    }

    private EnergyContext limited(ElectricalLimits limits) {
        return factory.createSnapshot(List.of(grid), EnergyLevel.NORMAL, new EnergyContextFactory.SnapshotRequest(
                limits, Set.of(), null, BatteryDischarge.IGNORE, Map.of(), null, 230, null, "Grid_Limit"));
    }

    @Test
    public void aLimitSetFromOutsideLowersTheSiteBudgetAndIsReported() {
        reader.putWatts("Grid_Power", -1000).put("Grid_Limit", QuantityType.valueOf("4.2 kW"));

        assertThat(limited(ElectricalLimits.ofWatts(30000).withPhaseWatts(1, 5750)).limits(),
                is(ElectricalLimits.ofWatts(4200).withPhaseWatts(1, 5750)));
        assertThat(factory.readingGaps().get(DeclarationGaps.SITE), containsString("4200 W set from outside"));
        assertThat(limited(ElectricalLimits.unlimited()).limits().totalBudgetWatts().getAsDouble(), is(4200.0));
    }

    @Test
    public void aLimitSetFromOutsideAboveTheBudgetChangesNothing() {
        reader.putWatts("Grid_Power", -1000).putWatts("Grid_Limit", 50000);

        assertThat(limited(ElectricalLimits.ofWatts(30000)).limits(), is(ElectricalLimits.ofWatts(30000)));
        assertThat(factory.readingGaps().get(DeclarationGaps.SITE), is(nullValue()));
    }

    @Test
    public void aLimitItemWithoutAValueSetsNoLimitAndOneThatIsNotAPowerIsReported() {
        reader.putWatts("Grid_Power", -1000).put("Grid_Limit", UnDefType.UNDEF);

        assertThat(limited(ElectricalLimits.unlimited()).limits().isUnlimited(), is(true));
        assertThat(factory.readingGaps().get(DeclarationGaps.SITE), is(nullValue()));

        reader.put("Grid_Limit", new StringType("dimmed"));

        assertThat(limited(ElectricalLimits.unlimited()).limits().isUnlimited(), is(true));
        assertThat(factory.readingGaps().get(DeclarationGaps.SITE), containsString("not a power"));

        reader.putWatts("Grid_Limit", -5);

        assertThat(limited(ElectricalLimits.unlimited()).limits().isUnlimited(), is(true));
    }

    @Test
    public void whatAGeneratorProducesIsPartOfTheLoadOfTheSite() {
        EnergyProvider generator = EnergyProvider.of("genset", "Genset_Power", ProviderRole.GENERATOR);
        reader.putWatts("Grid_Power", -1000).putWatts("Genset_Power", 2500).putWatts("EV_Power", 0);

        EnergyContext context = snapshot(PHASES, null, grid, generator, ev);

        assertThat(context.uncontrolledLoadWatts(), is(3500.0));
        assertThat(context.pvPower(), is(nullValue()));
    }

    @Test
    public void withoutAPhaseReadingTheWholeUncontrolledLoadIsAssumedOnEveryPhase() {
        reader.putWatts("Grid_Power", -4000).putWatts("EV_Power", 0);

        EnergyContext context = snapshot(PHASES, null, grid, ev);

        assertThat(context.uncontrolledPhaseWatts(1), is(4000.0));
        assertThat(context.uncontrolledPhaseWatts(3), is(4000.0));
        assertThat(factory.readingGaps().get("grid"), containsString("phase 1"));
        assertThat(context.measurementsStale(), is(false));
    }

    @Test
    public void aPhaseReadingThatCannotBeReadPutsTheSiteInItsSafeState() {
        reader.putWatts("Grid_Power", -4000).putWatts("Grid_L1", -1000).put("Grid_L2", UnDefType.UNDEF)
                .putWatts("Grid_L3", -1000).putWatts("EV_Power", 0);

        assertThat(snapshot(PHASES, null, phasedGrid, ev).measurementsStale(), is(true));
    }

    @Test
    public void limitsWithoutAGridProviderRefuseEveryIncrease() {
        reader.putWatts("EV_Power", 0);

        EnergyContext context = snapshot(ElectricalLimits.ofWatts(10000), null, ev);

        assertThat(context.measurementsStale(), is(true));
        assertThat(factory.readingGaps().get(ElectricalLimitFloor.ID), containsString("no grid provider"));
        // without limits there is nothing to protect, so nothing to refuse
        assertThat(snapshot(ElectricalLimits.unlimited(), null, ev).measurementsStale(), is(false));
    }

    @Test
    public void aPlainNumberIsReadAsWattsAndReported() {
        reader.put("Grid_Power", new DecimalType(-3.5)).putWatts("EV_Power", 0);

        EnergyContext context = snapshot(ElectricalLimits.unlimited(), null, grid, ev);

        assertThat(Objects.requireNonNull(context.gridPower()).doubleValue(), is(-3.5));
        assertThat(factory.readingGaps().get("grid"), containsString("Number:Power"));
    }

    @Test
    public void aFlakyConsumerMeterOnlyLosesThatConsumerItsMeasurement() {
        reader.putWatts("Grid_Power", -9000).put("EV_Power", UnDefType.UNDEF);

        EnergyContext context = snapshot(ElectricalLimits.ofWatts(20000), null, grid, ev);

        assertThat(context.measurementsStale(), is(false));
        assertThat(context.participant("ev").orElseThrow().hasMeasurement(), is(false));
        // its draw stays in the uncontrolled load, which the grid reading still carries
        assertThat(context.uncontrolledLoadWatts(), is(9000.0));
        assertThat(factory.readingGaps().get("ev"), containsString("EV_Power"));
    }

    @Test
    public void aStaleConsumerMeterIsNotSubtracted() {
        reader.putWatts("Grid_Power", -2000).putWatts("EV_Power", 7000).putLastUpdate("Grid_Power", T0)
                .putLastUpdate("EV_Power", T0.minus(Duration.ofMinutes(30)));

        EnergyContext context = snapshot(ElectricalLimits.ofWatts(20000), Duration.ofMinutes(5), grid, ev);

        assertThat(context.measurementsStale(), is(false));
        assertThat(context.uncontrolledLoadWatts(), is(2000.0));
    }

    @Test
    public void aGridReadingIsCheckedForAgeEvenWhenNoAgeIsConfigured() {
        EnergyProvider pv = EnergyProvider.of("pv", "PV_Power", ProviderRole.PV);
        reader.putWatts("Grid_Power", 0).putWatts("PV_Power", 0).putLastUpdate("PV_Power",
                T0.minus(Duration.ofHours(3)));

        reader.putLastUpdate("Grid_Power", T0.minus(Duration.ofMinutes(4)));
        assertThat("a PV reading that does not change at night is not stale by default",
                snapshot(ElectricalLimits.unlimited(), null, grid, pv).measurementsStale(), is(false));

        reader.putLastUpdate("Grid_Power", T0.minus(Duration.ofMinutes(6)));
        assertThat(snapshot(ElectricalLimits.unlimited(), null, grid, pv).measurementsStale(), is(true));
        assertThat("zero turns the check off",
                snapshot(ElectricalLimits.unlimited(), Duration.ZERO, grid, pv).measurementsStale(), is(false));
    }

    @Test
    public void aStaleReadingIsNamedWithItsItemRoleAgeAndAllowedAge() {
        EnergyProvider patientGrid = grid.withMaxReadingAge(Duration.ofHours(1));
        Instant last = T0.minus(Duration.ofMinutes(66));
        reader.putWatts("Grid_Power", 0).putLastUpdate("Grid_Power", last);

        EnergyContext context = snapshot(ElectricalLimits.unlimited(), null, patientGrid);

        assertThat(context.measurementsStale(), is(true));
        assertThat(context.staleReadings(), hasSize(1));
        StaleReading found = context.staleReadings().getFirst();
        assertThat(found.itemName(), is("Grid_Power"));
        assertThat(found.participantId(), is("grid"));
        assertThat(found.role(), is(StaleReading.Role.GRID));
        assertThat(found.lastUpdate(), is(last));
        assertThat(found.allowedAge(), is(Duration.ofHours(1)));
        assertThat(found.neverUpdated(), is(false));
        assertThat(found.noValue(), is(false));
    }

    @Test
    public void aReadingThatNeverReceivedAStateIsNamedAsNeverUpdated() {
        reader.put("Grid_Power", UnDefType.NULL);

        EnergyContext context = snapshot(ElectricalLimits.unlimited(), null, grid);

        assertThat(context.measurementsStale(), is(true));
        StaleReading found = context.staleReadings().getFirst();
        assertThat(found.itemName(), is("Grid_Power"));
        assertThat(found.neverUpdated(), is(true));
        assertThat(found.noValue(), is(true));
    }

    @Test
    public void aLateOrMissingProductionOrBatteryReadingIsLeftOutAndReportedWithoutFreezingTheSite() {
        EnergyProvider pv = EnergyProvider.of("pv", "PV_Power", ProviderRole.PV)
                .withMaxReadingAge(Duration.ofMinutes(5));
        EnergyProvider battery = EnergyProvider.of("battery", "Battery_Power", ProviderRole.BATTERY);
        EnergyProvider generator = EnergyProvider.of("genset", "Genset_Power", ProviderRole.GENERATOR);
        Instant last = T0.minus(Duration.ofMinutes(7));
        reader.putWatts("Grid_Power", -1500).putLastUpdate("Grid_Power", T0).putWatts("PV_Power", 4000)
                .putLastUpdate("PV_Power", last).put("Battery_Power", UnDefType.UNDEF).putWatts("Genset_Power", 500)
                .putWatts("EV_Power", 1000);

        EnergyContext context = snapshot(PHASES, null, grid, pv, battery, generator, ev);

        assertThat(context.measurementsStale(), is(false));
        assertThat(context.staleReadings(), is(empty()));
        assertThat(context.pvPower(), is(nullValue()));
        assertThat(context.batteryPower(), is(nullValue()));
        assertThat(Objects.requireNonNull(context.participants().get("pv")).hasMeasurement(), is(false));
        assertThat(Objects.requireNonNull(context.participants().get("battery")).hasMeasurement(), is(false));
        assertThat("the site load rests on the grid reading and what is still current", context.uncontrolledLoadWatts(),
                is(1000.0));
        assertThat(context.surplusWatts().getAsDouble(), is(0.0));
        assertThat(factory.readingGaps().get("pv"),
                allOf(containsString("PV_Power"), containsString(last.toString()), containsString("5 min")));
        assertThat(factory.readingGaps().get("battery"),
                allOf(containsString("Battery_Power"), containsString("no usable value")));
    }

    @Test
    public void withOneOfTwoPvReadingsLeftOutNoPvFigureIsFiled() {
        EnergyProvider roof = EnergyProvider.of("roof", "Roof_Power", ProviderRole.PV)
                .withMaxReadingAge(Duration.ofMinutes(5));
        EnergyProvider carport = EnergyProvider.of("carport", "Carport_Power", ProviderRole.PV)
                .withMaxReadingAge(Duration.ofMinutes(5));
        reader.putWatts("Grid_Power", 1000).putLastUpdate("Grid_Power", T0).putWatts("Roof_Power", 3000)
                .putLastUpdate("Roof_Power", T0).putWatts("Carport_Power", 1500)
                .putLastUpdate("Carport_Power", T0.minus(Duration.ofMinutes(7)));

        EnergyContext partly = snapshot(ElectricalLimits.unlimited(), null, grid, roof, carport);
        assertThat(partly.pvPower(), is(nullValue()));
        assertThat(partly.measurementsStale(), is(false));

        reader.putLastUpdate("Carport_Power", T0);
        EnergyContext whole = snapshot(ElectricalLimits.unlimited(), null, grid, roof, carport);
        assertThat(Objects.requireNonNull(whole.pvPower()).doubleValue(), is(4500.0));
    }

    private EnergyContext withLateBattery(BatteryDischarge discharge) {
        EnergyProvider battery = EnergyProvider.of("battery", "Battery_Power", ProviderRole.BATTERY)
                .withMaxReadingAge(Duration.ofMinutes(5));
        reader.putWatts("Grid_Power", 2000).putLastUpdate("Grid_Power", T0).putWatts("Battery_Power", -1500)
                .putLastUpdate("Battery_Power", T0.minus(Duration.ofMinutes(7)));
        return factory.createSnapshot(List.of(grid, battery), EnergyLevel.NORMAL,
                new EnergyContextFactory.SnapshotRequest(ElectricalLimits.unlimited(), Set.of(), null, discharge,
                        Map.of(), null, 230));
    }

    @Test
    public void aLateBatteryReadingIsLeftOutWhenItsDischargeDoesNotCountAgainstTheSurplus() {
        EnergyContext context = withLateBattery(BatteryDischarge.IGNORE);

        assertThat(context.measurementsStale(), is(false));
        assertThat(context.staleReadings(), is(empty()));
        assertThat(context.batteryPower(), is(nullValue()));
        assertThat(context.surplusWatts().getAsDouble(), is(2000.0));
        assertThat(context.surplusWattsFor(1).getAsDouble(), is(2000.0));
    }

    @Test
    public void aLateBatteryReadingPutsTheSiteInItsSafeStateWhenItsDischargeCountsAgainstTheSurplus() {
        for (BatteryDischarge discharge : List.of(BatteryDischarge.SUBTRACT, BatteryDischarge.PRIORITY)) {
            EnergyContext context = withLateBattery(discharge);

            assertThat(discharge.key(), context.measurementsStale(), is(true));
            assertThat(discharge.key(), context.staleReadings().stream().map(StaleReading::itemName).toList(),
                    contains("Battery_Power"));
            assertThat(discharge.key(), factory.readingGaps().get("battery"), is(nullValue()));
        }
    }

    @Test
    public void everyStaleInputIsListedIncludingPhaseReadings() {
        reader.putWatts("Grid_Power", -4000).putWatts("Grid_L1", -1000).putWatts("Grid_L2", -1000)
                .putWatts("Grid_L3", -1000).putWatts("EV_Power", 0).putLastUpdate("Grid_Power", T0)
                .putLastUpdate("Grid_L1", T0).putLastUpdate("Grid_L2", T0.minus(Duration.ofMinutes(20)))
                .putLastUpdate("Grid_L3", T0.minus(Duration.ofMinutes(30)));

        EnergyContext context = snapshot(PHASES, null, phasedGrid, ev);

        assertThat(context.staleReadings().stream().map(StaleReading::itemName).toList(),
                containsInAnyOrder("Grid_L2", "Grid_L3"));
        StaleReading phase2 = context.staleReadings().stream().filter(reading -> reading.itemName().equals("Grid_L2"))
                .findFirst().orElseThrow();
        assertThat(phase2.role(), is(StaleReading.Role.GRID_PHASE));
        assertThat(phase2.phase(), is(2));
        assertThat(phase2.allowedAge(), is(EnergyEngineConfiguration.DEFAULT_SAFETY_STALE_AFTER));
    }

    @Test
    public void aCurrentReadingUsesItsOwnAllowedAge() {
        reader.putWatts("Grid_Power", -1000).putWatts("EV_Power", 0).put("Amps_L1", new DecimalType(3))
                .putLastUpdate("Grid_Power", T0).putLastUpdate("Amps_L1", T0.minus(Duration.ofSeconds(90)));
        EnergyContextFactory.SnapshotRequest request = new EnergyContextFactory.SnapshotRequest(
                ElectricalLimits.ofWatts(30000).withPhaseWatts(1, 5750), Set.of(), null, BatteryDischarge.IGNORE,
                Map.of(1, "Amps_L1"), Duration.ofSeconds(60), 230);

        EnergyContext context = factory.createSnapshot(List.of(grid, ev), EnergyLevel.NORMAL, request);

        StaleReading found = context.staleReadings().getFirst();
        assertThat(found.itemName(), is("Amps_L1"));
        assertThat(found.role(), is(StaleReading.Role.PHASE_CURRENT));
        assertThat(found.allowedAge(), is(Duration.ofSeconds(60)));
    }

    @Test
    public void nothingIsListedWhenEveryReadingIsCurrent() {
        reader.putWatts("Grid_Power", 0).putWatts("EV_Power", 0).putLastUpdate("Grid_Power", T0);

        assertThat(snapshot(ElectricalLimits.unlimited(), null, grid, ev).staleReadings(), is(empty()));
    }

    private EnergyProvider batteryWithCharge() {
        return EnergyProvider.controllable("battery", "Battery_Power", ProviderRole.BATTERY, "Battery_Setpoint", -5000,
                5000, "Battery_SoC");
    }

    @Test
    public void aBatterysStateOfChargeIsReadInPercent() {
        reader.putWatts("Grid_Power", 0).putWatts("Battery_Power", 0).put("Battery_SoC",
                new QuantityType<>(42.5, Units.PERCENT));

        EnergyContext context = snapshot(ElectricalLimits.unlimited(), null, grid, batteryWithCharge());

        assertThat(context.participant("battery").orElseThrow().stateOfCharge(), is(42.5));
    }

    @Test
    public void aPlainNumberStateOfChargeIsReadAsPercent() {
        reader.putWatts("Grid_Power", 0).putWatts("Battery_Power", 0).put("Battery_SoC", new DecimalType(80));

        EnergyContext context = snapshot(ElectricalLimits.unlimited(), null, grid, batteryWithCharge());

        assertThat(context.participant("battery").orElseThrow().stateOfCharge(), is(80.0));
    }

    @Test
    public void anUnreadableOrImpossibleStateOfChargeIsNoReading() {
        reader.putWatts("Grid_Power", 0).putWatts("Battery_Power", 0).put("Battery_SoC", UnDefType.UNDEF);
        assertThat(snapshot(ElectricalLimits.unlimited(), null, grid, batteryWithCharge()).participant("battery")
                .orElseThrow().stateOfCharge(), is(nullValue()));

        reader.put("Battery_SoC", new DecimalType(250));
        assertThat(snapshot(ElectricalLimits.unlimited(), null, grid, batteryWithCharge()).participant("battery")
                .orElseThrow().stateOfCharge(), is(nullValue()));
    }

    @Test
    public void theReserveItemIsReadWhenTheRequestNamesOne() {
        reader.putWatts("Grid_Power", 0).put("Backup_Reserve", new QuantityType<>(35, Units.PERCENT));
        EnergyContextFactory.SnapshotRequest request = new EnergyContextFactory.SnapshotRequest(
                ElectricalLimits.unlimited(), Set.of(), null, BatteryDischarge.IGNORE, "Backup_Reserve");

        assertThat(factory.createSnapshot(List.of(grid), EnergyLevel.NORMAL, request).batteryReservePercent(),
                is(35.0));
        assertThat(snapshot(ElectricalLimits.unlimited(), null, grid).batteryReservePercent(), is(nullValue()));
    }

    @Test
    public void aReserveItemWithoutAReadingIsReportedOnTheBattery() {
        reader.putWatts("Grid_Power", 0).putWatts("Battery_Power", 0);
        EnergyContextFactory.SnapshotRequest request = new EnergyContextFactory.SnapshotRequest(
                ElectricalLimits.unlimited(), Set.of(), null, BatteryDischarge.IGNORE, "Missing_Reserve");

        assertThat(factory.createSnapshot(List.of(grid, batteryWithCharge()), EnergyLevel.NORMAL, request)
                .batteryReservePercent(), is(nullValue()));
        assertThat(factory.readingGaps().get("battery"), containsString("Missing_Reserve"));
    }
}
