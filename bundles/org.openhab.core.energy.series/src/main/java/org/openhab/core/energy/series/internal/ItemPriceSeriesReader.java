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
package org.openhab.core.energy.series.internal;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.concurrent.ConcurrentHashMap;

import javax.measure.Unit;
import javax.measure.quantity.Energy;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.energy.price.EnergyPriceSeries;
import org.openhab.core.energy.price.EnergyPriceUnits;
import org.openhab.core.energy.price.PriceDirection;
import org.openhab.core.energy.window.Slot;
import org.openhab.core.energy.window.SlotSeries;
import org.openhab.core.library.dimension.Currency;
import org.openhab.core.library.types.DecimalType;
import org.openhab.core.library.types.QuantityType;
import org.openhab.core.library.unit.Units;
import org.openhab.core.persistence.FilterCriteria;
import org.openhab.core.persistence.HistoricItem;
import org.openhab.core.persistence.PersistenceService;
import org.openhab.core.persistence.PersistenceServiceRegistry;
import org.openhab.core.persistence.QueryablePersistenceService;
import org.openhab.core.types.State;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Reads the price series an Item carries out of persistence: the entry in force now, the future entries and, if asked,
 * a stretch of the past. A slot ends where the next entry starts; the last slot takes the width of the entry before it,
 * so a series of fewer than two entries is refused.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class ItemPriceSeriesReader {

    private final Logger logger = LoggerFactory.getLogger(ItemPriceSeriesReader.class);
    private final PersistenceServiceRegistry persistenceServices;
    private final Map<String, String> unreadable = new ConcurrentHashMap<>();

    public ItemPriceSeriesReader(PersistenceServiceRegistry persistenceServices) {
        this.persistenceServices = persistenceServices;
    }

    /**
     * Reads the prices an Item currently carries.
     *
     * @param itemName the Item the source publishes its prices to
     * @param serviceId the persistence service to read from, or {@code null} for the site's default
     * @param horizon how far ahead to read
     * @param currency the currency the numbers are in, used only when the stored states are plain numbers
     * @param energyUnit the unit of energy the prices are per
     * @param marketZone the market's time zone, which names the delivery day
     * @param direction whether these prices value an imported or an exported kilowatt-hour
     * @param now the moment to read forward from
     * @return the series, or empty when the service cannot be queried or has fewer than two entries
     */
    public Optional<EnergyPriceSeries> read(String itemName, @Nullable String serviceId, Duration horizon,
            Unit<Currency> currency, Unit<Energy> energyUnit, ZoneId marketZone, PriceDirection direction,
            Instant now) {
        return read(itemName, serviceId, Duration.ZERO, horizon, currency, energyUnit, marketZone, direction, now);
    }

    /**
     * Reads the prices an Item carries, from some way back to some way ahead of now.
     *
     * @param lookback how far back to read, so that a cost over a past span can be priced; zero reads from now on
     * @see #read(String, String, Duration, Unit, Unit, ZoneId, PriceDirection, Instant)
     */
    public Optional<EnergyPriceSeries> read(String itemName, @Nullable String serviceId, Duration lookback,
            Duration horizon, Unit<Currency> currency, Unit<Energy> energyUnit, ZoneId marketZone,
            PriceDirection direction, Instant now) {
        Optional<QueryablePersistenceService> service = queryable(serviceId);
        if (service.isEmpty()) {
            return Optional.empty();
        }
        Instant from = now.minus(lookback);
        List<HistoricItem> entries = new ArrayList<>();
        FilterCriteria inForce = new FilterCriteria().setItemName(itemName)
                .setEndDate(ZonedDateTime.ofInstant(from, marketZone)).setOrdering(FilterCriteria.Ordering.DESCENDING)
                .setPageSize(1);
        HistoricItem latest = null;
        for (HistoricItem item : service.get().query(inForce)) {
            if (!item.getInstant().isAfter(from)
                    && (latest == null || item.getInstant().isAfter(latest.getInstant()))) {
                latest = item;
            }
        }
        if (latest != null) {
            entries.add(latest);
        }
        FilterCriteria range = new FilterCriteria().setItemName(itemName)
                .setBeginDate(ZonedDateTime.ofInstant(from, marketZone))
                .setEndDate(ZonedDateTime.ofInstant(now.plus(horizon), marketZone))
                .setOrdering(FilterCriteria.Ordering.ASCENDING);
        service.get().query(range).forEach(item -> {
            if (entries.isEmpty() || item.getInstant().isAfter(entries.getLast().getInstant())) {
                entries.add(item);
            }
        });
        // an entry exactly at the start of the window supersedes the one in force before it
        if (entries.size() > 1 && !entries.get(1).getInstant().isAfter(from)) {
            entries.removeFirst();
        }
        dropStaleLead(itemName, entries);
        if (entries.size() < 2) {
            logger.debug("Item '{}' carries {} future price entries, which is not enough to derive a slot width",
                    itemName, entries.size());
            return Optional.empty();
        }

        List<Slot> slots = new ArrayList<>(entries.size());
        for (int index = 0; index < entries.size(); index++) {
            Optional<Double> value = number(itemName, entries.get(index), currency, energyUnit);
            if (value.isEmpty()) {
                return Optional.empty();
            }
            Instant start = entries.get(index).getInstant();
            Instant end = index + 1 < entries.size() ? entries.get(index + 1).getInstant()
                    : start.plus(Duration.between(entries.get(index - 1).getInstant(), start));
            if (!end.isAfter(start)) {
                logger.warn("Ignoring the future price series of item '{}': two entries share the timestamp {}",
                        itemName, start);
                return Optional.empty();
            }
            slots.add(new Slot(start, end, value.get()));
        }
        return Optional.of(new EnergyPriceSeries(new SlotSeries(slots, direction.sense()), currency, energyUnit,
                marketZone, direction));
    }

    /**
     * Drops the entry in force before the read window when it is so old that its price cannot be taken to still hold:
     * its slot would be much wider than the one after it.
     */
    private void dropStaleLead(String itemName, List<HistoricItem> entries) {
        if (entries.size() < 3) {
            return;
        }
        Duration lead = Duration.between(entries.get(0).getInstant(), entries.get(1).getInstant());
        Duration next = Duration.between(entries.get(1).getInstant(), entries.get(2).getInstant());
        if (lead.compareTo(next.multipliedBy(2)) > 0) {
            logger.debug("Item '{}': the price entry at {} is too old to be taken as still in force", itemName,
                    entries.get(0).getInstant());
            entries.removeFirst();
        }
    }

    private Optional<QueryablePersistenceService> queryable(@Nullable String serviceId) {
        String key = serviceId == null ? "" : serviceId;
        PersistenceService service = serviceId == null ? persistenceServices.getDefault()
                : persistenceServices.get(serviceId);
        if (service == null) {
            report(key, "No persistence service "
                    + (serviceId == null ? "is configured as the default and none" : "called '" + serviceId + "'")
                    + " is installed, so no future price series can be read");
            return Optional.empty();
        }
        if (service instanceof QueryablePersistenceService queryable) {
            String problem = unreadable.put(key, "");
            if (problem != null && !problem.isEmpty()) {
                logger.info("Future price series can be read from persistence service '{}' again", service.getId());
            }
            return Optional.of(queryable);
        }
        report(key, "Persistence service '" + service.getId()
                + "' cannot be queried, so no future price series can be read from it");
        return Optional.empty();
    }

    /** Warns when a problem starts and keeps to debug while it lasts: prices are read every cycle. */
    private void report(String key, String problem) {
        if (problem.equals(unreadable.put(key, problem))) {
            logger.debug("{}", problem);
        } else {
            logger.warn("{}", problem);
        }
    }

    /**
     * Reads a number out of a persisted state. A typed state is converted onto the configured energy unit; a plain
     * number is taken as already in the configured denomination. A different currency is refused, not converted.
     *
     * @param itemName the item being read, for the message
     * @param entry the persisted entry
     * @param currency the currency the series is to be denominated in
     * @param energyUnit the unit of energy the series is to be per
     * @return the number in the configured denomination, or empty when the entry cannot be read as one
     */
    private Optional<Double> number(String itemName, HistoricItem entry, Unit<Currency> currency,
            Unit<Energy> energyUnit) {
        State state = entry.getState();
        if (state instanceof QuantityType<?> quantity) {
            Unit<?> stateUnit = quantity.getUnit();
            if (Units.ONE.equals(stateUnit)) {
                return Optional.of(quantity.doubleValue());
            }
            OptionalDouble factor = EnergyPriceUnits.denominatorFactorFrom(stateUnit, currency, energyUnit);
            if (factor.isEmpty()) {
                logger.warn(
                        "Ignoring the future price series of item '{}': the entry at {} is denominated in {} but the "
                                + "source is configured as {} per {}, and this plane does not convert between "
                                + "currencies",
                        itemName, entry.getInstant(), stateUnit, currency.getName(), energyUnit);
                return Optional.empty();
            }
            return Optional.of(quantity.doubleValue() * factor.getAsDouble());
        }
        if (state instanceof DecimalType decimal) {
            return Optional.of(decimal.doubleValue());
        }
        logger.warn("Ignoring the future price series of item '{}': the entry at {} is {}, which is not a number",
                itemName, entry.getInstant(), state);
        return Optional.empty();
    }
}
