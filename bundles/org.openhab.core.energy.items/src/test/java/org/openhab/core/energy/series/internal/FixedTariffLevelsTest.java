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
package org.openhab.core.energy.series.internal;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;
import static org.mockito.Mockito.*;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.OptionalDouble;
import java.util.Set;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.openhab.core.energy.EnergyLevel;
import org.openhab.core.energy.engine.internal.EnergyConfigStatus;
import org.openhab.core.energy.forecast.internal.ForecastRegistryImpl;
import org.openhab.core.energy.level.internal.EnergyLevelPlane;
import org.openhab.core.energy.level.internal.EnergyPlanCoordinator;
import org.openhab.core.energy.objective.internal.CostObjective;
import org.openhab.core.energy.objective.internal.ObjectivePlane;
import org.openhab.core.energy.price.internal.EnergyPriceRegistryImpl;
import org.openhab.core.energy.window.SlotSeries;
import org.openhab.core.i18n.TimeZoneProvider;
import org.openhab.core.library.types.DecimalType;
import org.openhab.core.persistence.HistoricItem;
import org.openhab.core.persistence.PersistenceServiceRegistry;
import org.openhab.core.persistence.QueryablePersistenceService;

/**
 * From the price configuration of a site to the energy level in force, through the real price, objective and level
 * planes.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class FixedTariffLevelsTest {

    private static final ZoneId ZONE = ZoneId.of("Europe/Brussels");
    private static final Instant NOW = LocalDate.of(2023, 1, 10).atStartOfDay(ZONE).toInstant();
    private static final String ITEM = "Spot_Price";

    private static final Map<String, Object> DAY_AND_NIGHT = Map.of(GridPriceSource.CONFIG_FIXED_PRICE, "0.30",
            GridPriceSource.CONFIG_CURRENCY, "EUR", GridPriceSource.CONFIG_TARIFF_PERIODS,
            List.of("night;;;22:00;07:00;-0.10"));

    private final EnergyPriceRegistryImpl prices = new EnergyPriceRegistryImpl(Map.of());
    private final EnergyLevelPlane levels = new EnergyLevelPlane(Map.of());
    private final EnergyPlanCoordinator coordinator = coordinator();

    @AfterEach
    public void stop() {
        coordinator.deactivate();
    }

    @Test
    public void aFixedDayAndNightTariffLeavesTheLevelAtItsDefaultAllDay() {
        prices.addSource(source(DAY_AND_NIGHT));

        coordinator.derive();

        assertThat(levelsOfTheDay(), is(Set.of(EnergyLevel.NORMAL)));
    }

    @Test
    public void aFixedTariffComposedOfFixedPartsLeavesTheLevelAtItsDefault() {
        prices.modified(Map.of(EnergyPriceRegistryImpl.CONFIG_COMPONENTS, "spot,gridTariff"));
        prices.addSource(source(Map.of(GridPriceSource.CONFIG_FIXED_PRICE, "0.10", GridPriceSource.CONFIG_CURRENCY,
                "EUR", GridPriceSource.CONFIG_ROLE, "spot")));
        prices.addSource(source(gridTariff()));

        coordinator.derive();

        assertThat(levelsOfTheDay(), is(Set.of(EnergyLevel.NORMAL)));
    }

    @Test
    public void aFixedDayAndNightTariffStillRanksTheNightCheaper() {
        prices.addSource(source(DAY_AND_NIGHT));

        coordinator.derive();

        SlotSeries ranking = coordinator.ranking().orElseThrow();
        assertThat(valueAt(ranking, 23), is(closeTo(0.20, 1e-9)));
        assertThat(valueAt(ranking, 12), is(closeTo(0.30, 1e-9)));
    }

    @Test
    public void aPriceItemStillMovesTheLevel() {
        prices.addSource(source(Map.of(GridPriceSource.CONFIG_ITEM, ITEM, GridPriceSource.CONFIG_MARKET_ZONE,
                ZONE.getId(), GridPriceSource.CONFIG_CURRENCY, "EUR", GridPriceSource.CONFIG_ROLE, "consumption")));

        coordinator.derive();

        assertThat(levelsOfTheDay(), hasItems(EnergyLevel.BLOCKED, EnergyLevel.OVERCAPACITY));
    }

    @Test
    public void aPriceItemWithAFixedGridTariffStillMovesTheLevel() {
        prices.modified(Map.of(EnergyPriceRegistryImpl.CONFIG_COMPONENTS, "spot,gridTariff"));
        prices.addSource(source(Map.of(GridPriceSource.CONFIG_ITEM, ITEM, GridPriceSource.CONFIG_MARKET_ZONE,
                ZONE.getId(), GridPriceSource.CONFIG_CURRENCY, "EUR", GridPriceSource.CONFIG_ROLE, "spot")));
        prices.addSource(source(gridTariff()));

        coordinator.derive();

        assertThat(levelsOfTheDay(), hasItems(EnergyLevel.BLOCKED, EnergyLevel.OVERCAPACITY));
    }

    private static Map<String, Object> gridTariff() {
        return Map.of(GridPriceSource.CONFIG_FIXED_PRICE, "0.20", GridPriceSource.CONFIG_CURRENCY, "EUR",
                GridPriceSource.CONFIG_ROLE, "gridTariff", GridPriceSource.CONFIG_TARIFF_PERIODS,
                List.of("night;;;22:00;07:00;-0.10"), GridPriceSource.CONFIG_MARKET_ZONE, ZONE.getId());
    }

    private static double valueAt(SlotSeries series, int hour) {
        return series.valueAt(series.indexAt(NOW.plus(Duration.ofHours(hour))).orElseThrow());
    }

    private Set<EnergyLevel> levelsOfTheDay() {
        List<EnergyLevel> seen = new ArrayList<>();
        for (int quarter = 0; quarter < 96; quarter++) {
            seen.add(levels.levelAt(NOW.plus(Duration.ofMinutes(15 * quarter)), OptionalDouble.empty()));
        }
        return Set.copyOf(seen);
    }

    private EnergyPlanCoordinator coordinator() {
        ObjectivePlane objectives = new ObjectivePlane(Map.of());
        objectives.registerObjective(new CostObjective());
        return new EnergyPlanCoordinator(prices, new ForecastRegistryImpl(Map.of()), objectives, levels,
                new EnergyConfigStatus(), Map.of(EnergyPlanCoordinator.CONFIG_REFRESH_INTERVAL, "0"));
    }

    private static GridPriceSource source(Map<String, Object> properties) {
        QueryablePersistenceService store = mock(QueryablePersistenceService.class);
        List<HistoricItem> day = new ArrayList<>();
        for (int hour = 0; hour < 24; hour++) {
            day.add(entry(NOW.plus(Duration.ofHours(hour)), 0.10 + hour * 0.01));
        }
        when(store.query(any())).thenReturn(day);
        PersistenceServiceRegistry services = mock(PersistenceServiceRegistry.class);
        when(services.getDefault()).thenReturn(store);
        TimeZoneProvider zone = mock(TimeZoneProvider.class);
        when(zone.getTimeZone()).thenReturn(ZONE);
        return new GridPriceSource(new ItemPriceSeriesReader(services), zone, Clock.fixed(NOW, ZoneOffset.UTC),
                properties);
    }

    private static HistoricItem entry(Instant instant, double price) {
        HistoricItem entry = mock(HistoricItem.class);
        when(entry.getInstant()).thenReturn(instant);
        when(entry.getTimestamp()).thenReturn(ZonedDateTime.ofInstant(instant, ZONE));
        when(entry.getState()).thenReturn(new DecimalType(price));
        return entry;
    }
}
