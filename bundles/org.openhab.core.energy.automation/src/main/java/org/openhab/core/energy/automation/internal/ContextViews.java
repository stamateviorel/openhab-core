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

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import javax.measure.Unit;
import javax.measure.quantity.Power;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.energy.EnergyConsumer;
import org.openhab.core.energy.EnergyProvider;
import org.openhab.core.energy.engine.EnergyContext;
import org.openhab.core.energy.engine.ParticipantState;
import org.openhab.core.energy.forecast.ForecastRegistry;
import org.openhab.core.energy.forecast.ForecastRole;
import org.openhab.core.energy.forecast.ForecastSeries;
import org.openhab.core.energy.price.EnergyPriceRegistry;
import org.openhab.core.energy.price.EnergyPriceSeries;
import org.openhab.core.energy.price.PriceCompositionException;
import org.openhab.core.energy.window.Slot;
import org.openhab.core.library.types.QuantityType;
import org.openhab.core.library.unit.Units;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Builds the read-only view of a cycle a script algorithm is given: nested maps and lists of numbers, text and
 * booleans, so that no engine type leaks into a script and nothing a script does to it reaches the engine.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
final class ContextViews {

    /** How far ahead prices and the solar forecast reach. */
    static final Duration HORIZON = Duration.ofHours(24);

    private static final Logger LOGGER = LoggerFactory.getLogger(ContextViews.class);

    private ContextViews() {
    }

    /**
     * Builds the view of a cycle.
     *
     * @param context the cycle's snapshot
     * @param prices where the consumption price comes from, or {@code null} when nothing publishes prices
     * @param forecasts where the solar forecast comes from, or {@code null}
     * @return an unmodifiable view
     */
    static Map<String, @Nullable Object> of(EnergyContext context, @Nullable EnergyPriceRegistry prices,
            @Nullable ForecastRegistry forecasts) {
        Map<String, @Nullable Object> view = new LinkedHashMap<>();
        Instant now = context.timestamp();
        view.put("timestamp", now.toString());
        view.put("epochMillis", now.toEpochMilli());
        view.put("level", context.level().name());
        view.put("gridW", watts(context.gridPower()));
        view.put("pvW", watts(context.pvPower()));
        view.put("batteryW", watts(context.batteryPower()));
        view.put("measurementsStale", context.measurementsStale());
        List<Map<String, @Nullable Object>> participants = new ArrayList<>();
        for (ParticipantState state : context.participants().values()) {
            participants.add(participant(state));
        }
        view.put("participants", Collections.unmodifiableList(participants));
        priceSlots(view, now, prices);
        solarSlots(view, now, forecasts);
        return Collections.unmodifiableMap(view);
    }

    private static Map<String, @Nullable Object> participant(ParticipantState state) {
        Map<String, @Nullable Object> view = new LinkedHashMap<>();
        view.put("id", state.id());
        Optional<EnergyConsumer> consumer = state.consumer();
        Optional<EnergyProvider> provider = state.provider();
        view.put("kind", consumer.isPresent() ? "consumer" : "provider");
        view.put("role", consumer.isPresent() ? consumer.get().profile().kind().names().get(0)
                : provider.map(each -> each.role().names().get(0)).orElse(""));
        view.put("priority", state.participant().priority());
        view.put("measuredW", state.hasMeasurement() ? state.measuredWatts() : null);
        view.put("ready", state.ready());
        view.put("mode", state.chargeMode().key());
        view.put("stateOfCharge", state.stateOfCharge());
        view.put("setpoint", state.reportedState());
        return Collections.unmodifiableMap(view);
    }

    private static @Nullable Double watts(@Nullable QuantityType<Power> power) {
        if (power == null) {
            return null;
        }
        QuantityType<?> inWatts = power.toUnit(Units.WATT);
        return inWatts == null ? null : inWatts.doubleValue();
    }

    private static void priceSlots(Map<String, @Nullable Object> view, Instant now,
            @Nullable EnergyPriceRegistry prices) {
        List<Map<String, @Nullable Object>> slots = List.of();
        String currency = "";
        if (prices != null) {
            try {
                EnergyPriceSeries series = prices.effectiveConsumptionPrice().toEnergyUnit(Units.KILOWATT_HOUR);
                currency = nameOf(series.currency());
                slots = slots(series.values().slots(), now, "price");
            } catch (RuntimeException | PriceCompositionException e) {
                LOGGER.debug("No consumption price for the script view: {}", e.getMessage());
            }
        }
        view.put("prices", slots);
        view.put("priceCurrency", currency);
    }

    private static void solarSlots(Map<String, @Nullable Object> view, Instant now,
            @Nullable ForecastRegistry forecasts) {
        List<Map<String, @Nullable Object>> slots = List.of();
        String unit = "";
        if (forecasts != null) {
            try {
                Optional<ForecastSeries> series = forecasts.getSeries(ForecastRole.SOLAR_PRODUCTION);
                if (series.isPresent()) {
                    unit = nameOf(series.get().unit());
                    slots = slots(series.get().values().slots(), now, "value");
                }
            } catch (RuntimeException e) {
                LOGGER.debug("No solar forecast for the script view: {}", e.getMessage());
            }
        }
        view.put("solarForecast", slots);
        view.put("solarForecastUnit", unit);
    }

    private static String nameOf(Unit<?> unit) {
        String name = unit.getName();
        return name != null ? name : unit.toString();
    }

    private static List<Map<String, @Nullable Object>> slots(List<Slot> source, Instant now, String valueKey) {
        Instant until = now.plus(HORIZON);
        List<Map<String, @Nullable Object>> slots = new ArrayList<>();
        for (Slot slot : source) {
            if (!slot.end().isAfter(now) || !slot.start().isBefore(until)) {
                continue;
            }
            Map<String, @Nullable Object> entry = new LinkedHashMap<>();
            entry.put("start", slot.start().toString());
            entry.put("end", slot.end().toString());
            entry.put(valueKey, slot.value());
            slots.add(Collections.unmodifiableMap(entry));
        }
        return Collections.unmodifiableList(slots);
    }
}
