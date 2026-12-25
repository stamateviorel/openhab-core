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

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.energy.engine.EnergyAlgorithm;
import org.openhab.core.energy.engine.EnergyPlanService;
import org.openhab.core.energy.engine.dto.EnergyPlanDTO;
import org.openhab.core.energy.engine.support.PlanContributor;
import org.openhab.core.energy.forecast.ForecastRegistry;
import org.openhab.core.energy.forecast.ForecastRole;
import org.openhab.core.energy.forecast.ForecastSeries;
import org.openhab.core.energy.forecast.internal.SolarForecastCorrector;
import org.openhab.core.energy.level.PlannedLevelPublisher;
import org.openhab.core.energy.level.PlannedLevelSchedule;
import org.openhab.core.energy.level.PlannedLevelSchedule.PlannedLevel;
import org.openhab.core.energy.price.EnergyPriceRegistry;
import org.openhab.core.energy.price.EnergyPriceSeries;
import org.openhab.core.energy.price.PriceCompositionException;
import org.openhab.core.energy.window.Slot;
import org.openhab.core.library.unit.Units;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;
import org.osgi.service.component.annotations.ReferenceCardinality;
import org.osgi.service.component.annotations.ReferencePolicy;

/**
 * Puts the plan together from what the level plane, the price plane, the solar forecast and the planning algorithms
 * hold.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
@Component(service = EnergyPlanService.class)
public class EnergyPlanServiceImpl implements EnergyPlanService {

    private final Clock clock;
    private final ContributedAlgorithms contributors = new ContributedAlgorithms();

    private volatile Supplier<PlannedLevelSchedule> levels = PlannedLevelSchedule::empty;
    private volatile @Nullable Object levelService;
    private volatile @Nullable Object priceService;
    private volatile @Nullable Object forecastService;
    private volatile Supplier<Optional<EnergyPriceSeries>> prices = Optional::empty;
    private volatile Supplier<Optional<ForecastSeries>> rawSolar = Optional::empty;
    private volatile @Nullable SolarForecastCorrector corrector;

    @Activate
    public EnergyPlanServiceImpl() {
        this(Clock.systemUTC());
    }

    public EnergyPlanServiceImpl(Clock clock) {
        this.clock = clock;
    }

    /** Binds the level plane whose planned schedule is reported. */
    @Reference(cardinality = ReferenceCardinality.OPTIONAL, policy = ReferencePolicy.DYNAMIC)
    public void setLevelPublisher(PlannedLevelPublisher publisher) {
        levels = publisher::getPlan;
        levelService = publisher;
    }

    /** Unbinds the level plane. */
    public void unsetLevelPublisher(PlannedLevelPublisher publisher) {
        // a replacement is bound before the one it replaces is unbound
        if (publisher.equals(levelService)) {
            levels = PlannedLevelSchedule::empty;
            levelService = null;
        }
    }

    /** Binds the price plane. */
    @Reference(cardinality = ReferenceCardinality.OPTIONAL, policy = ReferencePolicy.DYNAMIC)
    public void setPriceRegistry(EnergyPriceRegistry registry) {
        prices = () -> {
            try {
                return Optional.of(registry.effectiveConsumptionPrice().toEnergyUnit(Units.KILOWATT_HOUR));
            } catch (PriceCompositionException e) {
                return Optional.empty();
            }
        };
        priceService = registry;
    }

    /** Unbinds the price plane. */
    public void unsetPriceRegistry(EnergyPriceRegistry registry) {
        if (registry.equals(priceService)) {
            prices = Optional::empty;
            priceService = null;
        }
    }

    /** Binds the forecast plane the raw solar forecast comes from. */
    @Reference(cardinality = ReferenceCardinality.OPTIONAL, policy = ReferencePolicy.DYNAMIC)
    public void setForecastRegistry(ForecastRegistry registry) {
        rawSolar = () -> registry.getSeries(ForecastRole.SOLAR_PRODUCTION);
        forecastService = registry;
    }

    /** Unbinds the forecast plane. */
    public void unsetForecastRegistry(ForecastRegistry registry) {
        if (registry.equals(forecastService)) {
            rawSolar = Optional::empty;
            forecastService = null;
        }
    }

    /** Binds the solar forecast correction. */
    @Reference(cardinality = ReferenceCardinality.OPTIONAL, policy = ReferencePolicy.DYNAMIC)
    public void setSolarForecastCorrector(SolarForecastCorrector solarCorrector) {
        corrector = solarCorrector;
    }

    /** Unbinds the solar forecast correction. */
    public void unsetSolarForecastCorrector(SolarForecastCorrector solarCorrector) {
        if (solarCorrector.equals(corrector)) {
            corrector = null;
        }
    }

    /** Binds an algorithm; only the ones that plan ahead have anything to add. */
    @Reference(cardinality = ReferenceCardinality.MULTIPLE, policy = ReferencePolicy.DYNAMIC)
    public void addAlgorithm(EnergyAlgorithm algorithm) {
        if (algorithm instanceof PlanContributor) {
            contributors.add(algorithm);
        }
    }

    /** Unbinds an algorithm; one a newer algorithm with its id has replaced is no longer held. */
    public void removeAlgorithm(EnergyAlgorithm algorithm) {
        contributors.remove(algorithm);
    }

    /** Takes the sources of a test in place of the services. */
    public void setSources(Supplier<PlannedLevelSchedule> levelSource,
            Supplier<Optional<EnergyPriceSeries>> priceSource, Supplier<Optional<ForecastSeries>> solarSource,
            @Nullable SolarForecastCorrector solarCorrector) {
        levels = levelSource;
        prices = priceSource;
        rawSolar = solarSource;
        corrector = solarCorrector;
    }

    @Override
    public EnergyPlanDTO getPlan(Duration horizon) {
        return plan(clock.instant(), horizon);
    }

    public EnergyPlanDTO plan(Instant now, Duration horizon) {
        Duration span = horizon.isNegative() ? Duration.ZERO
                : horizon.compareTo(MAX_HORIZON) > 0 ? MAX_HORIZON : horizon;
        Instant until = now.plus(span);
        EnergyPlanDTO plan = new EnergyPlanDTO();
        plan.generatedAt = now.toString();
        plan.from = now.toString();
        plan.to = until.toString();
        Optional<EnergyPriceSeries> price = prices.get();
        plan.currency = price.map(series -> series.currency().getName()).orElse(null);
        for (PlannedLevel entry : levels.get().entries()) {
            if (entry.end().isAfter(now) && entry.start().isBefore(until)) {
                EnergyPlanDTO.LevelSlot slot = new EnergyPlanDTO.LevelSlot();
                slot.start = entry.start().toString();
                slot.end = entry.end().toString();
                slot.level = entry.level().name();
                slot.price = price.map(series -> meanPrice(series.values().slots(), entry.start(), entry.end()))
                        .orElse(null);
                plan.levels.add(slot);
            }
        }
        for (EnergyAlgorithm algorithm : contributors.all()) {
            if (algorithm instanceof PlanContributor contributor) {
                contributor.contribute(now, until, plan);
            }
        }
        plan.batteries.sort(Comparator.comparing(battery -> battery.participantId));
        plan.starts.sort(Comparator.<EnergyPlanDTO.PlannedStart, String> comparing(start -> start.start)
                .thenComparing(start -> start.participantId));
        Optional<ForecastSeries> raw = rawSolar.get();
        if (raw.isPresent()) {
            SolarForecastCorrector solarCorrector = corrector;
            ForecastSeries corrected = solarCorrector == null ? raw.get() : solarCorrector.correct(raw.get());
            addSolar(plan, raw.get(), corrected, now, until);
        }
        return plan;
    }

    /** Returns the time-weighted mean of the prices over a span, or {@code null} where part of it has no price. */
    public static @Nullable Double meanPrice(List<Slot> slots, Instant from, Instant to) {
        double weighted = 0;
        long covered = 0;
        for (Slot slot : slots) {
            Instant start = slot.start().isAfter(from) ? slot.start() : from;
            Instant end = slot.end().isBefore(to) ? slot.end() : to;
            if (end.isAfter(start)) {
                long millis = Duration.between(start, end).toMillis();
                weighted += slot.value() * millis;
                covered += millis;
            }
        }
        long wanted = Duration.between(from, to).toMillis();
        return wanted <= 0 || covered < wanted ? null : round(weighted / covered);
    }

    private static void addSolar(EnergyPlanDTO plan, ForecastSeries raw, ForecastSeries corrected, Instant now,
            Instant until) {
        for (int i = 0; i < raw.size(); i++) {
            Slot slot = raw.slotAt(i);
            if (!slot.end().isAfter(now) || !slot.start().isBefore(until)) {
                continue;
            }
            EnergyPlanDTO.SolarSlot out = new EnergyPlanDTO.SolarSlot();
            out.start = slot.start().toString();
            out.end = slot.end().toString();
            double hours = slot.duration().toMillis() / 3_600_000.0;
            out.rawKWh = energy(raw, i);
            out.correctedKWh = i < corrected.size() ? energy(corrected, i) : null;
            out.rawW = watts(out.rawKWh, hours);
            out.correctedW = watts(out.correctedKWh, hours);
            plan.solar.add(out);
        }
    }

    private static @Nullable Double energy(ForecastSeries series, int index) {
        try {
            return round(series.energyKilowattHoursAt(index));
        } catch (IllegalStateException e) {
            // a forecast in a unit that carries no energy says nothing about how much the sun gives
            return null;
        }
    }

    private static @Nullable Double watts(@Nullable Double kilowattHours, double hours) {
        return kilowattHours == null || hours <= 0 ? null : round(kilowattHours * 1000 / hours);
    }

    public static double round(double value) {
        return PlanContributor.round(value);
    }
}
