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
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentSkipListMap;

import javax.measure.Unit;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.energy.EnergyConstants;
import org.openhab.core.energy.forecast.ForecastPlaneCondition;
import org.openhab.core.energy.forecast.ForecastRole;
import org.openhab.core.energy.forecast.ForecastSeries;
import org.openhab.core.energy.window.SeriesSense;
import org.openhab.core.energy.window.Slot;
import org.openhab.core.energy.window.SlotSeries;
import org.openhab.core.items.Item;
import org.openhab.core.items.ItemNotFoundException;
import org.openhab.core.items.ItemRegistry;
import org.openhab.core.library.types.QuantityType;
import org.openhab.core.persistence.FilterCriteria;
import org.openhab.core.persistence.HistoricItem;
import org.openhab.core.persistence.ModifiablePersistenceService;
import org.openhab.core.persistence.PersistenceService;
import org.openhab.core.persistence.PersistenceServiceRegistry;
import org.openhab.core.persistence.QueryablePersistenceService;
import org.openhab.core.types.State;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.ConfigurationPolicy;
import org.osgi.service.component.annotations.Modified;
import org.osgi.service.component.annotations.Reference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The layered prediction series on top of a {@link ModifiablePersistenceService}. It writes history only, only to
 * Items the site named, and only what a caller handed it. Reading needs no more than a
 * {@link QueryablePersistenceService}. The layer ledger is held in memory, so after a restart an entry's layer is
 * unknown and it takes part in no collision.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
@Component(immediate = true, service = LayeredPredictionStore.class, configurationPid = EnergyConstants.FORECAST_CONFIGURATION_PID, configurationPolicy = ConfigurationPolicy.OPTIONAL)
public class PersistenceLayeredStore implements LayeredPredictionStore {

    private static final int PAGE_SIZE = 100_000;

    /** How far before a range {@link #readConfigured} looks for the value in force at its start. */
    private static final Duration LOOK_BACK = Duration.ofHours(6);

    /** What the ledger remembers per Item: entries older than this, and beyond the cap, can no longer collide. */
    static final Duration LEDGER_RETENTION = Duration.ofDays(14);
    static final int LEDGER_MAX_ENTRIES = 20_000;

    private final Logger logger = LoggerFactory.getLogger(PersistenceLayeredStore.class);

    private final ItemRegistry itemRegistry;
    private final PersistenceServiceRegistry persistenceServiceRegistry;
    private final Map<String, NavigableMap<Instant, LayeredEntry>> ledger = new ConcurrentHashMap<>();
    private final Map<String, Instant> lastWriteAt = new ConcurrentHashMap<>();
    private final Clock clock;

    private volatile StoreConfiguration configuration = StoreConfiguration.defaults();

    @Activate
    public PersistenceLayeredStore(final @Reference ItemRegistry itemRegistry,
            final @Reference PersistenceServiceRegistry persistenceServiceRegistry, Map<String, Object> properties) {
        this(itemRegistry, persistenceServiceRegistry, Clock.systemUTC(), properties);
    }

    PersistenceLayeredStore(ItemRegistry itemRegistry, PersistenceServiceRegistry persistenceServiceRegistry,
            Clock clock, Map<String, Object> properties) {
        this.itemRegistry = itemRegistry;
        this.persistenceServiceRegistry = persistenceServiceRegistry;
        this.clock = clock;
        modified(properties);
    }

    @Modified
    public void modified(Map<String, Object> properties) {
        configuration = StoreConfiguration.fromProperties(properties,
                rejected -> logger.warn("Energy forecast storage configuration: {}", rejected));
    }

    @Override
    public LayeredWriteReport apply(String itemName, SeriesLayer layer, ForecastSeries series) {
        Set<ForecastPlaneCondition> conditions = EnumSet.noneOf(ForecastPlaneCondition.class);
        @Nullable
        ModifiablePersistenceService service = modifiableService(conditions);
        @Nullable
        Item item = item(itemName, conditions);
        if (service == null || item == null) {
            return LayeredWriteReport.refused(conditions);
        }
        LayeredWritePolicy policy = configuration.writePolicy();
        List<LayeredEntry> incoming = entriesOf(series, layer);
        LayeredWritePlan plan = LayeredSeriesResolver.resolve(rememberedEntries(itemName, incoming), incoming, policy,
                configuration.layerPrecedence());
        conditions.addAll(plan.conditions());

        int written = write(service, item, itemName, series.unit(), plan.entries());

        int constrained = 0;
        if (!plan.constraints().isEmpty()) {
            Optional<String> capItem = configuration.capItemOf(itemName);
            if (capItem.isEmpty()) {
                conditions.add(ForecastPlaneCondition.CAP_SERIES_UNCONFIGURED);
                logger.warn(
                        "Caps are kept out of the prediction on this site, but no constraint series is configured for '{}', so {} cap entries were dropped",
                        itemName, plan.constraints().size());
            } else {
                @Nullable
                Item constraintItem = item(capItem.get(), conditions);
                if (constraintItem != null) {
                    constrained = write(service, constraintItem, capItem.get(), series.unit(), plan.constraints());
                }
            }
        }
        if (!plan.collisions().isEmpty()) {
            logger.warn("A {} write met {} entries another layer had written on '{}'; the site's policy is {}",
                    layer.id(), plan.collisions().size(), itemName,
                    policy == null ? "unset, so the newest write wins and the older value is gone" : policy.id());
        }
        return new LayeredWriteReport(written, constrained, plan.refused().size(), plan.collisions(), conditions);
    }

    @Override
    public Optional<ForecastSeries> read(String itemName, ForecastRole role, Instant from, @Nullable Instant to) {
        @Nullable
        QueryablePersistenceService service = queryableService();
        if (service == null) {
            return Optional.empty();
        }
        Optional<SlotSeries> prediction = query(service, itemName, role, from, to);
        if (prediction.isEmpty()) {
            return Optional.empty();
        }
        SlotSeries values = prediction.get();
        if (configuration.writePolicy() == LayeredWritePolicy.CAP_COMPOSED_AT_READ_TIME) {
            Optional<String> capItem = configuration.capItemOf(itemName);
            if (capItem.isPresent()) {
                Optional<SlotSeries> cap = query(service, capItem.get(), role, from, to);
                if (cap.isPresent()) {
                    values = LayeredSeriesResolver.composeCap(values, cap.get());
                }
            }
        }
        return Optional.of(new ForecastSeries(role, itemName, role.canonicalUnit(), newestRun(itemName), values));
    }

    @Override
    public Optional<ForecastSeries> readConfigured(ForecastRole role, Instant from, Instant to) {
        String itemName = configuration.seriesItems().get(role);
        if (itemName == null) {
            return Optional.empty();
        }
        // a value holds until the next one, so the one in force at 'from' was written before it
        return read(itemName, role, from.minus(LOOK_BACK), to);
    }

    @Override
    public boolean isConfigured(ForecastRole role) {
        return configuration.seriesItems().containsKey(role);
    }

    /** The remembered entries a write can collide with: those inside the span it writes, not the whole ledger. */
    private List<LayeredEntry> rememberedEntries(String itemName, List<LayeredEntry> incoming) {
        NavigableMap<Instant, LayeredEntry> remembered = ledger.get(itemName);
        if (remembered == null || incoming.isEmpty()) {
            return List.of();
        }
        Instant first = incoming.stream().map(LayeredEntry::timestamp).min(Comparator.naturalOrder()).orElseThrow();
        Instant last = incoming.stream().map(LayeredEntry::timestamp).max(Comparator.naturalOrder()).orElseThrow();
        return new ArrayList<>(remembered.subMap(first, true, last, true).values());
    }

    private int write(ModifiablePersistenceService service, Item item, String itemName, Unit<?> unit,
            List<LayeredEntry> entries) {
        NavigableMap<Instant, LayeredEntry> remembered = Objects
                .requireNonNull(ledger.computeIfAbsent(itemName, name -> new ConcurrentSkipListMap<>()));
        int written = 0;
        for (LayeredEntry entry : entries) {
            State state = new QuantityType<>(entry.value(), unit);
            try {
                service.store(item, ZonedDateTime.ofInstant(entry.timestamp(), ZoneId.systemDefault()), state);
            } catch (RuntimeException e) {
                logger.warn("The persistence service refused the entry of '{}' at {}: {}", itemName, entry.timestamp(),
                        e.getMessage());
                continue;
            }
            remembered.put(entry.timestamp(), entry);
            written++;
        }
        prune(remembered);
        if (written > 0) {
            lastWriteAt.put(itemName, clock.instant());
        }
        return written;
    }

    /** Returns how many entries the ledger remembers of an Item. */
    int rememberedCount(String itemName) {
        NavigableMap<Instant, LayeredEntry> remembered = ledger.get(itemName);
        return remembered == null ? 0 : remembered.size();
    }

    /** Keeps the ledger of one Item bounded in age and size. */
    private void prune(NavigableMap<Instant, LayeredEntry> remembered) {
        remembered.headMap(clock.instant().minus(LEDGER_RETENTION)).clear();
        while (remembered.size() > LEDGER_MAX_ENTRIES) {
            remembered.pollFirstEntry();
        }
    }

    private Optional<SlotSeries> query(QueryablePersistenceService service, String itemName, ForecastRole role,
            Instant from, @Nullable Instant to) {
        FilterCriteria filter = new FilterCriteria().setItemName(itemName)
                .setBeginDate(ZonedDateTime.ofInstant(from, ZoneId.systemDefault()))
                .setOrdering(FilterCriteria.Ordering.ASCENDING).setPageSize(PAGE_SIZE);
        if (to != null) {
            filter.setEndDate(ZonedDateTime.ofInstant(to, ZoneId.systemDefault()));
        }
        List<HistoricItem> history = new ArrayList<>();
        service.query(filter).forEach(history::add);
        if (history.isEmpty()) {
            return Optional.empty();
        }
        Unit<?> unit = role.canonicalUnit();
        SeriesSense sense = role.defaultSense();
        List<Slot> slots = new ArrayList<>(history.size());
        for (int i = 0; i < history.size(); i++) {
            Instant start = history.get(i).getInstant();
            Instant end = i + 1 < history.size() ? history.get(i + 1).getInstant() : end(start, slots);
            @Nullable
            Double value = ForecastTimeSeries.valueOf(history.get(i).getState(), unit);
            if (value == null) {
                logger.debug("Ignoring a stored value of '{}' at {} that carries no number in {}", itemName, start,
                        unit);
                continue;
            }
            if (end.isAfter(start)) {
                slots.add(new Slot(start, end, value));
            }
        }
        return slots.isEmpty() ? Optional.empty() : Optional.of(new SlotSeries(slots, sense));
    }

    /** The last entry's end, which storage does not carry: the width of the entry before it, or an hour. */
    private static Instant end(Instant start, List<Slot> sofar) {
        Duration width = sofar.isEmpty() ? Duration.ofHours(1) : sofar.getLast().duration();
        return start.plus(width);
    }

    /** When this framework last wrote to a series; the epoch when it has not since startup. */
    private Instant newestRun(String itemName) {
        Instant written = lastWriteAt.getOrDefault(itemName, Instant.EPOCH);
        // a binding that persists its own forecast writes past this store; the Item's last update is its run
        @Nullable
        Item item = itemRegistry.get(itemName);
        @Nullable
        ZonedDateTime updated = item == null ? null : item.getLastStateUpdate();
        return updated != null && updated.toInstant().isAfter(written) ? updated.toInstant() : written;
    }

    private static List<LayeredEntry> entriesOf(ForecastSeries series, SeriesLayer layer) {
        List<LayeredEntry> entries = new ArrayList<>(series.size());
        for (Slot slot : series.values().slots()) {
            entries.add(new LayeredEntry(slot.start(), slot.value(), layer));
        }
        return List.copyOf(entries);
    }

    private @Nullable PersistenceService service() {
        @Nullable
        String serviceId = configuration.persistenceServiceId();
        @Nullable
        PersistenceService service = serviceId == null ? persistenceServiceRegistry.getDefault()
                : persistenceServiceRegistry.get(serviceId);
        if (service == null) {
            logger.debug("The persistence service '{}' for the layered prediction series is not running yet",
                    serviceId == null ? persistenceServiceRegistry.getDefaultId() : serviceId);
        }
        return service;
    }

    private @Nullable QueryablePersistenceService queryableService() {
        @Nullable
        PersistenceService service = service();
        if (service instanceof QueryablePersistenceService queryable) {
            return queryable;
        }
        if (service != null) {
            logger.warn("A prediction series cannot be read from the persistence service '{}': it cannot be queried",
                    service.getId());
        }
        return null;
    }

    private @Nullable ModifiablePersistenceService modifiableService(Set<ForecastPlaneCondition> conditions) {
        @Nullable
        PersistenceService service = service();
        if (service instanceof ModifiablePersistenceService modifiable) {
            return modifiable;
        }
        if (service == null) {
            conditions.add(ForecastPlaneCondition.PERSISTENCE_UNAVAILABLE);
            return null;
        }
        conditions.add(ForecastPlaneCondition.PERSISTENCE_NOT_MODIFIABLE);
        logger.warn(
                "A layered prediction series needs a persistence service that can modify what it stored; '{}' cannot, so nothing was written",
                service.getId());
        return null;
    }

    private @Nullable Item item(String itemName, Set<ForecastPlaneCondition> conditions) {
        try {
            return itemRegistry.getItem(itemName);
        } catch (ItemNotFoundException e) {
            conditions.add(ForecastPlaneCondition.ITEM_UNRESOLVED);
            logger.warn("The prediction series is configured on '{}', which is not an Item", itemName);
            return null;
        }
    }
}
