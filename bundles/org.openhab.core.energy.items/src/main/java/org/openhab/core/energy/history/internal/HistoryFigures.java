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
import java.util.LinkedHashMap;
import java.util.Map;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;

/**
 * The figures of a list of buckets: each series has one value per bucket.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
final class HistoryFigures {

    final BucketSeries gridImport;
    final BucketSeries gridExport;
    final BucketSeries solar;
    final BucketSeries charge;
    final BucketSeries discharge;
    final BucketSeries home;
    final BucketSeries cost;
    final BucketSeries compensation;
    BucketSeries unpricedImport;
    BucketSeries unpricedExport;
    BucketSeries solarForecast;
    /** What the producers other than PV delivered. */
    BucketSeries production;
    final BucketSeries selfConsumedSolar;
    final BucketSeries selfConsumedValue;
    final boolean[] selfConsumedUnknown;
    final Map<String, BucketSeries> consumers = new LinkedHashMap<>();
    @Nullable
    String currency;
    @Nullable
    HistoryPrices prices;

    HistoryFigures(BucketSeries gridImport, BucketSeries gridExport, BucketSeries solar, BucketSeries charge,
            BucketSeries discharge, BucketSeries home, BucketSeries cost, BucketSeries compensation) {
        this.gridImport = gridImport;
        this.gridExport = gridExport;
        this.solar = solar;
        this.charge = charge;
        this.discharge = discharge;
        this.home = home;
        this.cost = cost;
        this.compensation = compensation;
        this.unpricedImport = new BucketSeries(cost.size());
        this.unpricedExport = new BucketSeries(cost.size());
        this.solarForecast = new BucketSeries(cost.size());
        this.production = new BucketSeries(cost.size());
        this.selfConsumedSolar = new BucketSeries(cost.size());
        this.selfConsumedValue = new BucketSeries(cost.size());
        this.selfConsumedUnknown = new boolean[cost.size()];
    }

    /**
     * Books the solar a stretch of a bucket used on site and what it would have cost to import. Without the solar
     * or the export figure, or a price where solar was used, the bucket's value is unknown. A stretch longer than
     * one price slot is only valued when the price is the same all through, unless {@code anyMean}.
     */
    void selfConsumed(int bucket, @Nullable Double solar, @Nullable Double export, Instant lo, Instant hi,
            boolean anyMean) {
        if (solar == null || export == null) {
            selfConsumedUnknown[bucket] = true;
            return;
        }
        double used = Math.max(0, Math.max(0, solar) - export);
        selfConsumedSolar.add(bucket, used);
        if (used <= 0) {
            selfConsumedValue.add(bucket, 0);
            return;
        }
        HistoryPrices setup = prices;
        double price = setup == null || setup.consumption().isEmpty() ? Double.NaN
                : HistoryPrices.priceOver(setup.consumption().get().values().slots(), lo, hi, anyMean);
        if (Double.isNaN(price)) {
            selfConsumedUnknown[bucket] = true;
        } else {
            selfConsumedValue.add(bucket, used * price);
        }
    }

    static HistoryFigures blank(int size) {
        return new HistoryFigures(new BucketSeries(size), new BucketSeries(size), new BucketSeries(size),
                new BucketSeries(size), new BucketSeries(size), new BucketSeries(size), new BucketSeries(size),
                new BucketSeries(size));
    }
}
