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

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.energy.EnergyConsumer;
import org.openhab.core.energy.EnergyParticipant;
import org.openhab.core.energy.EnergyProvider;
import org.openhab.core.energy.ProviderRole;
import org.openhab.core.energy.history.dto.EnergyHistoryDTO;
import org.openhab.core.energy.history.internal.EnergyHistoryCalculator.Bucket;
import org.openhab.core.energy.history.internal.EnergyHistoryCalculator.Figures;
import org.openhab.core.energy.history.internal.EnergyHistoryCalculator.PriceSetup;
import org.openhab.core.energy.history.internal.EnergyHistoryCalculator.Series;
import org.openhab.core.energy.history.internal.EnergyHistoryCalculator.Warnings;
import org.openhab.core.energy.price.EnergyPriceSeries;
import org.openhab.core.energy.window.Slot;

/**
 * Answers a history request from hours that were integrated once and kept, instead of integrating the persisted
 * values of the whole range again.
 * <p>
 * An hour that has passed does not change, so it is integrated by the {@link EnergyHistoryCalculator} one time and
 * kept in a {@link RollupStore}; a bucket is the sum of its hours. What is computed for a request is the rest: the
 * hour that is still going on, the edges of a range that do not fall on an hour, and a few hours that have not been
 * rolled up yet. When many hours are missing, as after a restart without storage, they are left out and the response
 * says so, and the ones asked for are handed to the {@link RollupWarmer}.
 * <p>
 * A kept hour is used only if it was made from the same declarations of the participants and, for its cost, from the
 * same prices as are in force now.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
class RolledHistory {

    static final int VERSION = 4;

    /** How long after an hour has ended the persisted values of it are taken as complete. */
    static final Duration SETTLE = Duration.ofMinutes(5);

    /** The most hours that are integrated for a request when they should have been rolled up already. */
    static final int INLINE_LIMIT = 48;

    /** How far back an hour without a forecast figure is integrated again. */
    static final Duration FORECAST_RETRY = Duration.ofHours(24);

    private static final String FORECAST_COLUMN = "solarForecast";
    private static final int SECONDS_PER_HOUR = 3600;
    private static final String CONSUMER_PREFIX = "c:";
    private static final List<String> BASE_COLUMNS = List.of("gridImport", "gridExport", "solar", "batteryCharge",
            "batteryDischarge", "home", "cost", "compensation", "unpricedImport", "unpricedExport", "solarForecast");

    private static final Pattern SPANS = Pattern
            .compile("^(.*): \\d+ span\\(s\\) without a known value, the first from .*$");

    private final EnergyHistoryCalculator calculator;
    private final ZoneId zone;
    private final String serviceId;
    private final RollupStore store;
    private final RollupWarmer.Requests requests;

    RolledHistory(EnergyHistoryCalculator calculator, ZoneId zone, String serviceId, RollupStore store,
            RollupWarmer.Requests requests) {
        this.calculator = calculator;
        this.zone = zone;
        this.serviceId = serviceId;
        this.store = store;
        this.requests = requests;
    }

    /** What a participant declares that the figures depend on, and the prices in force. */
    final class Context {

        final Collection<EnergyParticipant> participants;
        final List<String> columns = new ArrayList<>(BASE_COLUMNS);
        final String signature;
        final boolean hasGrid;
        final Warnings setupWarnings = new Warnings();
        final @Nullable PriceSetup setup;
        private final PriceKeys keys;

        Context(Collection<EnergyParticipant> participants) {
            this.participants = participants;
            List<String> lines = new ArrayList<>();
            boolean grid = false;
            for (EnergyParticipant participant : participants) {
                if (participant instanceof EnergyProvider provider && (provider.role() == ProviderRole.GRID
                        || provider.role() == ProviderRole.PV || provider.role() == ProviderRole.BATTERY)) {
                    grid |= provider.role() == ProviderRole.GRID;
                    lines.add("P|" + provider.id() + "|" + provider.itemName() + "|" + provider.role() + "|"
                            + provider.invert() + "|" + provider.meterItemName() + "|"
                            + provider.returnMeterItemName());
                } else if (participant instanceof EnergyConsumer consumer
                        && (consumer.meterItemName() != null || consumer.measureItemName() != null)) {
                    columns.add(CONSUMER_PREFIX + consumer.id());
                    lines.add("C|" + consumer.id() + "|" + consumer.measureItemName() + "|" + consumer.meterItemName());
                }
            }
            lines.sort(Comparator.naturalOrder());
            this.signature = "v" + VERSION + ":"
                    + UUID.nameUUIDFromBytes(String.join("\n", lines).getBytes(StandardCharsets.UTF_8));
            this.hasGrid = grid;
            this.setup = grid ? calculator.priceSetup(setupWarnings) : null;
            this.keys = new PriceKeys(setup);
        }

        /** Returns whether the chunk holds figures that are good for the hour. */
        boolean usable(@Nullable RollupChunk chunk, long hour, Instant now) {
            int index = (int) Math.floorMod(hour, (long) RollupChunk.HOURS);
            return chunk != null && chunk.version == VERSION && chunk.signature.equals(signature)
                    && chunk.present[index] && chunk.priceKeys[index] == keys.at(hour)
                    && !forecastMissing(chunk, index, hour, now);
        }

        /**
         * A recent hour that was rolled up while the forecast could not be read, as in the first moments after a
         * restart, is integrated again; an older one is left as it is, so that an Item that never had a forecast does
         * not cost an integration for every request.
         */
        private boolean forecastMissing(RollupChunk chunk, int index, long hour, Instant now) {
            if (!calculator.expectsForecast()
                    || (hour + 1) * SECONDS_PER_HOUR < now.minus(FORECAST_RETRY).getEpochSecond()) {
                return false;
            }
            int column = chunk.columns.indexOf(FORECAST_COLUMN);
            Double[] row = chunk.values[index];
            return column < 0 || row == null || row[column] == null;
        }
    }

    Context context(Collection<EnergyParticipant> participants) {
        return new Context(participants);
    }

    private static boolean closed(Instant hourEnd, Instant now) {
        return !hourEnd.plus(SETTLE).isAfter(now);
    }

    /** A part of a bucket: a whole hour, or less than one. */
    private record Piece(int bucket, Instant start, Instant end) {

        boolean wholeHour() {
            return start.getNano() == 0 && start.getEpochSecond() % SECONDS_PER_HOUR == 0
                    && end.getEpochSecond() - start.getEpochSecond() == SECONDS_PER_HOUR && end.getNano() == 0;
        }

        long hour() {
            return Math.floorDiv(start.getEpochSecond(), SECONDS_PER_HOUR);
        }
    }

    /**
     * Computes the history of a range. Nothing after {@code now} is counted.
     *
     * @throws IllegalArgumentException as {@link EnergyHistoryCalculator#compute} does
     */
    EnergyHistoryDTO compute(Collection<EnergyParticipant> participants, Instant from, Instant to,
            HistoryInterval interval, Instant now) {
        EnergyHistoryCalculator.validate(from, to, interval);
        List<Bucket> buckets = calculator.buckets(from, to, interval);
        Instant end = to.isAfter(now) ? now : to;
        Context context = new Context(participants);

        List<Piece> pieces = new ArrayList<>();
        for (int i = 0; i < buckets.size(); i++) {
            Instant lo = max(buckets.get(i).start().toInstant(), from);
            Instant hi = min(buckets.get(i).end().toInstant(), end);
            Instant at = lo;
            while (at.isBefore(hi)) {
                long nextHour = (Math.floorDiv(at.getEpochSecond(), SECONDS_PER_HOUR) + 1) * SECONDS_PER_HOUR;
                Instant stop = min(Instant.ofEpochSecond(nextHour), hi);
                pieces.add(new Piece(i, at, stop));
                at = stop;
            }
        }

        Accumulator figures = new Accumulator(context.columns, buckets.size(), context.hasGrid ? context.setup : null);
        Warnings warnings = new Warnings();
        boolean[] pending = new boolean[buckets.size()];
        List<Piece> direct = new ArrayList<>();
        List<Piece> missing = new ArrayList<>();
        for (Piece piece : pieces) {
            if (!piece.wholeHour() || !closed(piece.end(), now)) {
                direct.add(piece);
                continue;
            }
            long day = Math.floorDiv(piece.hour(), (long) RollupChunk.HOURS);
            RollupChunk chunk = store.get(serviceId, day);
            if (context.usable(chunk, piece.hour(), now) && chunk != null) {
                int index = (int) Math.floorMod(piece.hour(), (long) RollupChunk.HOURS);
                figures.add(piece, chunk, index);
                String[] said = chunk.warnings[index];
                if (said != null) {
                    for (String message : said) {
                        warnings.add(message);
                    }
                }
            } else {
                missing.add(piece);
            }
        }
        boolean incomplete = false;
        if (missing.size() <= INLINE_LIMIT) {
            direct.addAll(missing);
            direct.sort((a, b) -> a.start().compareTo(b.start()));
        } else {
            Set<Long> days = new TreeSet<>();
            for (Piece piece : missing) {
                pending[piece.bucket()] = true;
                days.add(Math.floorDiv(piece.hour(), (long) RollupChunk.HOURS));
            }
            incomplete = true;
            requests.request(serviceId, days);
        }

        for (List<Piece> run : runs(direct)) {
            Warnings runWarnings = new Warnings();
            List<Double[]> rows = integrate(context, run, runWarnings);
            for (int i = 0; i < run.size(); i++) {
                figures.add(run.get(i), rows.get(i));
            }
            runWarnings.messages.stream().filter(m -> !runWarnings.setup.contains(m)).map(RolledHistory::normalise)
                    .forEach(warnings::add);
            store(context, run, rows, runWarnings, now);
        }
        context.setupWarnings.messages.forEach(warnings::addSetup);

        Figures out = figures.toFigures(context);
        EnergyHistoryDTO dto = calculator.toDto(participants, out, buckets, from, to, end, interval, warnings);
        dto.incomplete = incomplete;
        for (int i = 0; i < buckets.size(); i++) {
            dto.buckets.get(i).pending = pending[i];
        }
        return dto;
    }

    /** Splits pieces in time order into runs of pieces that touch. */
    private static List<List<Piece>> runs(List<Piece> pieces) {
        List<List<Piece>> runs = new ArrayList<>();
        List<Piece> current = new ArrayList<>();
        for (Piece piece : pieces) {
            if (!current.isEmpty() && !current.get(current.size() - 1).end().equals(piece.start())) {
                runs.add(current);
                current = new ArrayList<>();
            }
            current.add(piece);
        }
        if (!current.isEmpty()) {
            runs.add(current);
        }
        return runs;
    }

    /** Integrates the persisted values over pieces that touch, one row of figures for each. */
    private List<Double[]> integrate(Context context, List<Piece> run, Warnings warnings) {
        List<Bucket> buckets = new ArrayList<>();
        for (Piece piece : run) {
            buckets.add(new Bucket(piece.start().atZone(zone), piece.end().atZone(zone)));
        }
        Instant from = run.get(0).start();
        Instant end = run.get(run.size() - 1).end();
        Figures figures = calculator.figures(context.participants, buckets, from, end, warnings);
        List<Double[]> rows = new ArrayList<>();
        for (int i = 0; i < run.size(); i++) {
            Double[] row = new Double[context.columns.size()];
            for (int column = 0; column < row.length; column++) {
                Series series = series(figures, context.columns.get(column));
                row[column] = series != null && series.has(i) ? series.raw(i) : null;
            }
            rows.add(row);
        }
        return rows;
    }

    private static @Nullable Series series(Figures figures, String column) {
        return switch (column) {
            case "gridImport" -> figures.gridImport;
            case "gridExport" -> figures.gridExport;
            case "solar" -> figures.solar;
            case "batteryCharge" -> figures.charge;
            case "batteryDischarge" -> figures.discharge;
            case "home" -> figures.home;
            case "cost" -> figures.cost;
            case "compensation" -> figures.compensation;
            case "unpricedImport" -> figures.unpricedImport;
            case "unpricedExport" -> figures.unpricedExport;
            case "solarForecast" -> figures.solarForecast;
            default -> figures.consumers.get(column.substring(CONSUMER_PREFIX.length()));
        };
    }

    /** Keeps the rows of the whole hours of a run that have ended, and are not going to change. */
    private void store(Context context, List<Piece> run, List<Double[]> rows, Warnings warnings, Instant now) {
        List<String> kept = new ArrayList<>();
        warnings.messages.stream().filter(m -> !warnings.setup.contains(m)).map(RolledHistory::normalise).forEach(m -> {
            if (!kept.contains(m)) {
                kept.add(m);
            }
        });
        Map<Long, RollupChunk> changed = new HashMap<>();
        for (int i = 0; i < run.size(); i++) {
            Piece piece = run.get(i);
            if (!piece.wholeHour() || !closed(piece.end(), now)) {
                continue;
            }
            long day = Math.floorDiv(piece.hour(), (long) RollupChunk.HOURS);
            RollupChunk chunk = changed.get(day);
            if (chunk == null) {
                chunk = editable(context, day);
                changed.put(day, chunk);
            }
            int index = (int) Math.floorMod(piece.hour(), (long) RollupChunk.HOURS);
            chunk.present[index] = true;
            chunk.priceKeys[index] = context.keys.at(piece.hour());
            chunk.values[index] = round(rows.get(i));
            chunk.warnings[index] = kept.isEmpty() ? null : kept.toArray(String[]::new);
        }
        changed.forEach((day, chunk) -> store.put(serviceId, day, chunk));
    }

    /** Returns a copy of the chunk of the day to add hours to, or an empty one if it cannot be used any more. */
    private RollupChunk editable(Context context, long day) {
        RollupChunk existing = store.get(serviceId, day);
        if (existing != null && existing.version == VERSION && existing.signature.equals(context.signature)) {
            return existing.copy();
        }
        RollupChunk chunk = new RollupChunk();
        chunk.version = VERSION;
        chunk.signature = context.signature;
        chunk.firstHour = day * RollupChunk.HOURS;
        chunk.columns = new ArrayList<>(context.columns);
        return chunk;
    }

    private static Double[] round(Double[] row) {
        Double[] rounded = new Double[row.length];
        for (int i = 0; i < row.length; i++) {
            Double value = row[i];
            rounded[i] = value == null ? null : Math.round(value * 100_000) / 100_000.0;
        }
        return rounded;
    }

    /** The count and the date of the unknown spans differ from one hour to the next, so they are left out. */
    private static String normalise(String message) {
        Matcher matcher = SPANS.matcher(message);
        return matcher.matches() ? matcher.group(1) + ": span(s) without a known value" : message;
    }

    private static Instant max(Instant a, Instant b) {
        return a.isAfter(b) ? a : b;
    }

    private static Instant min(Instant a, Instant b) {
        return a.isBefore(b) ? a : b;
    }

    /** The figures of the buckets, summed from rows and from kept hours. */
    private static final class Accumulator {

        private final List<String> columns;
        private final double[][] sums;
        private final boolean[][] known;
        private final Figures derived;

        Accumulator(List<String> columns, int buckets, @Nullable PriceSetup prices) {
            this.columns = columns;
            this.sums = new double[columns.size()][buckets];
            this.known = new boolean[columns.size()][buckets];
            this.derived = Figures.blank(buckets);
            derived.prices = prices;
        }

        void add(Piece piece, Double[] row) {
            Double[] aligned = new Double[columns.size()];
            System.arraycopy(row, 0, aligned, 0, Math.min(row.length, aligned.length));
            addAligned(piece, aligned);
        }

        void add(Piece piece, RollupChunk chunk, int hour) {
            Double[] row = chunk.values[hour];
            if (row == null) {
                return;
            }
            Double[] aligned = new Double[columns.size()];
            for (int i = 0; i < chunk.columns.size(); i++) {
                int column = columns.indexOf(chunk.columns.get(i));
                if (column >= 0) {
                    aligned[column] = row[i];
                }
            }
            addAligned(piece, aligned);
        }

        /*
         * Solar is held at zero per hour, not per bucket, so that a day is the sum of its hours: the inverter's own
         * draw at night would otherwise be netted against the day's production but not against an hour's.
         */
        private void addAligned(Piece piece, Double[] row) {
            int bucket = piece.bucket();
            int solar = columns.indexOf("solar");
            int home = columns.indexOf("home");
            if (solar >= 0 && row[solar] instanceof Double produced && produced < 0) {
                if (home >= 0 && row[home] instanceof Double load) {
                    row[home] = load - produced;
                }
                row[solar] = 0.0;
            }
            if (derived.prices != null) {
                int export = columns.indexOf("gridExport");
                // a piece is an hour at most, so the mean price of the hour stands for the price it was used at
                derived.selfConsumed(bucket, solar >= 0 ? row[solar] : null, export >= 0 ? row[export] : null,
                        piece.start(), piece.end(), true);
            }
            for (int i = 0; i < row.length; i++) {
                Double value = row[i];
                if (value != null) {
                    sums[i][bucket] += value;
                    known[i][bucket] = true;
                }
            }
        }

        Figures toFigures(Context context) {
            int size = sums.length == 0 ? 0 : sums[0].length;
            Figures figures = Figures.blank(size);
            for (int column = 0; column < columns.size(); column++) {
                String name = columns.get(column);
                Series series = name.startsWith(CONSUMER_PREFIX) ? new Series(size) : series(figures, name);
                if (series == null) {
                    continue;
                }
                for (int bucket = 0; bucket < size; bucket++) {
                    if (known[column][bucket]) {
                        series.add(bucket, sums[column][bucket]);
                    }
                }
                if (name.startsWith(CONSUMER_PREFIX)) {
                    figures.consumers.put(name.substring(CONSUMER_PREFIX.length()), series);
                }
            }
            PriceSetup setup = context.setup;
            figures.currency = setup == null ? null : setup.currency();
            figures.prices = derived.prices;
            figures.selfConsumedSolar.merge(derived.selfConsumedSolar);
            figures.selfConsumedValue.merge(derived.selfConsumedValue);
            System.arraycopy(derived.selfConsumedUnknown, 0, figures.selfConsumedUnknown, 0,
                    figures.selfConsumedUnknown.length);
            return figures;
        }
    }

    /** Tells whether the prices that cost an hour are the same as when it was rolled up. */
    private static final class PriceKeys {

        private final List<Slot> consumption;
        private final List<Slot> feedIn;
        private final int currency;

        PriceKeys(@Nullable PriceSetup setup) {
            if (setup == null) {
                consumption = List.of();
                feedIn = List.of();
                currency = 0;
            } else {
                consumption = slots(setup.consumption());
                feedIn = slots(setup.feedIn());
                String name = setup.currency();
                currency = name == null ? 1 : name.hashCode();
            }
        }

        private static List<Slot> slots(Optional<EnergyPriceSeries> series) {
            return series.isPresent() ? series.get().values().slots() : List.of();
        }

        int at(long hour) {
            if (consumption.isEmpty() && feedIn.isEmpty()) {
                return currency;
            }
            Instant start = Instant.ofEpochSecond(hour * SECONDS_PER_HOUR);
            Instant end = start.plusSeconds(SECONDS_PER_HOUR);
            return 31 * (31 * currency + hash(consumption, start, end)) + hash(feedIn, start, end);
        }

        private static int hash(List<Slot> slots, Instant start, Instant end) {
            int low = 0;
            int high = slots.size();
            while (low < high) {
                int middle = (low + high) >>> 1;
                if (slots.get(middle).end().isAfter(start)) {
                    high = middle;
                } else {
                    low = middle + 1;
                }
            }
            int hash = 7;
            for (int i = low; i < slots.size() && slots.get(i).start().isBefore(end); i++) {
                hash = 31 * hash + slots.get(i).start().hashCode();
                hash = 31 * hash + slots.get(i).end().hashCode();
                hash = 31 * hash + Double.hashCode(slots.get(i).value());
            }
            return hash;
        }
    }

    /** What the {@link RollupWarmer} needs to fill the hours of the days one at a time. */
    final class Rolling implements RollupWarmer.Rolling {

        private final Context context;

        Rolling(Collection<EnergyParticipant> participants) {
            this.context = new Context(participants);
        }

        /** The hours of the day that have ended and have no usable row, first to last. */
        private List<Long> due(long epochDay, Instant now) {
            RollupChunk chunk = store.get(serviceId, epochDay);
            List<Long> hours = new ArrayList<>();
            for (int i = 0; i < RollupChunk.HOURS; i++) {
                long hour = epochDay * RollupChunk.HOURS + i;
                Instant end = Instant.ofEpochSecond((hour + 1) * SECONDS_PER_HOUR);
                if (closed(end, now) && !context.usable(chunk, hour, now)) {
                    hours.add(hour);
                }
            }
            return hours;
        }

        @Override
        public boolean isDue(long epochDay, Instant now) {
            return !due(epochDay, now).isEmpty();
        }

        @Override
        public boolean isEmpty(long epochDay) {
            RollupChunk chunk = store.get(serviceId, epochDay);
            if (chunk == null || chunk.version != VERSION || !chunk.signature.equals(context.signature)) {
                return false;
            }
            for (boolean present : chunk.present) {
                if (!present) {
                    return false;
                }
            }
            return !chunk.hasFigures();
        }

        @Override
        public void roll(long epochDay, Instant now) {
            List<Long> hours = due(epochDay, now);
            if (hours.isEmpty()) {
                return;
            }
            List<Piece> run = new ArrayList<>();
            for (long hour = hours.get(0); hour <= hours.get(hours.size() - 1); hour++) {
                Instant start = Instant.ofEpochSecond(hour * SECONDS_PER_HOUR);
                run.add(new Piece(run.size(), start, start.plusSeconds(SECONDS_PER_HOUR)));
            }
            Warnings warnings = new Warnings();
            List<Double[]> rows = integrate(context, run, warnings);
            store(context, run, rows, warnings, now);
        }
    }

    Rolling rolling(Collection<EnergyParticipant> participants) {
        return new Rolling(participants);
    }
}
