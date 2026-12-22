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
package org.openhab.core.energy.forecast.store.internal;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.energy.forecast.ForecastRole;
import org.openhab.core.energy.forecast.ForecastSeries;
import org.openhab.core.energy.forecast.ForecastSeriesSource;
import org.openhab.core.energy.forecast.store.LayeredPredictionStore;

/**
 * A forecast source backed by an Item's stored future series. It only reads; writing is
 * {@link PersistenceLayeredStore}'s.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class ItemForecastSource implements ForecastSeriesSource {

    /** The ranking core-shipped defaults register at, so that any contributed source outranks it. */
    public static final int CORE_DEFAULT_RANKING = -2;

    private final String itemName;
    private final ForecastRole role;
    private final LayeredPredictionStore store;
    private final Clock clock;
    private final @Nullable Duration horizon;

    /**
     * Creates a source over one Item.
     *
     * @param itemName the Item carrying the series
     * @param role what the series is about
     * @param store the store the series is read through
     * @param clock the clock the read window is anchored on
     * @param horizon how far ahead a read looks, or {@code null} to read everything stored after now
     */
    public ItemForecastSource(String itemName, ForecastRole role, LayeredPredictionStore store, Clock clock,
            @Nullable Duration horizon) {
        this.itemName = itemName;
        this.role = role;
        this.store = store;
        this.clock = clock;
        this.horizon = horizon;
    }

    @Override
    public String getSourceId() {
        return "item:" + itemName;
    }

    @Override
    public ForecastRole getRole() {
        return role;
    }

    @Override
    public Optional<ForecastSeries> getSeries() {
        Instant now = clock.instant();
        // starts an hour back so the slot the site is currently in is included
        Instant from = now.minus(Duration.ofHours(1));
        @Nullable
        Duration declared = horizon;
        return store.read(itemName, role, from, declared == null ? null : now.plus(declared));
    }

    @Override
    public int getServiceRanking() {
        return CORE_DEFAULT_RANKING;
    }
}
