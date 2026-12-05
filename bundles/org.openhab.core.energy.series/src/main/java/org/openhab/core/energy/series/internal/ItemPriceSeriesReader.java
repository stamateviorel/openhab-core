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
import java.util.Optional;
import java.util.OptionalDouble;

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
 * Reads the future price series an Item carries out of persistence. A slot ends where the next entry starts; the last
 * slot takes the width of the entry before it, so a series of fewer than two entries is refused.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class ItemPriceSeriesReader {

    private final Logger logger = LoggerFactory.getLogger(ItemPriceSeriesReader.class);
    private final PersistenceServiceRegistry persistenceServices;

    public ItemPriceSeriesReader(PersistenceServiceRegistry persistenceServices) {
        this.persistenceServices = persistenceServices;
    }

    /**
     * Reads the future prices an Item currently carries.
     *
     * @param itemName the Item the source publishes its prices to
     * @param serviceId the persistence service to read from, or {@code null} for the site's default
     * @param horizon how far ahead to read
     * @param currency the currency the numbers are in, used only when the stored states are plain numbers
     * @param energyUnit the unit of energy the prices are per
     * @param marketZone the market's time zone, which names the delivery day
     * @param direction whether these prices value an imported or an exported kilowatt-hour
     * @param now the moment to read forward from
     * @return the series, or empty when the service cannot be queried or has fewer than two future entries
     */
    public Optional<EnergyPriceSeries> read(String itemName, @Nullable String serviceId, Duration horizon,
            Unit<Currency> currency, Unit<Energy> energyUnit, ZoneId marketZone, PriceDirection direction,
            Instant now) {
        Optional<QueryablePersistenceService> service = queryable(serviceId);
        if (service.isEmpty()) {
            return Optional.empty();
        }
        FilterCriteria criteria = new FilterCriteria().setItemName(itemName)
                .setBeginDate(ZonedDateTime.ofInstant(now, marketZone))
                .setEndDate(ZonedDateTime.ofInstant(now.plus(horizon), marketZone))
                .setOrdering(FilterCriteria.Ordering.ASCENDING);

        List<HistoricItem> entries = new ArrayList<>();
        service.get().query(criteria).forEach(entries::add);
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

    private Optional<QueryablePersistenceService> queryable(@Nullable String serviceId) {
        PersistenceService service = serviceId == null ? persistenceServices.getDefault()
                : persistenceServices.get(serviceId);
        if (service == null) {
            logger.warn("No persistence service {} is installed, so no future price series can be read",
                    serviceId == null ? "is configured as the default and none" : "called '" + serviceId + "'");
            return Optional.empty();
        }
        if (service instanceof QueryablePersistenceService queryable) {
            return Optional.of(queryable);
        }
        logger.warn("Persistence service '{}' cannot be queried, so no future price series can be read from it",
                service.getId());
        return Optional.empty();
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
