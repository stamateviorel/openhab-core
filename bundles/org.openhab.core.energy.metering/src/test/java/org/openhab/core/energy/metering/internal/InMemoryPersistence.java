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
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.items.Item;
import org.openhab.core.persistence.FilterCriteria;
import org.openhab.core.persistence.FilterCriteria.Ordering;
import org.openhab.core.persistence.HistoricItem;
import org.openhab.core.persistence.QueryablePersistenceService;
import org.openhab.core.types.State;

/**
 * A persistence service that keeps what a test stores in it and answers queries the way a real one does.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
final class InMemoryPersistence implements QueryablePersistenceService {

    static final String ID = "memory";

    private final Map<String, TreeMap<Instant, State>> values = new HashMap<>();

    /** How many queries were answered, which is how a test sees what a request costs. */
    int queries;

    InMemoryPersistence put(String itemName, String time, State state) {
        TreeMap<Instant, State> stored = values.get(itemName);
        if (stored == null) {
            stored = new TreeMap<>();
            values.put(itemName, stored);
        }
        stored.put(Instant.parse(time), state);
        return this;
    }

    @Override
    public String getId() {
        return ID;
    }

    @Override
    public String getLabel(@Nullable Locale locale) {
        return ID;
    }

    @Override
    public void store(Item item) {
    }

    @Override
    public void store(Item item, @Nullable String alias) {
    }

    @Override
    public Iterable<HistoricItem> query(FilterCriteria filter) {
        queries++;
        String itemName = filter.getItemName();
        TreeMap<Instant, State> stored = itemName == null ? null : values.get(itemName);
        if (itemName == null || stored == null) {
            return List.of();
        }
        ZonedDateTime begin = filter.getBeginDate();
        ZonedDateTime end = filter.getEndDate();
        List<HistoricItem> found = new ArrayList<>();
        stored.forEach((time, state) -> {
            if ((begin == null || !time.isBefore(begin.toInstant()))
                    && (end == null || !time.isAfter(end.toInstant()))) {
                found.add(new Reading(itemName, time, state));
            }
        });
        Comparator<HistoricItem> order = Comparator.comparing(HistoricItem::getInstant);
        found.sort(filter.getOrdering() == Ordering.DESCENDING ? order.reversed() : order);
        int from = Math.min(found.size(), filter.getPageNumber() * filter.getPageSize());
        int to = (int) Math.min(found.size(), (long) from + filter.getPageSize());
        return found.subList(from, to);
    }

    /**
     * One stored reading.
     *
     * @param getName the Item
     * @param getInstant when it was stored
     * @param getState what was stored
     *
     * @author Stamate Viorel - Initial contribution
     */
    private record Reading(String getName, Instant getInstant, State getState) implements HistoricItem {

        @Override
        public ZonedDateTime getTimestamp() {
            return getInstant.atZone(ZoneOffset.UTC);
        }
    }
}
