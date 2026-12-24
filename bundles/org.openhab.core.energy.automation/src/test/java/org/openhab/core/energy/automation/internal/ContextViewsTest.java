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
package org.openhab.core.energy.automation.internal;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.openhab.core.energy.automation.internal.Fixtures.*;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.junit.jupiter.api.Test;
import org.openhab.core.energy.EnergyProvider;
import org.openhab.core.energy.ProviderRole;
import org.openhab.core.energy.engine.EnergyContext;
import org.openhab.core.energy.engine.ParticipantState;
import org.openhab.core.energy.forecast.ForecastRegistry;
import org.openhab.core.energy.forecast.ForecastRole;
import org.openhab.core.energy.forecast.ForecastSeries;
import org.openhab.core.energy.price.EnergyPriceRegistry;
import org.openhab.core.energy.price.EnergyPriceSeries;
import org.openhab.core.energy.price.PriceCompositionException;
import org.openhab.core.energy.price.PriceDirection;
import org.openhab.core.energy.price.PricePlaneCondition;
import org.openhab.core.energy.window.SlotSeries;
import org.openhab.core.library.unit.Units;

/**
 * The plain view of a cycle that a script algorithm is given.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
@SuppressWarnings("null")
public class ContextViewsTest {

    @Test
    public void theViewCarriesTheSiteAndEveryParticipant() {
        EnergyProvider battery = EnergyProvider.of("battery", "Battery_Power", ProviderRole.BATTERY);
        EnergyContext context = context(ParticipantState.of(CAR).withMeasuredWatts(3680).withReportedState("16 A"),
                ParticipantState.of(BOILER).withReady(false), ParticipantState.of(battery).withStateOfCharge(64));

        Map<String, @Nullable Object> view = ContextViews.of(context, null, null);

        assertThat(view.get("timestamp"), is("2026-12-01T10:00:00Z"));
        assertThat(view.get("level"), is("NORMAL"));
        assertThat(view.get("gridW"), is(-1500.0));
        assertThat(view.get("batteryW"), is(nullValue()));
        assertThat(view.get("measurementsStale"), is(false));
        @SuppressWarnings("unchecked")
        List<Map<String, @Nullable Object>> participants = (List<Map<String, @Nullable Object>>) view
                .get("participants");
        assertThat(participants, hasSize(3));
        Map<String, @Nullable Object> car = participants.stream().filter(each -> "car".equals(each.get("id")))
                .findFirst().orElseThrow();
        assertThat(car.get("kind"), is("consumer"));
        assertThat(car.get("role"), is("controllable"));
        assertThat(car.get("measuredW"), is(3680.0));
        assertThat(car.get("setpoint"), is("16 A"));
        assertThat(car.get("mode"), is("auto"));
        Map<String, @Nullable Object> boiler = participants.stream().filter(each -> "boiler".equals(each.get("id")))
                .findFirst().orElseThrow();
        assertThat(boiler.get("ready"), is(false));
        assertThat(boiler.get("measuredW"), is(nullValue()));
        Map<String, @Nullable Object> storage = participants.stream().filter(each -> "battery".equals(each.get("id")))
                .findFirst().orElseThrow();
        assertThat(storage.get("kind"), is("provider"));
        assertThat(storage.get("role"), is("battery"));
        assertThat(storage.get("stateOfCharge"), is(64.0));
    }

    @Test
    public void withoutPricesOrForecastTheListsAreEmpty() {
        Map<String, @Nullable Object> view = ContextViews.of(context(), null, null);

        assertThat(view.get("prices"), is(List.of()));
        assertThat(view.get("solarForecast"), is(List.of()));
        assertThat(view.get("priceCurrency"), is(""));
    }

    @Test
    public void aRegistryThatCannotAnswerLeavesTheListsEmpty() throws Exception {
        EnergyPriceRegistry prices = mock(EnergyPriceRegistry.class);
        when(prices.effectiveConsumptionPrice()).thenThrow(
                new PriceCompositionException(PricePlaneCondition.COMPOSITION_UNCONFIGURED, "not configured"));
        ForecastRegistry forecasts = mock(ForecastRegistry.class);
        when(forecasts.getSeries(ForecastRole.SOLAR_PRODUCTION)).thenReturn(Optional.empty());

        Map<String, @Nullable Object> view = ContextViews.of(context(), prices, forecasts);

        assertThat(view.get("prices"), is(List.of()));
        assertThat(view.get("solarForecast"), is(List.of()));
    }

    @Test
    public void pricesAndForecastAreCutToTheNextDay() throws Exception {
        EnergyPriceRegistry prices = mock(EnergyPriceRegistry.class);
        // one slot already over, then 30 hourly slots
        double[] values = new double[31];
        for (int i = 0; i < values.length; i++) {
            values[i] = 0.10 + i * 0.01;
        }
        when(prices.effectiveConsumptionPrice()).thenReturn(EnergyPriceSeries.of(T0.minus(Duration.ofHours(1)),
                Duration.ofHours(1), org.openhab.core.energy.price.EnergyPriceUnits.currency("EUR"),
                Units.KILOWATT_HOUR, java.time.ZoneId.of("Europe/Brussels"), PriceDirection.CONSUMPTION, values));
        ForecastRegistry forecasts = mock(ForecastRegistry.class);
        when(forecasts.getSeries(ForecastRole.SOLAR_PRODUCTION))
                .thenReturn(Optional.of(ForecastSeries.of(ForecastRole.SOLAR_PRODUCTION, "test", Units.WATT, T0,
                        SlotSeries.uniform(T0, Duration.ofHours(1), 0, 1500, 3000, 900))));

        Map<String, @Nullable Object> view = ContextViews.of(context(), prices, forecasts);

        @SuppressWarnings("unchecked")
        List<Map<String, @Nullable Object>> priceSlots = (List<Map<String, @Nullable Object>>) view.get("prices");
        assertThat(priceSlots, hasSize(24));
        assertThat(priceSlots.get(0).get("start"), is("2026-12-01T10:00:00Z"));
        assertThat((Double) priceSlots.get(0).get("price"), is(closeTo(0.11, 1e-9)));
        assertThat(view.get("priceCurrency"), is("EUR"));
        @SuppressWarnings("unchecked")
        List<Map<String, @Nullable Object>> solar = (List<Map<String, @Nullable Object>>) view.get("solarForecast");
        assertThat(solar, hasSize(4));
        assertThat((Double) solar.get(1).get("value"), is(1500.0));
        assertThat(view.get("solarForecastUnit"), is(not("")));
    }
}
