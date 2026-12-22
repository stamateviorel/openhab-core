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
package org.openhab.core.energy.forecast.internal;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Optional;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.openhab.core.energy.forecast.ForecastFixtures;
import org.openhab.core.energy.forecast.ForecastPlaneCondition;
import org.openhab.core.energy.forecast.ForecastRole;
import org.openhab.core.energy.forecast.ForecastSeries;
import org.openhab.core.energy.forecast.ForecastSeriesSource;
import org.openhab.core.library.unit.SIUnits;
import org.openhab.core.library.unit.Units;

/**
 * Tests for {@link DerivedHeatingDemandSource}, read through the registry that hands it its inputs.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class DerivedHeatingDemandSourceTest {

    private static final Instant DAY = ForecastFixtures.DAY_START;

    private final ForecastRegistryImpl registry = new ForecastRegistryImpl(
            Clock.fixed(DAY.plus(Duration.ofHours(6)), ZoneOffset.UTC), Map.of());

    private DerivedHeatingDemandSource derivation(Map<String, Object> configuration) {
        DerivedHeatingDemandSource derivation = new DerivedHeatingDemandSource(configuration);
        registry.addForecastDerivation(derivation);
        return derivation;
    }

    private void declareWeather() {
        registry.addForecastSeriesSource(source("weather", ForecastRole.TEMPERATURE, ForecastFixtures.hourly(
                ForecastRole.TEMPERATURE, "fixture", SIUnits.CELSIUS, DAY.minus(Duration.ofHours(1)), 0, 0, -10, -10)));
        registry.addForecastSeriesSource(source("solarforecast", ForecastRole.SOLAR_PRODUCTION,
                ForecastFixtures.hourly(ForecastRole.SOLAR_PRODUCTION, "fixture", Units.WATT,
                        DAY.minus(Duration.ofHours(1)), 0, 0, 2000, 2000)));
    }

    @Test
    public void aDerivationThatWasGivenNothingAnswersNothing() {
        DerivedHeatingDemandSource unbound = new DerivedHeatingDemandSource(Map.of());

        assertThat(unbound.derive(Map.of()).isPresent(), is(false));
        assertThat(unbound.getConditions(), hasItem(ForecastPlaneCondition.SOURCE_UNAVAILABLE));
    }

    @Test
    public void aDerivedDemandIsReadThroughThePlaneLikeAnyOtherForecast() {
        declareWeather();
        derivation(Map.of("heatLoss", 0.5, "baseTemperature", 17));

        ForecastSeries demand = registry.getSeries(ForecastRole.HEATING_DEMAND).orElseThrow();

        assertThat(demand.unit(), is(Units.KILOWATT_HOUR));
        assertThat(demand.slotAt(0).value(), is(closeTo(8.5, 1e-9)));
        assertThat(demand.slotAt(2).value(), is(closeTo(13.5, 1e-9)));
        assertThat(registry.getAnsweringSourceId(ForecastRole.HEATING_DEMAND),
                is(Optional.of(DerivedHeatingDemandSource.SOURCE_ID)));
    }

    @Test
    public void anUndescribedBuildingProducesNoSeriesAndSaysWhy() {
        declareWeather();
        DerivedHeatingDemandSource derived = derivation(Map.of());

        assertThat(registry.getSeries(ForecastRole.HEATING_DEMAND), is(Optional.empty()));
        assertThat(derived.getConditions(), hasItem(ForecastPlaneCondition.DEMAND_DERIVATION_UNCONFIGURED));
    }

    @Test
    public void changingTheBuildingChangesTheDemand() {
        declareWeather();
        DerivedHeatingDemandSource derived = derivation(Map.of("heatLoss", 0.5, "baseTemperature", 17));

        derived.modified(Map.of("heatLoss", 1.0, "baseTemperature", 17));

        assertThat(registry.getSeries(ForecastRole.HEATING_DEMAND).orElseThrow().slotAt(0).value(),
                is(closeTo(17.0, 1e-9)));
    }

    @Test
    public void withoutATemperatureForecastThereIsNothingToDerive() {
        DerivedHeatingDemandSource derived = derivation(Map.of("heatLoss", 0.5, "baseTemperature", 17));

        assertThat(registry.getSeries(ForecastRole.HEATING_DEMAND), is(Optional.empty()));
        assertThat(derived.getConditions(), contains(ForecastPlaneCondition.SOURCE_UNAVAILABLE));
        assertThat("a role nothing can be derived for is not a failing source",
                registry.getConditions(ForecastRole.HEATING_DEMAND), is(empty()));
    }

    @Test
    public void theSolarForecastIsOptional() {
        registry.addForecastSeriesSource(source("weather", ForecastRole.TEMPERATURE, ForecastFixtures.hourly(
                ForecastRole.TEMPERATURE, "fixture", SIUnits.CELSIUS, DAY.minus(Duration.ofHours(1)), 0, 0, -10, -10)));
        derivation(Map.of("heatLoss", 0.5, "baseTemperature", 17));

        assertThat(registry.getSeries(ForecastRole.HEATING_DEMAND).isPresent(), is(true));
    }

    private static ForecastSeriesSource source(String sourceId, ForecastRole role, ForecastSeries series) {
        return new ForecastSeriesSource() {

            @Override
            public String getSourceId() {
                return sourceId;
            }

            @Override
            public ForecastRole getRole() {
                return role;
            }

            @Override
            public Optional<ForecastSeries> getSeries() {
                return Optional.of(series);
            }
        };
    }
}
