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
package org.openhab.core.energy.forecast.store.internal;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.junit.jupiter.api.Test;
import org.openhab.core.energy.forecast.ForecastRole;
import org.openhab.core.energy.forecast.ForecastSeries;
import org.openhab.core.energy.forecast.ForecastSeriesSource;
import org.openhab.core.energy.forecast.internal.DerivedHeatingDemandSource;
import org.openhab.core.energy.forecast.internal.ForecastRegistryImpl;
import org.openhab.core.events.Event;
import org.openhab.core.events.EventPublisher;
import org.openhab.core.items.events.ItemTimeSeriesEvent;
import org.openhab.core.library.unit.SIUnits;
import org.openhab.core.library.unit.Units;
import org.openhab.core.types.TimeSeries;

/**
 * Tests for {@link HeatingDemandPublisher}.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class HeatingDemandPublisherTest {

    private static final String DEMAND_ITEM = "Heating_Demand";
    private static final Instant DAY = StoreFixtures.DAY_START;
    private static final Map<String, Object> BUILDING = Map.of("heatLoss", 0.5, "baseTemperature", 17, "demandItem",
            DEMAND_ITEM);

    private final RecordingEventPublisher published = new RecordingEventPublisher();
    private final ForecastRegistryImpl registry = ForecastRegistryImpl
            .withClock(Clock.fixed(DAY.plus(Duration.ofHours(1)), ZoneOffset.UTC), Map.of());
    private final List<Runnable> deferred = new ArrayList<>();
    private final ScheduledExecutorService scheduler = mock(ScheduledExecutorService.class);

    private ScheduledExecutorService scheduler(boolean runAtOnce) {
        doAnswer(invocation -> {
            Runnable task = invocation.getArgument(0);
            if (runAtOnce) {
                task.run();
            } else {
                deferred.add(task);
            }
            return null;
        }).when(scheduler).execute(any());
        return scheduler;
    }

    private DerivedHeatingDemandSource declare(Map<String, Object> configuration) {
        registry.addForecastSeriesSource(source("weather", ForecastRole.TEMPERATURE,
                StoreFixtures.hourly(ForecastRole.TEMPERATURE, SIUnits.CELSIUS, 0, 0, -10, -10)));
        registry.addForecastSeriesSource(source("solarforecast", ForecastRole.SOLAR_PRODUCTION,
                StoreFixtures.hourly(ForecastRole.SOLAR_PRODUCTION, Units.WATT, 0, 0, 2000, 2000)));
        DerivedHeatingDemandSource derivation = new DerivedHeatingDemandSource(configuration);
        registry.addForecastDerivation(derivation);
        return derivation;
    }

    private HeatingDemandPublisher publisher(Map<String, Object> configuration) {
        return new HeatingDemandPublisher(registry, published, configuration, scheduler(true));
    }

    @Test
    public void namingAnItemPublishesTheSeriesAsATimeSeries() {
        declare(BUILDING);
        publisher(BUILDING);

        assertThat(published.events(), hasSize(1));
        Event event = published.events().getFirst();
        assertThat(event, is(instanceOf(ItemTimeSeriesEvent.class)));
        ItemTimeSeriesEvent timeSeriesEvent = (ItemTimeSeriesEvent) event;
        assertThat(timeSeriesEvent.getItemName(), is(DEMAND_ITEM));
        assertThat("REPLACE would delete the baseline entries in this series' own gaps",
                timeSeriesEvent.getTimeSeries().getPolicy(), is(TimeSeries.Policy.ADD));
        assertThat(timeSeriesEvent.getTimeSeries().size(),
                is(registry.getSeries(ForecastRole.HEATING_DEMAND).orElseThrow().size()));
        assertThat(timeSeriesEvent.getTimeSeries().getBegin(), is(DAY));
    }

    @Test
    public void anUndescribedBuildingPublishesNothing() {
        declare(Map.of("demandItem", DEMAND_ITEM));
        publisher(Map.of("demandItem", DEMAND_ITEM));

        assertThat(published.events(), is(empty()));
    }

    @Test
    public void changingTheBuildingRepublishes() {
        DerivedHeatingDemandSource derivation = declare(BUILDING);
        HeatingDemandPublisher publisher = publisher(BUILDING);
        Map<String, Object> changed = Map.of("heatLoss", 1.0, "baseTemperature", 17, "demandItem", DEMAND_ITEM);

        derivation.modified(changed);
        publisher.modified(changed);

        assertThat(published.events(), hasSize(2));
    }

    @Test
    public void nothingIsPublishedWhileNoItemIsNamed() {
        Map<String, Object> unnamed = Map.of("heatLoss", 0.5, "baseTemperature", 17);
        declare(unnamed);
        HeatingDemandPublisher publisher = publisher(unnamed);

        publisher.refresh();

        assertThat(published.events(), is(empty()));
        assertThat("the series is still there for anything that asks the plane for it",
                registry.getSeries(ForecastRole.HEATING_DEMAND).isPresent(), is(true));
    }

    @Test
    public void theDerivedDemandIsPublishedEvenWhenAnotherSourceAnswersTheRole() {
        declare(BUILDING);
        registry.addForecastSeriesSource(source("measured", ForecastRole.HEATING_DEMAND,
                StoreFixtures.hourly(ForecastRole.HEATING_DEMAND, Units.KILOWATT_HOUR, 1, 1, 1, 1)));
        registry.getSeries(ForecastRole.HEATING_DEMAND);
        assertThat(registry.getAnsweringSourceId(ForecastRole.HEATING_DEMAND), is(Optional.of("measured")));

        publisher(BUILDING);

        ItemTimeSeriesEvent event = (ItemTimeSeriesEvent) published.events().getFirst();
        assertThat(event.getTimeSeries().getStates().findFirst().orElseThrow().state().toString(), startsWith("8.5"));
    }

    @Test
    public void publishingIsDeferredToTheSchedulerAndRepeated() {
        declare(BUILDING);
        new HeatingDemandPublisher(registry, published, BUILDING, scheduler(false));

        assertThat("nothing was published inside the activation", published.events(), is(empty()));
        deferred.forEach(Runnable::run);

        assertThat(published.events(), is(not(empty())));
        verify(scheduler).scheduleWithFixedDelay(any(), anyLong(),
                eq(HeatingDemandPublisher.REFRESH_INTERVAL.toSeconds()), eq(TimeUnit.SECONDS));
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

    /**
     * An event publisher that keeps what it was handed, so a test can assert what a component wrote.
     *
     * @author Stamate Viorel - Initial contribution
     */
    private static final class RecordingEventPublisher implements EventPublisher {

        private final List<Event> events = new ArrayList<>();

        @Override
        public void post(@Nullable Event event) {
            if (event != null) {
                events.add(event);
            }
        }

        List<Event> events() {
            return List.copyOf(events);
        }
    }
}
