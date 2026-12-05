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
import java.util.Map;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.common.registry.AbstractProvider;
import org.openhab.core.config.core.ConfigParser;
import org.openhab.core.config.core.ConfigurableService;
import org.openhab.core.energy.publish.EnergyItems;
import org.openhab.core.i18n.LocaleProvider;
import org.openhab.core.i18n.TranslationProvider;
import org.openhab.core.items.Item;
import org.openhab.core.items.ItemProvider;
import org.openhab.core.library.items.StringItem;
import org.openhab.core.library.types.StringType;
import org.osgi.framework.Constants;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.ConfigurationPolicy;
import org.osgi.service.component.annotations.Modified;
import org.osgi.service.component.annotations.Reference;

/**
 * Supplies the two status Items, each carrying {@link EnergyItems#AWAITING_FIRST_CYCLE} until a cycle is reported. They
 * are opt-in: while {@value #CONFIG_ENABLED} is off, which is the default, no Item is provided.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
@Component(immediate = true, service = ItemProvider.class, configurationPid = EnergyItemProvider.CONFIGURATION_PID, configurationPolicy = ConfigurationPolicy.OPTIONAL, property = Constants.SERVICE_PID
        + "=" + EnergyItemProvider.CONFIGURATION_PID)
@ConfigurableService(category = "energy", label = "Energy Status Items", description_uri = EnergyItemProvider.CONFIG_URI)
public class EnergyItemProvider extends AbstractProvider<Item> implements ItemProvider {

    public static final String CONFIGURATION_PID = "org.openhab.core.energy.publish";

    public static final String CONFIG_URI = "system:energy-publish";

    /** The configuration key switching the Items on. */
    public static final String CONFIG_ENABLED = "enabled";

    private static final String CATEGORY = "energy";

    private final List<Item> items;

    private volatile boolean enabled;

    /** Creates the provider with English texts and the Items off. */
    public EnergyItemProvider() {
        this(EnergyTexts.english(), Map.of());
    }

    @Activate
    public EnergyItemProvider(final @Reference TranslationProvider translations,
            final @Reference LocaleProvider locales, Map<String, Object> properties) {
        this(new EnergyTexts(translations, locales), properties);
    }

    EnergyItemProvider(EnergyTexts texts, Map<String, Object> properties) {
        String awaiting = texts.get("state.awaiting", EnergyItems.AWAITING_FIRST_CYCLE);
        items = List.of(
                item(EnergyItems.ENGINE_STATUS, texts.get("item.status.label", "Energy Engine Status"), awaiting),
                item(EnergyItems.CURRENT_LEVEL, texts.get("item.level.label", "Energy Level"), awaiting));
        enabled = isEnabled(properties);
    }

    /** Applies a changed configuration: the Items appear or disappear. */
    @Modified
    public void modified(Map<String, Object> properties) {
        boolean wanted = isEnabled(properties);
        if (wanted == enabled) {
            return;
        }
        enabled = wanted;
        for (Item item : items) {
            if (wanted) {
                notifyListenersAboutAddedElement(item);
            } else {
                notifyListenersAboutRemovedElement(item);
            }
        }
    }

    @Override
    public Collection<Item> getAll() {
        return enabled ? items : List.of();
    }

    static boolean isEnabled(Map<String, Object> properties) {
        return ConfigParser.valueAsOrElse(properties.get(CONFIG_ENABLED), Boolean.class, Boolean.FALSE);
    }

    private static StringItem item(String name, String label, String state) {
        StringItem item = new StringItem(name);
        item.setLabel(label);
        item.setCategory(CATEGORY);
        item.setState(new StringType(state));
        return item;
    }
}
