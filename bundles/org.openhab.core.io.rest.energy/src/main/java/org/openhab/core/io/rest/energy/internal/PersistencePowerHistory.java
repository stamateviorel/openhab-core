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
package org.openhab.core.io.rest.energy.internal;

import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.persistence.FilterCriteria;
import org.openhab.core.persistence.FilterCriteria.Ordering;
import org.openhab.core.persistence.HistoricItem;
import org.openhab.core.persistence.QueryablePersistenceService;

/**
 * A {@link PowerHistory} backed by a persistence service.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
class PersistencePowerHistory implements PowerHistory {

    private final QueryablePersistenceService service;
    private final ZoneId zone;

    PersistencePowerHistory(QueryablePersistenceService service, ZoneId zone) {
        this.service = service;
        this.zone = zone;
    }

    @Override
    public List<PowerSample> read(String itemName, Instant from, Instant to) {
        return read(itemName, from, to,
                item -> new PowerSample(item.getInstant(), EnergyFlowCalculator.toWatts(item.getState())));
    }

    @Override
    public List<EnergySample> readEnergy(String itemName, Instant from, Instant to) {
        return read(itemName, from, to,
                item -> new EnergySample(item.getInstant(), EnergyFlowCalculator.toKilowattHours(item.getState())));
    }

    private <T> List<T> read(String itemName, Instant from, Instant to, Function<HistoricItem, T> sample) {
        List<HistoricItem> items = new ArrayList<>();
        FilterCriteria before = new FilterCriteria().setItemName(itemName).setEndDate(from.atZone(zone))
                .setOrdering(Ordering.DESCENDING).setPageSize(1);
        for (HistoricItem item : service.query(before)) {
            if (item.getInstant().isBefore(from)) {
                items.add(item);
            }
            break;
        }
        FilterCriteria range = new FilterCriteria().setItemName(itemName).setBeginDate(from.atZone(zone))
                .setEndDate(to.atZone(zone)).setOrdering(Ordering.ASCENDING);
        for (HistoricItem item : service.query(range)) {
            items.add(item);
        }
        items.sort((a, b) -> a.getInstant().compareTo(b.getInstant()));
        return items.stream().map(sample).toList();
    }
}
