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
package org.openhab.core.energy.history.internal;

import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.energy.EnergyConsumer;
import org.openhab.core.energy.EnergyParticipant;
import org.openhab.core.energy.history.dto.EnergyHistoryBucketDTO;
import org.openhab.core.energy.history.dto.EnergyHistoryConsumerDTO;
import org.openhab.core.energy.history.dto.EnergyHistoryDTO;
import org.openhab.core.energy.history.dto.EnergyHistorySavingsDTO;
import org.openhab.core.energy.history.dto.EnergyHistoryTotalsDTO;

/**
 * Builds the history response from the figures of the buckets of a range.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
final class HistoryResponse {

    private final HistoryForecast forecast;

    HistoryResponse(HistoryForecast forecast) {
        this.forecast = forecast;
    }

    static final String LOAD_SHIFTING_BASIS = "pricedImport x averageImportPrice - cost: the imported energy that has a "
            + "price, at the time-weighted mean import price over the priced part of the period, less what it cost. "
            + "Positive when the import was bought in cheaper than average slots.";

    static final String SELF_CONSUMPTION_BASIS = "selfConsumedSolar x the import price of the hour: per hour, the solar "
            + "production (held at zero) less the grid export, at the mean effective import price of that hour. "
            + "Solar stored in the battery counts in the hour it was produced. Absent for a period in which an hour "
            + "with self-consumed solar has no price, or no solar or export figure.";

    static final String TOTAL_BASIS = "loadShifting + selfConsumption; absent unless both are there.";

    /** Returns the consumers that have a measurement Item or a counter, in the order of the participants. */
    static List<EnergyHistoryConsumerDTO> consumerInfos(Collection<EnergyParticipant> participants) {
        List<EnergyHistoryConsumerDTO> infos = new ArrayList<>();
        for (EnergyParticipant participant : participants) {
            if (participant instanceof EnergyConsumer consumer) {
                String meter = consumer.meterItemName();
                String measure = consumer.measureItemName();
                if (meter != null || measure != null) {
                    EnergyHistoryConsumerDTO info = new EnergyHistoryConsumerDTO();
                    info.id = consumer.id();
                    info.itemName = measure != null && meter == null ? measure : String.valueOf(meter);
                    info.label = consumer.itemName();
                    infos.add(info);
                }
            }
        }
        return infos;
    }

    /** Builds the response from the figures of the buckets of a range. */
    EnergyHistoryDTO toDto(Collection<EnergyParticipant> participants, HistoryFigures figures,
            List<HistoryBucket> buckets, Instant from, Instant to, Instant end, HistoryInterval interval,
            HistoryWarnings warnings) {
        EnergyHistoryDTO dto = new EnergyHistoryDTO();
        dto.interval = interval.id();
        dto.consumers.addAll(consumerInfos(participants));
        dto.totals.currency = figures.currency;
        for (int i = 0; i < buckets.size(); i++) {
            HistoryBucket bucket = buckets.get(i);
            EnergyHistoryBucketDTO out = new EnergyHistoryBucketDTO();
            out.start = iso(bucket.start());
            out.end = iso(bucket.end());
            out.partial = bucket.start().toInstant().isBefore(from) || bucket.end().toInstant().isAfter(end);
            out.gridImport = figures.gridImport.at(i);
            out.gridExport = figures.gridExport.at(i);
            Double solar = figures.solar.at(i);
            out.solar = heldAtZero(solar);
            out.batteryCharge = figures.charge.at(i);
            out.batteryDischarge = figures.discharge.at(i);
            out.home = withSolarHeldAtZero(figures.home.at(i), solar);
            out.cost = figures.cost.at(i);
            out.compensation = figures.compensation.at(i);
            out.unpricedImport = positive(figures.unpricedImport.at(i));
            out.unpricedExport = positive(figures.unpricedExport.at(i));
            out.solarForecast = figures.solarForecast.at(i);
            out.production = figures.production.at(i);
            Instant lo = HistoryMath.max(bucket.start().toInstant(), from);
            Instant hi = HistoryMath.min(bucket.end().toInstant(), end);
            out.saved = hi.isAfter(lo)
                    ? savings(figures, out.gridImport, out.unpricedImport, out.cost, figures.selfConsumedSolar.at(i),
                            figures.selfConsumedValue.at(i, figures.selfConsumedUnknown[i]), lo, hi)
                    : null;
            final int index = i;
            figures.consumers.forEach((id, series) -> {
                Double value = series.at(index);
                if (value != null) {
                    out.consumers.put(id, value);
                }
            });
            dto.buckets.add(out);
        }

        EnergyHistoryTotalsDTO totals = dto.totals;
        totals.gridImport = figures.gridImport.total();
        totals.gridExport = figures.gridExport.total();
        Double solarTotal = figures.solar.total();
        totals.solar = heldAtZero(solarTotal);
        totals.production = figures.production.total();
        totals.batteryCharge = figures.charge.total();
        totals.batteryDischarge = figures.discharge.total();
        totals.home = withSolarHeldAtZero(figures.home.total(), solarTotal);
        totals.unpricedImport = positive(figures.unpricedImport.total());
        totals.unpricedExport = positive(figures.unpricedExport.total());
        if (totals.unpricedImport != null) {
            warnings.add(kilowattHours(totals.unpricedImport) + " bought before prices were available has no cost");
        }
        if (totals.unpricedExport != null) {
            warnings.add(
                    kilowattHours(totals.unpricedExport) + " sold before prices were available has no compensation");
        }
        totals.solarForecast = figures.solarForecast.total();
        totals.cost = figures.cost.total();
        totals.compensation = figures.compensation.total();
        figures.consumers.forEach((id, series) -> {
            Double value = series.total();
            if (value != null) {
                totals.consumers.put(id, value);
            }
        });
        boolean anyUnknown = false;
        for (boolean unknown : figures.selfConsumedUnknown) {
            anyUnknown |= unknown;
        }
        totals.saved = end.isAfter(from) ? savings(figures, totals.gridImport, totals.unpricedImport, totals.cost,
                figures.selfConsumedSolar.total(), anyUnknown ? null : figures.selfConsumedValue.total(), from, end)
                : null;
        dto.savingsBasis.put(EnergyHistorySavingsDTO.LOAD_SHIFTING, LOAD_SHIFTING_BASIS);
        dto.savingsBasis.put(EnergyHistorySavingsDTO.SELF_CONSUMPTION, SELF_CONSUMPTION_BASIS);
        dto.savingsBasis.put(EnergyHistorySavingsDTO.TOTAL, TOTAL_BASIS);
        totals.selfSufficiency = share(totals.home, totals.gridImport);
        totals.selfConsumption = share(totals.solar, totals.gridExport);

        dto.solarForecast = forecast.solarForecast(from, to);
        dto.warnings = warnings.messages;
        return dto;
    }

    /**
     * Works out what a period saved, or {@code null} when nothing can be: load shifting needs the cost, the import and
     * a price for part of the period, the self-consumption value comes worked out per hour.
     */
    static @Nullable EnergyHistorySavingsDTO savings(HistoryFigures figures, @Nullable Double gridImport,
            @Nullable Double unpricedImport, @Nullable Double cost, @Nullable Double selfConsumedSolar,
            @Nullable Double selfConsumedValue, Instant lo, Instant hi) {
        EnergyHistorySavingsDTO saved = new EnergyHistorySavingsDTO();
        HistoryPrices setup = figures.prices;
        if (setup != null && setup.consumption().isPresent() && gridImport != null && cost != null) {
            double[] mean = HistoryPrices.pricedMean(setup.consumption().get().values().slots(), lo, hi);
            if (mean[1] > 0) {
                double priced = Math.max(0, gridImport - (unpricedImport == null ? 0 : unpricedImport));
                saved.averageImportPrice = HistoryMath.round(mean[0]);
                saved.pricedImport = HistoryMath.round(priced);
                saved.loadShifting = HistoryMath.round(mean[0] * priced - cost);
            }
        }
        saved.selfConsumedSolar = selfConsumedSolar;
        saved.selfConsumption = selfConsumedValue;
        if (saved.loadShifting != null && saved.selfConsumption != null) {
            saved.total = HistoryMath.round(saved.loadShifting + saved.selfConsumption);
        }
        if (saved.loadShifting == null && saved.selfConsumption == null && saved.selfConsumedSolar == null) {
            return null;
        }
        return saved;
    }

    /** Holds a solar figure at zero: the inverter's own draw can take a bucket below it, the energy cannot. */
    private static @Nullable Double heldAtZero(@Nullable Double solar) {
        if (solar == null) {
            return null;
        }
        return Math.max(0, solar);
    }

    /**
     * Returns the home load for a bucket whose solar figure is held at zero. The load is made of the other sources and
     * the signed solar; what the inverter drew beyond what it produced is load too, so that the figures shown add up.
     */
    private static @Nullable Double withSolarHeldAtZero(@Nullable Double home, @Nullable Double solar) {
        if (home == null || solar == null || solar >= 0) {
            return home;
        }
        return HistoryMath.round(home - solar);
    }

    private static @Nullable Double positive(@Nullable Double value) {
        if (value == null || value <= 0) {
            return null;
        }
        return value;
    }

    private static String kilowattHours(double value) {
        return String.format(Locale.ROOT, "%.2f kWh", value);
    }

    /** Returns the share of the total that did not come from or go to the grid, or {@code null} if undefined. */
    private static @Nullable Double share(@Nullable Double total, @Nullable Double viaGrid) {
        if (total == null || viaGrid == null || total <= 0) {
            return null;
        }
        return HistoryMath.round(Math.min(1, Math.max(0, 1 - viaGrid / total)));
    }

    static String iso(ZonedDateTime time) {
        return DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(time);
    }
}
