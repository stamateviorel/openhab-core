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
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ScheduledExecutorService;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.junit.jupiter.api.Test;
import org.openhab.core.energy.EnergyProvider;
import org.openhab.core.energy.ProviderRole;
import org.openhab.core.energy.events.dto.EnergyCycleDTO;
import org.openhab.core.energy.events.dto.SolarForecastDTO;
import org.openhab.core.energy.forecast.ForecastRole;
import org.openhab.core.energy.forecast.ForecastSeries;
import org.openhab.core.energy.forecast.internal.SolarForecastCorrector;
import org.openhab.core.energy.window.SlotSeries;
import org.openhab.core.library.unit.Units;

/**
 * The engine shows the solar forecast correction what the panels produce once per cycle, and reports how the forecast
 * stands in its status.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class SolarForecastCycleTest {

    private final MutableClock clock = new MutableClock(T0);
    private final MapItemStateReader reader = new MapItemStateReader();
    private final ScheduledExecutorService scheduler = mock(ScheduledExecutorService.class);

    private final EnergyProvider grid = EnergyProvider.of("grid", "Grid_Power", ProviderRole.GRID);
    private final EnergyProvider pv = EnergyProvider.of("pv", "PV_Power", ProviderRole.PV)
            .withMaxReadingAge(Duration.ofMinutes(5));

    private EnergyEngine engine(@Nullable ForecastSeries forecast) {
        EnergyEngine engine = new EnergyEngine(scheduler, clock, reader, Map.of());
        engine.setParticipantSnapshotSource(new FixedParticipants(grid, pv));
        SolarForecastCorrector corrector = new SolarForecastCorrector();
        corrector.setSources(() -> Optional.ofNullable(forecast), () -> ZoneOffset.UTC);
        engine.setSolarForecastCorrector(corrector);
        return engine;
    }

    private static ForecastSeries flatForecast(double watts) {
        Instant midnight = T0.truncatedTo(ChronoUnit.DAYS);
        double[] values = new double[24];
        Arrays.fill(values, watts);
        return ForecastSeries.of(ForecastRole.SOLAR_PRODUCTION, "test", Units.WATT, midnight,
                SlotSeries.hourly(midnight, values));
    }

    private @Nullable SolarForecastDTO runFor(EnergyEngine engine, Duration span, @Nullable Instant pvUpdatedAt) {
        Instant end = clock.instant().plus(span);
        while (!clock.instant().isAfter(end)) {
            reader.putWatts("Grid_Power", 0).putWatts("PV_Power", 2000).putLastUpdate("Grid_Power", clock.instant())
                    .putLastUpdate("PV_Power", pvUpdatedAt == null ? clock.instant() : pvUpdatedAt);
            engine.runCycleNow();
            clock.advance(Duration.ofMinutes(1));
        }
        EnergyCycleDTO cycle = engine.getLastCycle().summary();
        return cycle == null ? null : cycle.solarForecast;
    }

    @Test
    public void theStatusShowsTodaysProductionAgainstItsForecast() {
        SolarForecastDTO summary = Objects
                .requireNonNull(runFor(engine(flatForecast(4000)), Duration.ofHours(1), null));

        assertThat(summary.todayActualKwh, is(closeTo(2, 0.01)));
        assertThat(summary.todayForecastKwh, is(closeTo(96, 0.01)));
        assertThat(summary.factor, is(lessThan(1.0)));
    }

    @Test
    public void withoutASolarForecastTheStatusCarriesNone() {
        assertThat(runFor(engine(null), Duration.ofMinutes(5), null), is(nullValue()));
    }

    @Test
    public void aStaleSolarReadingIsNotCountedAsProduction() {
        SolarForecastDTO summary = Objects.requireNonNull(
                runFor(engine(flatForecast(4000)), Duration.ofMinutes(30), T0.minus(Duration.ofHours(1))));

        assertThat(summary.todayActualKwh, is(0.0));
    }
}
