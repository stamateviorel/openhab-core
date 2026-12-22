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

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.function.Supplier;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.energy.engine.internal.support.DynamicReference;
import org.openhab.core.energy.events.dto.SolarForecastDTO;
import org.openhab.core.energy.forecast.ForecastRegistry;
import org.openhab.core.energy.forecast.ForecastRole;
import org.openhab.core.energy.forecast.ForecastSeries;
import org.openhab.core.energy.window.Slot;
import org.openhab.core.energy.window.SlotSeries;
import org.openhab.core.i18n.TimeZoneProvider;
import org.openhab.core.storage.Storage;
import org.openhab.core.storage.StorageService;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;
import org.osgi.service.component.annotations.ReferenceCardinality;
import org.osgi.service.component.annotations.ReferencePolicy;

/**
 * The solar forecast as this site has found it to be. The engine shows it what the panels produce once per cycle,
 * against the forecast as it came from the forecast plane; everything that plans with the sun asks it for the
 * corrected forecast. See {@link SolarForecastCorrection} for how the correction is learned. On top of that, no slot
 * is forecast above the highest solar power ever measured here, once a few days have shown what that is.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
@Component(immediate = true, service = SolarForecastCorrector.class)
public class SolarForecastCorrector {

    public static final String STORAGE_NAME = "org.openhab.core.energy.solarforecast";
    public static final String STATE_KEY = "correction";

    /** Where the correction was kept while the battery algorithm owned it. */
    public static final String LEGACY_STORAGE_NAME = "org.openhab.core.energy.battery";
    public static final String LEGACY_KEY = "solarCorrection";

    private volatile Supplier<Optional<ForecastSeries>> raw = Optional::empty;
    private volatile Supplier<ZoneId> zone = ZoneId::systemDefault;
    private volatile @Nullable Storage<Object> storage;
    private final DynamicReference<ForecastRegistry> forecastRegistryRef = new DynamicReference<>();
    private final DynamicReference<TimeZoneProvider> timeZoneProviderRef = new DynamicReference<>();
    private final DynamicReference<StorageService> storageServiceRef = new DynamicReference<>();

    private SolarForecastCorrection correction;
    private @Nullable SolarForecastDTO summary;

    /** Creates the corrector as OSGi activates it. */
    public SolarForecastCorrector() {
        this(new SolarForecastCorrection());
    }

    public SolarForecastCorrector(SolarForecastCorrection correction) {
        this.correction = correction;
    }

    /** Binds the forecast plane the raw solar forecast comes from. */
    @Reference(cardinality = ReferenceCardinality.OPTIONAL, policy = ReferencePolicy.DYNAMIC)
    protected void setForecastRegistry(ForecastRegistry registry) {
        forecastRegistryRef.set(registry);
        raw = () -> registry.getSeries(ForecastRole.SOLAR_PRODUCTION);
    }

    /** Unbinds the forecast plane. */
    protected void unsetForecastRegistry(ForecastRegistry registry) {
        if (forecastRegistryRef.unset(registry)) {
            raw = Optional::empty;
        }
    }

    /** Binds the time zone that tells one day from the next. */
    @Reference
    protected void setTimeZoneProvider(TimeZoneProvider provider) {
        timeZoneProviderRef.set(provider);
        zone = provider::getTimeZone;
    }

    /** Unbinds the time zone provider. */
    protected void unsetTimeZoneProvider(TimeZoneProvider provider) {
        if (timeZoneProviderRef.unset(provider)) {
            zone = ZoneId::systemDefault;
        }
    }

    /** Binds the storage that keeps the learned correction over a restart. */
    @Reference(cardinality = ReferenceCardinality.OPTIONAL, policy = ReferencePolicy.DYNAMIC)
    protected void setStorageService(StorageService service) {
        storageServiceRef.set(service);
        Storage<Object> opened = service.getStorage(STORAGE_NAME, getClass().getClassLoader());
        Object kept = opened.get(STATE_KEY);
        if (kept == null) {
            kept = service.getStorage(LEGACY_STORAGE_NAME, getClass().getClassLoader()).get(LEGACY_KEY);
            if (kept instanceof SolarForecastCorrection.State) {
                opened.put(STATE_KEY, kept);
            }
        }
        if (kept instanceof SolarForecastCorrection.State state) {
            synchronized (this) {
                correction = new SolarForecastCorrection(state);
            }
        }
        storage = opened;
    }

    /** Unbinds the storage. */
    protected void unsetStorageService(StorageService service) {
        if (storageServiceRef.unset(service)) {
            storage = null;
        }
    }

    /** Takes the raw forecast and time zone of a test in place of the services. */
    public void setSources(Supplier<Optional<ForecastSeries>> rawForecast, Supplier<ZoneId> timeZone) {
        raw = rawForecast;
        zone = timeZone;
    }

    /**
     * Takes in what the panels produce at a moment, against the raw forecast for it.
     *
     * @param now the moment
     * @param pvWatts the measured solar production, {@code null} when there is no usable reading
     * @return how the forecast stands now, {@code null} when there is no forecast
     */
    public synchronized @Nullable SolarForecastDTO observe(Instant now, @Nullable Double pvWatts) {
        Optional<ForecastSeries> forecast = raw.get();
        if (forecast.isEmpty()) {
            summary = null;
            return null;
        }
        ForecastSeries series = forecast.get();
        ZoneId timeZone = zone.get();
        Instant midnight = LocalDate.ofInstant(now, timeZone).atStartOfDay(timeZone).toInstant();
        Instant tomorrow = midnight.plus(Duration.ofDays(1));
        double day = kilowattHours(series, midnight, tomorrow);
        double watts = kilowattHours(series, now, now.plusSeconds(60)) * 60_000;
        // a source that drops the hours behind it only holds the rest of the day; the watched part is added back
        double wholeDay = Math.max(day, correction.forecastKwh(now, timeZone) + kilowattHours(series, now, tomorrow));
        if (correction.observe(now, pvWatts == null ? null : Math.max(0, pvWatts), watts, wholeDay, timeZone)) {
            Storage<Object> kept = storage;
            if (kept != null) {
                kept.put(STATE_KEY, correction.state());
            }
        }
        SolarForecastDTO dto = new SolarForecastDTO();
        dto.factor = correction.factor(now, timeZone);
        dto.learnedFactor = correction.state().learned;
        dto.learnedDays = correction.state().days;
        dto.todayActualKwh = correction.actualKwh(now, timeZone);
        dto.todayForecastKwh = wholeDay;
        ForecastSeries corrected = correct(series);
        dto.todayCorrectedKwh = Math.max(kilowattHours(corrected, midnight, tomorrow),
                dto.todayActualKwh + kilowattHours(corrected, now, tomorrow));
        OptionalDouble peak = correction.peakWatts();
        dto.peakWatts = peak.isPresent() ? peak.getAsDouble() : null;
        summary = dto;
        return dto.copy();
    }

    /** Returns how the forecast stood at the last observation, {@code null} when there was no forecast. */
    public synchronized @Nullable SolarForecastDTO summary() {
        SolarForecastDTO last = summary;
        return last == null ? null : last.copy();
    }

    /** Returns the corrected solar forecast, empty when the forecast plane has none. */
    public Optional<ForecastSeries> corrected() {
        return raw.get().map(this::correct);
    }

    /**
     * Returns a solar forecast corrected by what has been learned here.
     *
     * @param forecast the forecast as it came from the forecast plane
     * @return the forecast with every slot scaled, in the same unit
     */
    public synchronized ForecastSeries correct(ForecastSeries forecast) {
        ZoneId timeZone = zone.get();
        OptionalDouble peak = correction.peakWatts();
        List<Slot> slots = new ArrayList<>(forecast.size());
        for (int i = 0; i < forecast.size(); i++) {
            Slot slot = forecast.slotAt(i);
            double factor = correction.factor(slot.start(), timeZone);
            if (peak.isPresent()) {
                double kwh = energyOf(forecast, i);
                double highest = peak.getAsDouble() * slot.duration().toMillis() / 3_600_000_000.0;
                if (kwh > 0 && kwh * factor > highest) {
                    factor = highest / kwh;
                }
            }
            slots.add(new Slot(slot.start(), slot.end(), slot.value() * factor));
        }
        return forecast.withValues(new SlotSeries(slots, forecast.values().sense()));
    }

    /** Adds up the forecast solar energy between two instants, taking the share of a slot that overlaps. */
    public static double kilowattHours(ForecastSeries forecast, Instant from, Instant to) {
        double total = 0;
        for (int i = 0; i < forecast.size(); i++) {
            Slot slot = forecast.slotAt(i);
            Instant start = slot.start().isAfter(from) ? slot.start() : from;
            Instant end = slot.end().isBefore(to) ? slot.end() : to;
            if (end.isAfter(start)) {
                total += energyOf(forecast, i) * Duration.between(start, end).toMillis()
                        / (double) slot.duration().toMillis();
            }
        }
        return total;
    }

    private static double energyOf(ForecastSeries forecast, int index) {
        try {
            return forecast.energyKilowattHoursAt(index);
        } catch (IllegalStateException e) {
            // a forecast in a unit that carries no energy says nothing about how much the sun gives
            return 0;
        }
    }
}
