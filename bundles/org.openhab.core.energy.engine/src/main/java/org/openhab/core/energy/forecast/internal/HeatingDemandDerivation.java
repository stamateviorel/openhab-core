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
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;

import javax.measure.Unit;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.energy.forecast.ForecastPlaneCondition;
import org.openhab.core.energy.forecast.ForecastRole;
import org.openhab.core.energy.forecast.ForecastSeries;
import org.openhab.core.energy.window.SeriesSense;
import org.openhab.core.energy.window.Slot;
import org.openhab.core.energy.window.SlotSeries;
import org.openhab.core.library.types.QuantityType;
import org.openhab.core.library.unit.SIUnits;
import org.openhab.core.library.unit.Units;

/**
 * Derives a heating-demand series, in kilowatt-hours per slot, from an outdoor-temperature forecast. Per slot the need
 * is {@code heatLoss * max(0, baseTemperature - outdoor) * slotHours}, reduced by {@code solarGainFactor} times the
 * solar energy in the slot where a solar series is given, and optionally increased ahead of a temperature drop
 * according to {@link PreheatModel}. The temperature series defines the output slots; a solar series with different
 * boundaries is read by holding each value from its own timestamp.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public final class HeatingDemandDerivation {

    private HeatingDemandDerivation() {
    }

    /**
     * Derives a heating-demand series.
     *
     * @param temperature the outdoor-temperature forecast
     * @param solar the solar forecast standing in for passive gain, or {@code null} when there is none
     * @param parameters the site's building parameters
     * @param sourceId the id the derived series is published under
     * @return the derived series, or the reasons there is none
     */
    public static DerivedDemand derive(ForecastSeries temperature, @Nullable ForecastSeries solar,
            HeatingDemandParameters parameters, String sourceId) {
        Set<ForecastPlaneCondition> conditions = EnumSet.noneOf(ForecastPlaneCondition.class);
        if (temperature.role() != ForecastRole.TEMPERATURE || !temperature.unit().isCompatible(SIUnits.CELSIUS)) {
            conditions.add(ForecastPlaneCondition.UNIT_MISMATCH);
            return DerivedDemand.none(conditions);
        }
        if (!parameters.isDerivationConfigured()) {
            conditions.add(ForecastPlaneCondition.DEMAND_DERIVATION_UNCONFIGURED);
            return DerivedDemand.none(conditions);
        }
        double heatLoss = Objects.requireNonNull(parameters.heatLossKilowattPerKelvin());
        double base = Objects.requireNonNull(parameters.baseTemperatureCelsius());

        List<Double> celsius = new ArrayList<>(temperature.size());
        double[] need = new double[temperature.size()];
        for (int i = 0; i < temperature.size(); i++) {
            Slot slot = temperature.slotAt(i);
            double outdoor = inCelsius(slot.value(), temperature.unit());
            celsius.add(outdoor);
            need[i] = heatLoss * Math.max(0, base - outdoor) * hours(slot.duration());
        }

        applySolarGain(temperature, solar, parameters, need, conditions);
        applyPreheat(temperature, parameters, celsius, need, conditions);

        List<Slot> slots = new ArrayList<>(need.length);
        for (int i = 0; i < need.length; i++) {
            Slot slot = temperature.slotAt(i);
            slots.add(new Slot(slot.start(), slot.end(), Math.max(0, need[i])));
        }
        Instant generatedAt = solar == null ? temperature.generatedAt()
                : latest(temperature.generatedAt(), solar.generatedAt());
        ForecastSeries derived = new ForecastSeries(ForecastRole.HEATING_DEMAND, sourceId, Units.KILOWATT_HOUR,
                generatedAt, new SlotSeries(slots, SeriesSense.LOWER_IS_BETTER));
        return new DerivedDemand(Optional.of(derived), conditions);
    }

    private static void applySolarGain(ForecastSeries temperature, @Nullable ForecastSeries solar,
            HeatingDemandParameters parameters, double[] need, Set<ForecastPlaneCondition> conditions) {
        if (solar == null) {
            return;
        }
        if (!parameters.isSolarGainConfigured()) {
            conditions.add(ForecastPlaneCondition.SOLAR_GAIN_UNCONFIGURED);
            return;
        }
        if (!solar.unit().isCompatible(Units.WATT) && !solar.unit().isCompatible(Units.KILOWATT_HOUR)
                && !solar.unit().isCompatible(Units.IRRADIANCE)) {
            conditions.add(ForecastPlaneCondition.UNIT_MISMATCH);
            return;
        }
        double factor = Objects.requireNonNull(parameters.solarGainFactor());
        for (int i = 0; i < need.length; i++) {
            Slot slot = temperature.slotAt(i);
            double gain = factor * solarEnergy(solar, slot.start(), slot.duration());
            need[i] = Math.max(0, need[i] - gain);
        }
    }

    private static void applyPreheat(ForecastSeries temperature, HeatingDemandParameters parameters,
            List<Double> celsius, double[] need, Set<ForecastPlaneCondition> conditions) {
        if (!parameters.isPreheatConfigured()) {
            conditions.add(ForecastPlaneCondition.PREHEAT_UNCONFIGURED);
            return;
        }
        Duration horizon = Objects.requireNonNull(parameters.preheatHorizon());
        double drop = Objects.requireNonNull(parameters.preheatDropKelvin());
        double share = Objects.requireNonNull(parameters.preheatShare());
        PreheatModel model = Objects.requireNonNull(parameters.preheatModel());

        double[] pulled = new double[need.length];
        // what a slot still holds of its own need: a slot several earlier ones pre-heat for cannot give more than that
        double[] left = need.clone();
        for (int i = 0; i < need.length; i++) {
            Instant limit = temperature.slotAt(i).start().plus(horizon);
            int coldest = -1;
            for (int j = i + 1; j < need.length && temperature.slotAt(j).start().isBefore(limit); j++) {
                if (coldest < 0 || celsius.get(j) < celsius.get(coldest)) {
                    coldest = j;
                }
            }
            if (coldest < 0 || celsius.get(i) - celsius.get(coldest) < drop) {
                continue;
            }
            double extra = share * Math.max(0, need[coldest] - need[i]);
            if (model == PreheatModel.REDISTRIBUTED) {
                extra = Math.min(extra, left[coldest]);
            }
            if (extra <= 0) {
                continue;
            }
            pulled[i] += extra;
            if (model == PreheatModel.REDISTRIBUTED) {
                pulled[coldest] -= extra;
                left[coldest] -= extra;
            }
        }
        for (int i = 0; i < need.length; i++) {
            need[i] = Math.max(0, need[i] + pulled[i]);
        }
    }

    private static double solarEnergy(ForecastSeries solar, Instant from, Duration width) {
        OptionalInt covering = solar.values().indexAt(from);
        if (covering.isEmpty()) {
            return 0;
        }
        int index = covering.getAsInt();
        Slot slot = solar.slotAt(index);
        double perHour;
        if (solar.unit().isCompatible(Units.KILOWATT_HOUR)) {
            perHour = solar.energyKilowattHoursAt(index) / hours(slot.duration());
        } else if (solar.unit().isCompatible(Units.WATT)) {
            perHour = solar.energyKilowattHoursAt(index) / hours(slot.duration());
        } else {
            // irradiance: the gain factor absorbs aperture and efficiency
            perHour = slot.value() / 1000;
        }
        return perHour * hours(width);
    }

    private static double inCelsius(double value, Unit<?> unit) {
        if (SIUnits.CELSIUS.equals(unit)) {
            return value;
        }
        @Nullable
        QuantityType<?> converted = new QuantityType<>(value, unit).toUnit(SIUnits.CELSIUS);
        if (converted == null) {
            throw new IllegalArgumentException("a value in " + unit + " is not a temperature");
        }
        return converted.doubleValue();
    }

    private static Instant latest(Instant left, Instant right) {
        return left.isAfter(right) ? left : right;
    }

    private static double hours(Duration duration) {
        return duration.toNanos() / (double) Duration.ofHours(1).toNanos();
    }
}
