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
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.energy.forecast.ForecastRegistry;
import org.openhab.core.energy.forecast.ForecastRole;
import org.openhab.core.energy.forecast.ForecastSeries;
import org.openhab.core.energy.history.dto.SolarForecastSlotDTO;
import org.openhab.core.energy.window.Slot;

/**
 * The solar forecast over a range of the history: what was stored for the past, and the forecast in force now for what
 * it covers.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
final class HistoryForecast {

    private final ZoneId zone;
    private final @Nullable ForecastRegistry forecasts;
    private final @Nullable StoredForecast storedForecast;

    HistoryForecast(ZoneId zone, @Nullable ForecastRegistry forecasts, @Nullable StoredForecast storedForecast) {
        this.zone = zone;
        this.forecasts = forecasts;
        this.storedForecast = storedForecast;
    }

    /** Tells whether an hour that has no forecast figure should have one, so that it is worth integrating again. */
    boolean expectsForecast() {
        StoredForecast reader = storedForecast;
        return reader != null && reader.expected();
    }

    /** Lists the forecast PV production of the range by local hour. */
    @Nullable
    List<SolarForecastSlotDTO> solarForecast(Instant from, Instant to) {
        TreeMap<Instant, Double> hours = new TreeMap<>();
        for (ForecastPiece piece : forecastPieces(from, to)) {
            Instant at = piece.start();
            while (at.isBefore(piece.end())) {
                Instant hourStart = at.atZone(zone).truncatedTo(ChronoUnit.HOURS).toInstant();
                Instant hourEnd = hourStart.atZone(zone).plusHours(1).toInstant();
                ForecastPiece part = piece.within(at, hourEnd);
                if (part != null) {
                    hours.merge(hourStart, part.kilowattHours(), Double::sum);
                }
                at = hourEnd;
            }
        }
        if (hours.isEmpty()) {
            return null;
        }
        List<SolarForecastSlotDTO> slots = new ArrayList<>(hours.size());
        hours.forEach((start, kilowattHours) -> {
            SolarForecastSlotDTO out = new SolarForecastSlotDTO();
            out.start = start.toString();
            out.kWh = HistoryMath.round(kilowattHours);
            slots.add(out);
        });
        return slots;
    }

    /**
     * Returns the forecast PV production over the range as stretches that do not overlap. What is stored supplies the
     * past; the forecast in force now, or the last one when it has ended, supplies what it covers, and what is stored
     * fills in whatever lies outside it, so no stretch is counted twice.
     */
    List<ForecastPiece> forecastPieces(Instant from, Instant to) {
        if (!to.isAfter(from)) {
            return List.of();
        }
        ForecastRegistry registry = forecasts;
        @Nullable
        ForecastSeries live = registry == null ? null
                : registry.getSeries(ForecastRole.SOLAR_PRODUCTION)
                        .or(() -> registry.getLastSeries(ForecastRole.SOLAR_PRODUCTION)).orElse(null);
        StoredForecast reader = storedForecast;
        @Nullable
        ForecastSeries stored = null;
        if (reader != null) {
            try {
                stored = reader.read(from, to).orElse(null);
            } catch (RuntimeException e) {
                stored = null;
            }
        }
        List<ForecastPiece> pieces = new ArrayList<>();
        if (live != null) {
            pieces.addAll(pieces(live, from, to, null, null));
        }
        if (stored != null) {
            pieces.addAll(
                    pieces(stored, from, to, live == null ? null : live.start(), live == null ? null : live.end()));
        }
        pieces.sort((a, b) -> a.start().compareTo(b.start()));
        return pieces;
    }

    /**
     * The energy of a series within the range, leaving out what lies in the {@code skipFrom} to {@code skipTo} span.
     */
    private static List<ForecastPiece> pieces(ForecastSeries series, Instant from, Instant to,
            @Nullable Instant skipFrom, @Nullable Instant skipTo) {
        List<ForecastPiece> pieces = new ArrayList<>();
        for (int i = 0; i < series.size(); i++) {
            Slot slot = series.slotAt(i);
            if (!slot.end().isAfter(from) || !slot.start().isBefore(to)) {
                continue;
            }
            double kilowattHours;
            try {
                kilowattHours = series.energyKilowattHoursAt(i);
            } catch (IllegalStateException e) {
                return List.of();
            }
            ForecastPiece whole = new ForecastPiece(slot.start(), slot.end(), kilowattHours);
            if (skipFrom == null || skipTo == null) {
                add(pieces, whole.within(from, to));
            } else {
                add(pieces, whole.within(from, HistoryMath.min(to, skipFrom)));
                add(pieces, whole.within(HistoryMath.max(from, skipTo), to));
            }
        }
        return pieces;
    }

    private static void add(List<ForecastPiece> pieces, @Nullable ForecastPiece piece) {
        if (piece != null) {
            pieces.add(piece);
        }
    }

    /**
     * Returns the forecast energy in each bucket within {@code from} and {@code end}; a bucket without any has none.
     */
    BucketSeries forecastFigures(List<HistoryBucket> buckets, Instant from, Instant end) {
        BucketSeries series = new BucketSeries(buckets.size());
        if (!end.isAfter(from)) {
            return series;
        }
        List<ForecastPiece> pieces = forecastPieces(from, end);
        int first = 0;
        for (int i = 0; i < buckets.size(); i++) {
            Instant lo = HistoryMath.max(buckets.get(i).start().toInstant(), from);
            Instant hi = HistoryMath.min(buckets.get(i).end().toInstant(), end);
            if (!hi.isAfter(lo)) {
                continue;
            }
            while (first < pieces.size() && !pieces.get(first).end().isAfter(lo)) {
                first++;
            }
            boolean any = false;
            double sum = 0;
            for (int j = first; j < pieces.size() && pieces.get(j).start().isBefore(hi); j++) {
                ForecastPiece part = pieces.get(j).within(lo, hi);
                if (part != null) {
                    sum += part.kilowattHours();
                    any = true;
                }
            }
            if (any) {
                series.add(i, sum);
            }
        }
        return series;
    }
}
