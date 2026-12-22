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
package org.openhab.core.energy.metering.internal;

import java.time.Instant;
import java.time.ZoneId;
import java.util.function.BiConsumer;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.library.types.DecimalType;
import org.openhab.core.library.types.QuantityType;
import org.openhab.core.persistence.FilterCriteria;
import org.openhab.core.persistence.FilterCriteria.Ordering;
import org.openhab.core.persistence.HistoricItem;
import org.openhab.core.persistence.QueryablePersistenceService;
import org.openhab.core.types.State;

/**
 * Reads the meter readings from a persistence service, one page at a time.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
final class PersistenceMeterReadings implements MeterReadings {

    static final int PAGE_SIZE = 10_000;

    /** The most readings of one Item taken in for one request. */
    static final long MAX_SAMPLES = 2_000_000;

    /** How many readings {@link #at} steps back over before it gives up. */
    static final int MAX_LOOK_BACK = 64;

    private static final int LOOK_BACK_PAGE = 16;

    private final QueryablePersistenceService service;
    private final ZoneId zone;

    PersistenceMeterReadings(QueryablePersistenceService service, ZoneId zone) {
        this.service = service;
        this.zone = zone;
    }

    @Override
    public @Nullable State at(String itemName, Instant moment) {
        int seen = 0;
        for (int page = 0; seen < MAX_LOOK_BACK; page++) {
            FilterCriteria before = new FilterCriteria().setItemName(itemName).setEndDate(moment.atZone(zone))
                    .setOrdering(Ordering.DESCENDING).setPageSize(LOOK_BACK_PAGE).setPageNumber(page);
            int count = 0;
            for (HistoricItem item : service.query(before)) {
                count++;
                seen++;
                State state = item.getState();
                if (!item.getInstant().isAfter(moment)
                        && (state instanceof DecimalType || state instanceof QuantityType)) {
                    return state;
                }
                if (seen >= MAX_LOOK_BACK) {
                    return null;
                }
            }
            if (count < LOOK_BACK_PAGE) {
                return null;
            }
        }
        return null;
    }

    @Override
    public @Nullable State firstIn(String itemName, Instant from, Instant to) {
        FilterCriteria first = new FilterCriteria().setItemName(itemName).setBeginDate(from.atZone(zone))
                .setEndDate(to.atZone(zone)).setOrdering(Ordering.ASCENDING).setPageSize(1);
        for (HistoricItem item : service.query(first)) {
            Instant time = item.getInstant();
            return time.isBefore(from) || time.isAfter(to) ? null : item.getState();
        }
        return null;
    }

    @Override
    public void forEach(String itemName, Instant from, Instant to, BiConsumer<Instant, State> consumer) {
        FilterCriteria before = new FilterCriteria().setItemName(itemName).setEndDate(from.atZone(zone))
                .setOrdering(Ordering.DESCENDING).setPageSize(1);
        for (HistoricItem item : service.query(before)) {
            if (item.getInstant().isBefore(from)) {
                consumer.accept(item.getInstant(), item.getState());
            }
            break;
        }
        @Nullable
        Instant last = null;
        long taken = 0;
        for (int page = 0;; page++) {
            FilterCriteria range = new FilterCriteria().setItemName(itemName).setBeginDate(from.atZone(zone))
                    .setEndDate(to.atZone(zone)).setOrdering(Ordering.ASCENDING).setPageSize(PAGE_SIZE)
                    .setPageNumber(page);
            int count = 0;
            for (HistoricItem item : service.query(range)) {
                Instant time = item.getInstant();
                if (count == 0 && last != null && time.isBefore(last)) {
                    // a service that ignores the page number answers the same readings again
                    return;
                }
                last = time;
                count++;
                if (++taken > MAX_SAMPLES) {
                    throw new IllegalArgumentException(
                            itemName + " has too many persisted values in the range, use a shorter one");
                }
                consumer.accept(time, item.getState());
            }
            if (count < PAGE_SIZE) {
                return;
            }
        }
    }
}
