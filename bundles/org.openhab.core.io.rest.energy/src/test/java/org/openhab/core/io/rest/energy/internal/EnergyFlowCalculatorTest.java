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

import java.util.List;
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
import org.openhab.core.library.types.HSBType;
import org.openhab.core.library.types.OnOffType;
import org.openhab.core.library.types.PercentType;
import org.openhab.core.library.types.QuantityType;
import org.openhab.core.types.State;
import org.openhab.core.types.UnDefType;

/**
 * Tests how Item states become signed watts and totals.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class EnergyFlowCalculatorTest {

    private static final EnergyProvider GRID = provider("grid", ProviderRole.GRID);
    private static final EnergyProvider PV = provider("pv", ProviderRole.PV);
    private static final EnergyProvider BATTERY = new EnergyProvider("battery", "battery", ProviderRole.BATTERY, "soc",
            false);

    private static EnergyProvider provider(String id, ProviderRole role) {
        return new EnergyProvider(id, id, role, null, false);
    }

    private static EnergyProvider inverted(EnergyProvider provider) {
        return new EnergyProvider(provider.id(), provider.itemName(), provider.role(), provider.socItemName(), true);
    }

    private static EnergyConsumer consumer(String id, @Nullable String measureItemName) {
        return new EnergyConsumer(id, id + "_Switch", new SimpleProfile(), measureItemName);
    }

    private static State power(String state) {
        return new QuantityType<>(state);
    }

    private static EnergyFlowsDTO compute(Map<String, State> states, EnergyParticipant... participants) {
        return new EnergyFlowCalculator(states::get).compute(List.of(participants), false);
    }

    private static EnergyParticipantFlowDTO gridAt(State state) {
        return compute(Map.of("grid", state), GRID).participants().getFirst();
    }

    @Test
    public void theHouseTakesWhatIsProducedAndImportedAndNotStored() {
        EnergyFlowsDTO flows = compute(
                Map.of("grid", power("-2000 W"), "pv", power("5000 W"), "battery", power("1000 W")), GRID, PV, BATTERY);

        assertThat(flows.grid(), is(-2000.0));
        assertThat(flows.pv(), is(5000.0));
        assertThat(flows.battery(), is(1000.0));
        assertThat(flows.production(), is(nullValue()));
        assertThat(flows.house(), is(6000.0));
    }

    @Test
    public void anExportAndADischargeCountTheOtherWay() {
        EnergyFlowsDTO flows = compute(Map.of("grid", power("500 W"), "battery", power("-1500 W")), GRID, BATTERY);

        assertThat(flows.pv(), is(nullValue()));
        assertThat(flows.house(), is(1000.0));
    }

    @Test
    public void otherProducersAreOneTotalAndPartOfTheHouse() {
        EnergyFlowsDTO flows = compute(
                Map.of("grid", power("-500 W"), "pv", power("1000 W"), "wind", power("300 W"), "chp", power("2 kW"),
                        "water", power("100 W")),
                GRID, PV, provider("wind", ProviderRole.WIND), provider("chp", ProviderRole.GENERATOR),
                provider("water", ProviderRole.PRODUCER));

        assertThat(flows.pv(), is(1000.0));
        assertThat(flows.production(), is(2400.0));
        assertThat(flows.house(), is(3900.0));
    }

    @Test
    public void severalProvidersOfOneRoleAreAddedUpOnlyWhenAllAreKnown() {
        EnergyProvider roof = provider("roof", ProviderRole.PV);
        assertThat(compute(Map.of("pv", power("100 W"), "roof", power("250 W")), PV, roof).pv(), is(350.0));
        assertThat(compute(Map.of("pv", power("100 W")), PV, roof).pv(), is(nullValue()));
    }

    @Test
    public void anInvertedReadingIsTurnedRoundOnceForTheParticipantAndTheTotals() {
        EnergyFlowsDTO flows = compute(Map.of("grid", power("3 kW"), "pv", power("-1 kW"), "battery", power("500 W")),
                inverted(GRID), inverted(PV), inverted(BATTERY));

        assertThat(flows.participants().stream().map(EnergyParticipantFlowDTO::watts).toList(),
                contains(-3000.0, 1000.0, -500.0));
        assertThat(flows.grid(), is(-3000.0));
        assertThat(flows.pv(), is(1000.0));
        assertThat(flows.battery(), is(-500.0));
        assertThat(flows.house(), is(4500.0));
        assertThat(String.valueOf(compute(Map.of("grid", power("0 W")), inverted(GRID)).grid()), is("0.0"));
    }

    @Test
    public void aPowerIsReadInAnyUnitAndAPlainNumberIsWatts() {
        assertThat(gridAt(power("1.5 kW")).watts(), is(1500.0));
        assertThat(gridAt(power("2 MW")).watts(), is(2000000.0));
        assertThat(gridAt(new DecimalType(250)).watts(), is(250.0));
    }

    @Test
    public void whatIsNotAPowerIsStale() {
        for (State state : List.of(UnDefType.NULL, UnDefType.UNDEF, power("16 A"), OnOffType.ON,
                new DecimalType("1e400"), new PercentType(50), HSBType.RED)) {
            EnergyParticipantFlowDTO flow = gridAt(state);
            assertThat(state.toString(), flow.stale(), is(true));
            assertThat(state.toString(), flow.watts(), is(nullValue()));
        }
        assertThat(compute(Map.of(), GRID).participants().getFirst().stale(), is(true));
    }

    @Test
    public void theHouseIsNotKnownWhenAnyProviderIsStaleOrThereIsNoGrid() {
        Map<String, State> states = Map.of("grid", power("-800 W"), "pv", power("100 W"));
        for (EnergyProvider stale : List.of(BATTERY, provider("roof", ProviderRole.PV),
                provider("wind", ProviderRole.WIND), provider("main", ProviderRole.GRID))) {
            assertThat(stale.id(), compute(states, GRID, PV, stale).house(), is(nullValue()));
        }
        assertThat(compute(states, GRID, PV, BATTERY).grid(), is(-800.0));
        assertThat(compute(states, PV).house(), is(nullValue()));
        assertThat(compute(states, GRID, consumer("boiler", "Missing")).house(), is(800.0));
    }

    @Test
    public void aSumThatIsTooLargeForANumberIsNotKnown() {
        State huge = new DecimalType("1e308");
        EnergyFlowsDTO solar = compute(Map.of("grid", power("0 W"), "pv", huge, "roof", huge), GRID, PV,
                provider("roof", ProviderRole.PV));
        assertThat(solar.pv(), is(nullValue()));
        assertThat(solar.house(), is(nullValue()));

        EnergyFlowsDTO balance = compute(Map.of("grid", new DecimalType("-1e308"), "pv", huge), GRID, PV);
        assertThat(balance.pv(), is(1e308));
        assertThat(balance.house(), is(nullValue()));
    }

    @Test
    public void aConsumerIsReadFromItsMeasureItem() {
        EnergyFlowsDTO flows = compute(Map.of("Wallbox_Power", power("7.4 kW"), "boiler_Switch", OnOffType.ON),
                consumer("wallbox", "Wallbox_Power"), consumer("boiler", null), consumer("pump", "Missing"));

        assertThat(flows.participants(),
                contains(
                        new EnergyParticipantFlowDTO("wallbox", "consumer", null, "Wallbox_Power", 7400.0, null, false),
                        new EnergyParticipantFlowDTO("boiler", "consumer", null, null, null, null, false),
                        new EnergyParticipantFlowDTO("pump", "consumer", null, "Missing", null, null, true)));
    }

    @Test
    public void theStateOfChargeIsAPercentageOrAbsent() {
        Map<State, Double> readable = Map.of(new DecimalType(63.5), 63.5, new PercentType(50), 50.0, power("80 %"),
                80.0, power("0 %"), 0.0);
        readable.forEach((state, soc) -> assertThat(batteryAt(state).soc(), is(soc)));
        for (State state : List.of(UnDefType.UNDEF, new DecimalType(140), new DecimalType(-1), power("5 kWh"))) {
            assertThat(state.toString(), batteryAt(state).soc(), is(nullValue()));
            assertThat(state.toString(), batteryAt(state).stale(), is(false));
        }
    }

    private static EnergyParticipantFlowDTO batteryAt(State soc) {
        return compute(Map.of("battery", power("0 W"), "soc", soc), BATTERY).participants().getFirst();
    }
}
