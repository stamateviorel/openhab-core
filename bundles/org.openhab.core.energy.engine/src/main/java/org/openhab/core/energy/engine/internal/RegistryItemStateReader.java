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
package org.openhab.core.energy.engine.internal;

import java.time.Instant;
import java.time.ZonedDateTime;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.items.GroupItem;
import org.openhab.core.items.Item;
import org.openhab.core.items.ItemNotFoundException;
import org.openhab.core.items.ItemRegistry;
import org.openhab.core.persistence.PersistenceItemConfiguration;
import org.openhab.core.persistence.config.PersistenceAllConfig;
import org.openhab.core.persistence.config.PersistenceConfig;
import org.openhab.core.persistence.config.PersistenceGroupConfig;
import org.openhab.core.persistence.config.PersistenceGroupExcludeConfig;
import org.openhab.core.persistence.config.PersistenceItemConfig;
import org.openhab.core.persistence.config.PersistenceItemExcludeConfig;
import org.openhab.core.persistence.registry.PersistenceServiceConfiguration;
import org.openhab.core.persistence.registry.PersistenceServiceConfigurationRegistry;
import org.openhab.core.persistence.strategy.PersistenceStrategy;
import org.openhab.core.types.State;
import org.openhab.core.types.UnDefType;

/**
 * Reads Item states from the {@link ItemRegistry}, and the site's persistence configuration from
 * the {@link PersistenceServiceConfigurationRegistry}. A missing Item and an undefined state are
 * both reported as "no state" rather than as an error: participants are declared on Items that may
 * not exist yet, and the snapshot builder turns the absence into a stale-measurement flag where it
 * matters for safety.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class RegistryItemStateReader implements ItemStateReader {

    private final ItemRegistry itemRegistry;
    private final PersistenceServiceConfigurationRegistry persistenceConfigurations;

    /** Creates the reader. */
    public RegistryItemStateReader(ItemRegistry itemRegistry,
            PersistenceServiceConfigurationRegistry persistenceConfigurations) {
        this.itemRegistry = itemRegistry;
        this.persistenceConfigurations = persistenceConfigurations;
    }

    @Override
    public @Nullable State readState(String itemName) {
        Item item = item(itemName);
        if (item == null) {
            return null;
        }
        State state = item.getState();
        return state instanceof UnDefType ? null : state;
    }

    @Override
    public @Nullable String itemType(String itemName) {
        Item item = item(itemName);
        return item == null ? null : item.getType();
    }

    @Override
    public @Nullable Instant lastUpdate(String itemName) {
        Item item = item(itemName);
        if (item == null) {
            return null;
        }
        ZonedDateTime lastUpdate = item.getLastStateUpdate();
        return lastUpdate == null ? null : lastUpdate.toInstant();
    }

    @Override
    public @Nullable Instant lastChange(String itemName) {
        Item item = item(itemName);
        if (item == null) {
            return null;
        }
        ZonedDateTime lastChange = item.getLastStateChange();
        return lastChange == null ? null : lastChange.toInstant();
    }

    /** Answers whether any configured persistence service restores this Item on startup. */
    @Override
    public HistoryRetention retentionOf(String itemName) {
        Item item = item(itemName);
        if (item == null) {
            return HistoryRetention.UNKNOWN;
        }
        for (PersistenceServiceConfiguration configuration : persistenceConfigurations.getAll()) {
            for (PersistenceItemConfiguration itemConfiguration : configuration.getConfigs()) {
                if (itemConfiguration.strategies().contains(PersistenceStrategy.Globals.RESTORE)
                        && appliesTo(itemConfiguration, item)) {
                    return HistoryRetention.KEPT;
                }
            }
        }
        return HistoryRetention.NOT_KEPT;
    }

    /**
     * Tells whether one persistence item configuration covers an Item, following core's own
     * matching rules: an explicit exclusion wins over everything, a catch-all or a name match or
     * membership of a named group includes.
     */
    private boolean appliesTo(PersistenceItemConfiguration itemConfiguration, Item item) {
        boolean applies = false;
        for (PersistenceConfig entry : itemConfiguration.items()) {
            switch (entry) {
                case PersistenceAllConfig all -> applies = true;
                case PersistenceItemConfig named -> applies |= item.getName().equals(named.getItem());
                case PersistenceItemExcludeConfig excluded -> {
                    if (item.getName().equals(excluded.getItem())) {
                        return false;
                    }
                }
                case PersistenceGroupConfig group -> applies |= isMemberOf(item, group.getGroup());
                case PersistenceGroupExcludeConfig excluded -> {
                    if (isMemberOf(item, excluded.getGroup())) {
                        return false;
                    }
                }
                default -> {
                    // an entry kind this bundle does not know about neither includes nor excludes
                }
            }
        }
        return applies;
    }

    private boolean isMemberOf(Item item, String groupName) {
        Item group = item(groupName);
        return group instanceof GroupItem members && members.getAllStateMembers().contains(item);
    }

    private @Nullable Item item(String itemName) {
        try {
            return itemRegistry.getItem(itemName);
        } catch (ItemNotFoundException e) {
            return null;
        }
    }
}
