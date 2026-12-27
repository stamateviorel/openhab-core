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

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.openhab.core.common.registry.Provider;
import org.openhab.core.common.registry.ProviderChangeListener;
import org.openhab.core.items.Item;
import org.openhab.core.library.items.StringItem;

/**
 * The two status Items installing this package brings with it.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class EnergyItemProviderTest {

    private static EnergyItemProvider enabled() {
        return new EnergyItemProvider(EnergyTexts.english(), Map.of(EnergyItemProvider.CONFIG_ENABLED, true));
    }

    @Test
    public void nothingIsProvidedUnlessTheSiteSwitchesTheItemsOn() {
        assertThat(new EnergyItemProvider().getAll(), is(empty()));
        assertThat(new EnergyItemProvider(EnergyTexts.english(), Map.of(EnergyItemProvider.CONFIG_ENABLED, false))
                .getAll(), is(empty()));
    }

    @Test
    public void switchingTheItemsOnAndOffTellsTheRegistry() {
        EnergyItemProvider provider = new EnergyItemProvider();
        List<String> added = new ArrayList<>();
        List<String> removed = new ArrayList<>();
        provider.addProviderChangeListener(new ProviderChangeListener<>() {
            @Override
            public void added(Provider<Item> provider, Item element) {
                added.add(element.getName());
            }

            @Override
            public void removed(Provider<Item> provider, Item element) {
                removed.add(element.getName());
            }

            @Override
            public void updated(Provider<Item> provider, Item oldelement, Item element) {
            }
        });

        provider.modified(Map.of(EnergyItemProvider.CONFIG_ENABLED, true));
        provider.modified(Map.of(EnergyItemProvider.CONFIG_ENABLED, true));
        assertThat(added, containsInAnyOrder(EnergyItems.ENGINE_STATUS, EnergyItems.CURRENT_LEVEL));
        assertThat(provider.getAll(), hasSize(2));

        provider.modified(Map.of(EnergyItemProvider.CONFIG_ENABLED, false));
        assertThat(removed, containsInAnyOrder(EnergyItems.ENGINE_STATUS, EnergyItems.CURRENT_LEVEL));
        assertThat(provider.getAll(), is(empty()));
    }

    @Test
    public void theItemsHaveALabelAndACategory() {
        for (Item item : enabled().getAll()) {
            assertThat(item.getLabel(), is(not(emptyOrNullString())));
            assertThat(item.getCategory(), is("energy"));
        }
    }

    @Test
    public void theBundleProvidesExactlyTheTwoItemsItDocuments() {
        Collection<Item> items = enabled().getAll();

        assertThat(items.stream().map(Item::getName).toList(),
                containsInAnyOrder(EnergyItems.ENGINE_STATUS, EnergyItems.CURRENT_LEVEL));
        for (Item item : items) {
            assertThat(item, is(instanceOf(StringItem.class)));
        }
    }

    @Test
    public void bothItemsSayThatNothingHasBeenReportedYet() {
        Collection<Item> items = enabled().getAll();

        for (Item item : items) {
            assertThat(item.getState().toString(), is(EnergyItems.AWAITING_FIRST_CYCLE));
        }
    }

    @Test
    public void theSameItemsComeBackEveryTime() {
        EnergyItemProvider provider = enabled();

        assertThat(provider.getAll(), is(sameInstance(provider.getAll())));
    }
}
