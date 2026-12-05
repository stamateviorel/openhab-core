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

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.library.types.DecimalType;
import org.openhab.core.library.types.QuantityType;
import org.openhab.core.library.unit.Units;
import org.openhab.core.persistence.FilterCriteria;
import org.openhab.core.persistence.FilterCriteria.Ordering;
import org.openhab.core.persistence.HistoricItem;
import org.openhab.core.persistence.QueryablePersistenceService;
import org.openhab.core.types.State;

/**
 * A {@link PowerHistory} backed by a persistence service.
 * <p>
 * The service is read a page at a time and the samples are never all in memory: what is returned is bounded by the
 * length of the range, not by how often the Item updated. Over a long range, samples are merged into bins of 1 to 300
 * seconds aligned to the epoch, which no hour, day or month boundary of the site's zone falls inside. A power merges
 * into its time-weighted mean, so the energy it integrates to is kept; a counter keeps its last reading of each bin and
 * every reading that is lower than the one before it, so a reset stays visible.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
class PersistencePowerHistory implements PowerHistory {

    /** The readings asked of the persistence service at a time. */
    static final int PAGE_SIZE = 10_000;

    /** The most readings of one Item taken in for one range, before they are merged. */
    static final long MAX_RAW_SAMPLES = 5_000_000;

    /** The most samples of one Item handed on, after merging. */
    static final int MAX_SAMPLES = 250_000;

    /** The range up to which no merging is needed. */
    private static final long UNMERGED_SECONDS = 100_000;

    private static final long[] BIN_SECONDS = { 1, 5, 15, 60, 300 };

    private final QueryablePersistenceService service;
    private final ZoneId zone;

    PersistencePowerHistory(QueryablePersistenceService service, ZoneId zone) {
        this.service = service;
        this.zone = zone;
    }

    @Override
    public List<PowerSample> read(String itemName, Instant from, Instant to) {
        PowerBinner binner = new PowerBinner(binSeconds(from, to), to, itemName);
        forEach(itemName, from, to, binner::add, () -> binner.barrier(from));
        return binner.finish();
    }

    @Override
    public List<EnergySample> readEnergy(String itemName, Instant from, Instant to) {
        EnergyBinner binner = new EnergyBinner(binSeconds(from, to), itemName);
        forEach(itemName, from, to,
                item -> binner.add(new EnergySample(item.getInstant(), toKilowattHours(item.getState()))),
                binner::barrier);
        return binner.finish();
    }

    /** Returns the width of the bins a range is merged into, or zero when it is short enough to keep as it is. */
    private static long binSeconds(Instant from, Instant to) {
        long span = Math.max(1, Duration.between(from, to).toSeconds());
        for (long bin : BIN_SECONDS) {
            if (span / bin <= UNMERGED_SECONDS) {
                return bin == 1 && span <= UNMERGED_SECONDS ? 0 : bin;
            }
        }
        return BIN_SECONDS[BIN_SECONDS.length - 1];
    }

    /**
     * Feeds the last reading before the range, then every reading in it, in time order, one page at a time.
     *
     * @throws IllegalArgumentException if the Item has more readings in the range than can be taken in
     */
    private void forEach(String itemName, Instant from, Instant to, Consumer<HistoricItem> consumer,
            Runnable afterLead) {
        FilterCriteria before = new FilterCriteria().setItemName(itemName).setEndDate(from.atZone(zone))
                .setOrdering(Ordering.DESCENDING).setPageSize(1);
        for (HistoricItem item : service.query(before)) {
            if (item.getInstant().isBefore(from)) {
                consumer.accept(item);
            }
            break;
        }
        afterLead.run();
        @Nullable
        Instant last = null;
        long raw = 0;
        for (int page = 0;; page++) {
            FilterCriteria range = new FilterCriteria().setItemName(itemName).setBeginDate(from.atZone(zone))
                    .setEndDate(to.atZone(zone)).setOrdering(Ordering.ASCENDING).setPageSize(PAGE_SIZE)
                    .setPageNumber(page);
            int count = 0;
            boolean repeated = false;
            for (HistoricItem item : service.query(range)) {
                Instant time = item.getInstant();
                if (count == 0 && last != null && time.isBefore(last)) {
                    // a service that ignores the page number answers the same readings again
                    repeated = true;
                    break;
                }
                last = time;
                count++;
                if (++raw > MAX_RAW_SAMPLES) {
                    throw new IllegalArgumentException(
                            itemName + " has too many persisted values in the range, use a shorter one");
                }
                consumer.accept(item);
            }
            if (repeated || count < PAGE_SIZE) {
                return;
            }
        }
    }

    private static void checkSize(int size, String what) {
        if (size > MAX_SAMPLES) {
            throw new IllegalArgumentException(what + " has too many values in the range, use a shorter one");
        }
    }

    /** Merges the power readings of a range into bins. */
    private static final class PowerBinner {

        private final long bin;
        private final Instant until;
        private final String itemName;
        private final List<PowerSample> out = new ArrayList<>();

        private @Nullable PowerSample pending;
        private @Nullable Instant groupStart;
        private long groupBin;
        private double wattMillis;
        private long millis;
        private double lastWatts;

        PowerBinner(long bin, Instant until, String itemName) {
            this.bin = bin;
            this.until = until;
            this.itemName = itemName;
        }

        void add(HistoricItem item) {
            PowerSample sample = new PowerSample(item.getInstant(), toWatts(item.getState()));
            PowerSample previous = pending;
            if (previous != null) {
                settle(previous, sample.time());
            }
            pending = sample;
        }

        /** Ends what has been read so far at {@code at}, so that nothing is merged across it. */
        void barrier(Instant at) {
            PowerSample previous = pending;
            if (previous != null) {
                settle(previous, at);
                pending = null;
            }
            flush();
        }

        List<PowerSample> finish() {
            PowerSample previous = pending;
            if (previous != null) {
                settle(previous, until.isAfter(previous.time()) ? until : previous.time());
                pending = null;
            }
            flush();
            checkSize(out.size(), itemName);
            return out;
        }

        private void settle(PowerSample sample, Instant upTo) {
            Double watts = sample.watts();
            if (bin == 0 || watts == null) {
                flush();
                out.add(sample);
                return;
            }
            long sampleBin = Math.floorDiv(sample.time().getEpochSecond(), bin);
            if (groupStart != null && sampleBin != groupBin) {
                flush();
            }
            if (groupStart == null) {
                groupStart = sample.time();
                groupBin = sampleBin;
            }
            long held = Math.max(0, Duration.between(sample.time(), upTo).toMillis());
            wattMillis += watts * held;
            millis += held;
            lastWatts = watts;
        }

        private void flush() {
            Instant start = groupStart;
            if (start != null) {
                out.add(new PowerSample(start, millis > 0 ? wattMillis / millis : lastWatts));
            }
            groupStart = null;
            wattMillis = 0;
            millis = 0;
            checkSize(out.size(), itemName);
        }
    }

    /** Merges the counter readings of a range into bins. */
    private static final class EnergyBinner {

        private final long bin;
        private final String itemName;
        private final List<EnergySample> out = new ArrayList<>();
        private @Nullable EnergySample candidate;
        private double candidateValue;

        EnergyBinner(long bin, String itemName) {
            this.bin = bin;
            this.itemName = itemName;
        }

        void add(EnergySample sample) {
            Double value = sample.kilowattHours();
            EnergySample held = candidate;
            if (bin == 0 || value == null) {
                barrier();
                out.add(sample);
            } else {
                boolean otherBin = held != null && Math.floorDiv(held.time().getEpochSecond(), bin) != Math
                        .floorDiv(sample.time().getEpochSecond(), bin);
                if (held != null && (otherBin || value < candidateValue)) {
                    out.add(held);
                }
                candidate = sample;
                candidateValue = value;
            }
            checkSize(out.size(), itemName);
        }

        void barrier() {
            EnergySample held = candidate;
            if (held != null) {
                out.add(held);
                candidate = null;
            }
        }

        List<EnergySample> finish() {
            barrier();
            return out;
        }
    }

    /**
     * Returns the state as kilowatt-hours, or {@code null} if it is {@code UNDEF}, {@code NULL}, missing or not an
     * energy. A plain number counts as kilowatt-hours.
     */
    static @Nullable Double toKilowattHours(@Nullable State state) {
        Double kilowattHours = null;
        if (state instanceof QuantityType<?> quantity) {
            QuantityType<?> converted = quantity.toUnit(Units.KILOWATT_HOUR);
            kilowattHours = converted == null ? null : converted.doubleValue();
        } else if (state instanceof DecimalType decimal) {
            kilowattHours = decimal.doubleValue();
        }
        return kilowattHours == null || !Double.isFinite(kilowattHours) ? null : kilowattHours;
    }

    /** Returns the state as watts, or {@code null} if it is {@code UNDEF}, {@code NULL}, missing or not a power. */
    static @Nullable Double toWatts(@Nullable State state) {
        Double watts = null;
        if (state instanceof QuantityType<?> quantity) {
            QuantityType<?> converted = quantity.toUnit(Units.WATT);
            watts = converted == null ? null : converted.doubleValue();
        } else if (state instanceof DecimalType decimal) {
            watts = decimal.doubleValue();
        }
        return watts == null || !Double.isFinite(watts) ? null : watts;
    }
}
