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
package org.openhab.core.energy.battery.internal;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;
import static org.mockito.Mockito.mock;
import static org.openhab.core.energy.engine.internal.EngineTestFixtures.*;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ScheduledExecutorService;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.openhab.core.energy.ControlAction;
import org.openhab.core.energy.EnergyProvider;
import org.openhab.core.energy.ProviderRole;
import org.openhab.core.energy.engine.Decision;
import org.openhab.core.energy.engine.internal.EnergyEngine;
import org.openhab.core.energy.engine.support.BatterySettings;
import org.openhab.core.energy.window.SlotSeries;
import org.openhab.core.library.types.DecimalType;
import org.openhab.core.library.types.QuantityType;
import org.openhab.core.library.unit.Units;

/**
 * A battery steered through a whole engine cycle: the site's budget still bounds what it is told to charge.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class BatteryEngineCycleTest {

    private final MutableClock clock = new MutableClock(T0);
    private final MapItemStateReader reader = new MapItemStateReader();
    private final RecordingSink sink = new RecordingSink();
    private final ScheduledExecutorService scheduler = mock(ScheduledExecutorService.class);

    private final EnergyProvider grid = EnergyProvider.of("grid", "Grid_Power", ProviderRole.GRID);
    private final EnergyProvider battery = EnergyProvider.controllable("battery", "Battery_Power", ProviderRole.BATTERY,
            "Battery_Setpoint", -5000, 5000, "Battery_SoC");

    private List<Decision> cycle(Map<String, Object> configuration, double gridWatts) {
        reader.putWatts("Grid_Power", gridWatts).putWatts("Battery_Power", 0).put("Battery_SoC", new DecimalType(20))
                .put("Battery_Setpoint", new QuantityType<>(0, Units.WATT));
        EnergyEngine engine = EnergyEngine.create(scheduler, clock, reader, withRecordingSink(configuration));
        engine.setParticipantSnapshotSource(new FixedParticipants(grid, battery));
        engine.addActuationSink(sink);
        BatteryAlgorithm algorithm = new BatteryAlgorithm(
                BatterySettings.fromProperties(Map.of("batteryStrategy", "price-aware", "batteryCapacity", "10")));
        double[] values = new double[24];
        Arrays.fill(values, 0.2);
        values[0] = 0.05;
        Arrays.fill(values, 6, 12, 0.4);
        algorithm.setSeriesSources(() -> Optional.of(SlotSeries.hourly(T0, values)), Optional::empty);
        algorithm.setLearning(BatteryTestFixtures.flatHouseLoad(4000), java.time.ZoneOffset.UTC);
        engine.registerAlgorithm(algorithm);
        engine.runCycleNow();
        return sink.dispatched();
    }

    @Test
    public void gridChargingIsTrimmedToTheHeadroomOfTheSiteBudget() {
        // 4 kW of house load against a 6 kW budget less the 500 W margin leaves 1.5 kW of the 5 kW the price plane
        // asked for
        List<Decision> sent = cycle(Map.of("shadow", false, "budget", 6000), -4000);

        assertThat(sent, hasSize(1));
        assertThat(sent.get(0).action(), is(ControlAction.watts(1500)));
    }

    @Test
    public void withoutABudgetTheBatteryChargesAtItsLargestPower() {
        List<Decision> sent = cycle(Map.of("shadow", false), -4000);

        assertThat(sent.get(0).action(), is(ControlAction.watts(5000)));
    }

    @Test
    public void inShadowModeTheDecisionIsMadeAndNothingIsSent() {
        assertThat(cycle(Map.of("shadow", true), -4000), is(empty()));
    }
}
