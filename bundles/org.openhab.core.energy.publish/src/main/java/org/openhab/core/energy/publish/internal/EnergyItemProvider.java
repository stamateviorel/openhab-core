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
package org.openhab.core.energy.publish.internal;

import java.util.Collection;
import java.util.List;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.common.registry.AbstractProvider;
import org.openhab.core.energy.publish.EnergyItems;
import org.openhab.core.items.Item;
import org.openhab.core.items.ItemProvider;
import org.openhab.core.library.items.StringItem;
import org.openhab.core.library.types.StringType;
import org.osgi.service.component.annotations.Component;

/**
 * Supplies the two status Items, each carrying {@link EnergyItems#AWAITING_FIRST_CYCLE} until a cycle is reported.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
@Component(immediate = true, service = ItemProvider.class)
public class EnergyItemProvider extends AbstractProvider<Item> implements ItemProvider {

    private final List<Item> items = List.of(awaiting(EnergyItems.ENGINE_STATUS), awaiting(EnergyItems.CURRENT_LEVEL));

    @Override
    public Collection<Item> getAll() {
        return items;
    }

    private static StringItem awaiting(String name) {
        StringItem item = new StringItem(name);
        item.setState(new StringType(EnergyItems.AWAITING_FIRST_CYCLE));
        return item;
    }
}
