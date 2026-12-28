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
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import javax.measure.quantity.ElectricCurrent;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.openhab.core.energy.ElectricalLimits;
import org.openhab.core.energy.EnergyConsumer;
import org.openhab.core.energy.EnergyLevel;
import org.openhab.core.energy.EnergyProvider;
import org.openhab.core.energy.ProviderRole;
import org.openhab.core.energy.engine.BatteryDischarge;
import org.openhab.core.energy.engine.EnergyContext;
import org.openhab.core.library.types.DecimalType;
import org.openhab.core.library.types.QuantityType;
import org.openhab.core.library.unit.Units;
import org.openhab.core.types.UnDefType;

/**
 * Per-phase current readings: how they become a phase load, when they go stale, and how the configuration declares
 * them.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class PhaseCurrentTest {

    private static final ElectricalLimits LIMITS = ElectricalLimits.ofAmperesPerPhase(25, 230, 3);
    private static final Map<Integer, String> ITEMS = Map.of(1, "Amps_L1", 2, "Amps_L2", 3, "Amps_L3");

    private final MutableClock clock = new MutableClock(T0);
    private final MapItemStateReader reader = new MapItemStateReader();
    private final EnergyContextFactory factory = new EnergyContextFactory(reader, clock);
    private final EnergyProvider grid = EnergyProvider.of("grid", "Grid_Power", ProviderRole.GRID);
    private final List<String> rejected = new ArrayList<>();

    private static QuantityType<ElectricCurrent> amperes(double value) {
        return new QuantityType<>(value, Units.AMPERE);
    }

    private EnergyContext snapshot(Duration phaseCurrentAge,
            org.openhab.core.energy.EnergyParticipant... participants) {
        return factory.createSnapshot(List.of(participants), EnergyLevel.NORMAL,
                new EnergyContextFactory.SnapshotRequest(LIMITS, Set.of(), null, BatteryDischarge.IGNORE, ITEMS,
                        phaseCurrentAge, 230));
    }

    private void currents(double l1, double l2, double l3) {
        reader.put("Amps_L1", amperes(l1)).put("Amps_L2", amperes(l2)).put("Amps_L3", amperes(l3));
    }

    @Test
    public void aCurrentIsTheLoadOfItsPhaseAtTheNominalVoltage() {
        reader.putWatts("Grid_Power", -9000);
        currents(10, 20, 5);

        EnergyContext context = snapshot(Duration.ofSeconds(30), grid);

        assertThat(context.uncontrolledPhaseWatts(1), is(2300.0));
        assertThat(context.uncontrolledPhaseWatts(2), is(4600.0));
        assertThat(context.uncontrolledPhaseWatts(3), is(1150.0));
        assertThat(context.measuredPhases(), is(Set.of(1, 2, 3)));
        assertThat(context.measurementsStale(), is(false));
    }

    @Test
    public void aPlainNumberIsReadAsAmperesAndAnExportCountsAsNoDraw() {
        reader.putWatts("Grid_Power", -1000).put("Amps_L1", new DecimalType(8)).put("Amps_L2", new DecimalType(-12))
                .put("Amps_L3", new DecimalType(0));

        EnergyContext context = snapshot(Duration.ofSeconds(30), grid);

        assertThat(context.uncontrolledPhaseWatts(1), is(1840.0));
        assertThat(context.uncontrolledPhaseWatts(2), is(0.0));
    }

    @Test
    public void aSteeredConsumersShareIsTakenOffTheCurrentLikeItIsOffAPowerReading() {
        EnergyConsumer ev = wallbox("ev", 1, 6, 32).withPhases(Set.of(1, 2, 3)).withMeasurement("EV_Power");
        reader.putWatts("Grid_Power", -9000).putWatts("EV_Power", 6900);
        currents(15, 15, 15);

        EnergyContext context = snapshot(Duration.ofSeconds(30), grid, ev);

        // 15 A is 3450 W on a phase, of which 2300 W is the car
        assertThat(context.uncontrolledPhaseWatts(1), is(1150.0));
    }

    @Test
    public void theLargerOfTheCurrentAndThePowerReadingOfAPhaseIsTheLoad() {
        EnergyProvider phased = grid.withPhaseItems(Map.of(1, "Grid_L1", 2, "Grid_L2", 3, "Grid_L3"));
        reader.putWatts("Grid_Power", -9000).putWatts("Grid_L1", -4000).putWatts("Grid_L2", -1000).putWatts("Grid_L3",
                -1000);
        currents(10, 10, 10);

        EnergyContext context = snapshot(Duration.ofSeconds(30), phased);

        assertThat(context.uncontrolledPhaseWatts(1), is(4000.0));
        assertThat(context.uncontrolledPhaseWatts(2), is(2300.0));
    }

    @Test
    public void anExportShownByTheSignedReadingIsNotCountedAsLoadByTheCurrent() {
        EnergyProvider phased = grid.withPhaseItems(Map.of(1, "Grid_L1", 2, "Grid_L2", 3, "Grid_L3"));
        reader.putWatts("Grid_Power", 5000).putWatts("Grid_L1", 6000).putWatts("Grid_L2", -500).putWatts("Grid_L3",
                -500);
        currents(26, 2, 2);

        EnergyContext context = snapshot(Duration.ofSeconds(30), phased);

        assertThat(context.uncontrolledPhaseWatts(1), is(0.0));
        assertThat(context.uncontrolledPhaseWatts(2), is(500.0));
        assertThat(context.measuredPhases(), is(Set.of(1, 2, 3)));
    }

    @Test
    public void aCurrentThatDoesNotFitTheExportOfTheSignedReadingCountsAsLoad() {
        EnergyProvider phased = grid.withPhaseItems(Map.of(1, "Grid_L1", 2, "Grid_L2", 3, "Grid_L3"));
        // the signed readings may be minutes old while the currents are seconds old
        reader.putWatts("Grid_Power", 2205).putWatts("Grid_L1", 200).putWatts("Grid_L2", 5).putWatts("Grid_L3", 2000);
        currents(45, 1, 11);

        EnergyContext context = snapshot(Duration.ofSeconds(30), phased);

        assertThat(context.uncontrolledPhaseWatts(1), is(10350.0));
        // within what a poor power factor and a small offset explain
        assertThat(context.uncontrolledPhaseWatts(2), is(0.0));
        assertThat(context.uncontrolledPhaseWatts(3), is(0.0));
    }

    @Test
    public void aCurrentThatHoldsASteadyValueIsFreshForAsLongAsItKeepsBeingUpdated() {
        reader.putWatts("Grid_Power", -3000).putLastUpdate("Grid_Power", T0);
        currents(10, 10, 10);
        // the same 10 A for an hour: updated a second ago, last changed long before
        reader.putLastUpdate("Amps_L1", T0.minusSeconds(1)).putLastUpdate("Amps_L2", T0.minusSeconds(1))
                .putLastUpdate("Amps_L3", T0.minusSeconds(1));
        reader.putLastChange("Amps_L1", T0.minusSeconds(3600));
        reader.putLastChange("Amps_L2", T0.minusSeconds(3600));
        reader.putLastChange("Amps_L3", T0.minusSeconds(3600));

        assertThat(snapshot(Duration.ofSeconds(30), grid).measurementsStale(), is(false));
    }

    @Test
    public void aCurrentOlderThanItsAgeSendsTheSiteToItsSafeState() {
        reader.putWatts("Grid_Power", -3000).putLastUpdate("Grid_Power", T0);
        currents(10, 10, 10);
        reader.putLastUpdate("Amps_L1", T0.minusSeconds(31)).putLastUpdate("Amps_L2", T0).putLastUpdate("Amps_L3", T0);

        assertThat(snapshot(Duration.ofSeconds(30), grid).measurementsStale(), is(true));
        assertThat(snapshot(Duration.ofSeconds(60), grid).measurementsStale(), is(false));
        assertThat(snapshot(Duration.ZERO, grid).measurementsStale(), is(false));
    }

    @Test
    public void aCurrentThatCannotBeReadSendsTheSiteToItsSafeState() {
        reader.putWatts("Grid_Power", -3000);
        currents(10, 10, 10);
        reader.put("Amps_L2", UnDefType.UNDEF);

        assertThat(snapshot(Duration.ofSeconds(30), grid).measurementsStale(), is(true));
    }

    @Test
    public void withoutAPowerReadingTheCurrentAloneMakesThePhaseMeasured() {
        reader.putWatts("Grid_Power", -3000);

        assertThat(snapshot(Duration.ofSeconds(30), grid).measuredPhases(), is(empty()));
        currents(1, 1, 1);
        assertThat(snapshot(Duration.ofSeconds(30), grid).measuredPhases(), is(Set.of(1, 2, 3)));
    }

    @Test
    public void theConfigurationDeclaresTheCurrentItemsTheLimitAndTheAge() {
        EnergyEngineConfiguration config = EnergyEngineConfiguration
                .fromProperties(Map.of("phaseCurrentItems", "1:Amps_L1, 2:Amps_L2,3:Amps_L3", "phaseCurrentLimit", 53,
                        "phaseCurrentStaleAfter", 20, "phaseBudgets", "3:5000"), rejected::add);

        assertThat(config.phaseCurrentItems(), is(ITEMS));
        assertThat(config.phaseCurrentStaleAfter(), is(Duration.ofSeconds(20)));
        assertThat(config.limits().phaseBudgetWatts(1).orElseThrow(), is(53 * 230.0));
        assertThat(config.limits().phaseBudgetWatts(2).orElseThrow(), is(53 * 230.0));
        // an explicit budget of a phase wins over the converted limit
        assertThat(config.limits().phaseBudgetWatts(3).orElseThrow(), is(5000.0));
        assertThat(rejected, is(empty()));
    }

    @Test
    public void aCurrentLimitWithoutItemsBudgetsAllThreePhasesAndTheAgeDefaultsToThirtySeconds() {
        EnergyEngineConfiguration config = EnergyEngineConfiguration.fromProperties(Map.of("phaseCurrentLimit", 25));

        assertThat(config.limits().phaseBudgets().keySet(), is(Set.of(1, 2, 3)));
        assertThat(config.phaseCurrentStaleAfter(), is(Duration.ofSeconds(30)));
        assertThat(EnergyEngineConfiguration.fromProperties(Map.of()).limits().isUnlimited(), is(true));
    }

    @Test
    public void aMalformedCurrentItemIsReportedAndTheOthersStillApply() {
        EnergyEngineConfiguration config = EnergyEngineConfiguration.fromProperties(
                Map.of("phaseCurrentItems", "1:Amps_L1,two:Amps_L2,4:Amps_L4,3:,2:Amps_L2"), rejected::add);

        assertThat(config.phaseCurrentItems(), is(Map.of(1, "Amps_L1", 2, "Amps_L2")));
        assertThat(rejected, hasSize(3));
    }
}
