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
package org.openhab.core.io.rest.core.internal.backup;

import static org.openhab.core.io.rest.core.internal.backup.BackupService.*;

import java.math.BigDecimal;
import java.net.URI;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.stream.Stream;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.backup.BackupDestination;
import org.openhab.core.config.core.ConfigDescription;
import org.openhab.core.config.core.ConfigDescriptionBuilder;
import org.openhab.core.config.core.ConfigDescriptionParameter;
import org.openhab.core.config.core.ConfigDescriptionParameter.Type;
import org.openhab.core.config.core.ConfigDescriptionParameterBuilder;
import org.openhab.core.config.core.ConfigDescriptionParameterGroup;
import org.openhab.core.config.core.ConfigDescriptionParameterGroupBuilder;
import org.openhab.core.config.core.ConfigDescriptionProvider;
import org.openhab.core.config.core.ParameterOption;
import org.openhab.core.i18n.TranslationProvider;
import org.osgi.framework.Bundle;
import org.osgi.framework.FrameworkUtil;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;

/**
 * Describes the settings of automatic backups, which are the same for this server and each {@link BackupDestination}.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
@Component(service = ConfigDescriptionProvider.class)
public class BackupConfigDescriptionProvider implements ConfigDescriptionProvider {

    private static final URI CONFIG_DESCRIPTION_URI = URI.create(CONFIG_URI);
    private static final String LOCAL_GROUP = "server";

    private final BackupDestinations destinations;
    private final TranslationProvider translationProvider;
    private final @Nullable Bundle bundle = FrameworkUtil.getBundle(getClass());

    @Activate
    public BackupConfigDescriptionProvider(@Reference BackupDestinations destinations,
            @Reference TranslationProvider translationProvider) {
        this.destinations = destinations;
        this.translationProvider = translationProvider;
    }

    @Override
    public Collection<ConfigDescription> getConfigDescriptions(@Nullable Locale locale) {
        return List.of(create(locale));
    }

    @Override
    public @Nullable ConfigDescription getConfigDescription(URI uri, @Nullable Locale locale) {
        return CONFIG_DESCRIPTION_URI.equals(uri) ? create(locale) : null;
    }

    private ConfigDescription create(@Nullable Locale locale) {
        List<BackupDestination> destinations = this.destinations.getAll();
        ConfigDescriptionParameterGroup server = ConfigDescriptionParameterGroupBuilder.create(LOCAL_GROUP)
                .withLabel(getText("group.server.label", "openHAB Server", locale))
                .withDescription(getText("group.server.description",
                        "Backups for the other places are stored here as well, and count as automatic backups.",
                        locale))
                .build();
        return ConfigDescriptionBuilder.create(CONFIG_DESCRIPTION_URI)
                .withParameterGroups(Stream
                        .concat(Stream.of(server),
                                destinations.stream()
                                        .map(destination -> ConfigDescriptionParameterGroupBuilder
                                                .create(destination.getId()).withLabel(destination.getLabel()).build()))
                        .toList())
                .withParameters(Stream
                        .concat(createParameters(LOCAL, LOCAL_GROUP, locale), destinations.stream()
                                .map(BackupDestination::getId).flatMap(id -> createParameters(id, id, locale)))
                        .toList())
                .build();
    }

    private Stream<ConfigDescriptionParameter> createParameters(String place, String group, @Nullable Locale locale) {
        return Stream.of(
                create(place, group, CONFIG_FREQUENCY, Type.TEXT, "Frequency", "How often a backup is stored here.",
                        locale)
                        .withRequired(true).withDefault(Frequency.OFF.name()).withLimitToOptions(true)
                        .withOptions(List.of(createOption(Frequency.OFF, "Off", locale),
                                createOption(Frequency.DAILY, "Every day", locale),
                                createOption(Frequency.WEEKLY, "Every week on Monday", locale),
                                createOption(Frequency.MONTHLY, "Every month on the first day", locale),
                                createOption(Frequency.CUSTOM, "Other schedule", locale)))
                        .build(),
                create(place, group, CONFIG_TIME, Type.TEXT, "Time", "The time of the day.", locale).withContext("time")
                        .withDefault(DEFAULT_TIME).build(),
                create(place, group, CONFIG_KEEP, Type.INTEGER, "Backups to Keep",
                        "The number of automatic backups that are kept here. Backups that were created or copied manually are never deleted.",
                        locale).withMinimum(BigDecimal.ONE).withDefault(String.valueOf(DEFAULT_KEEP)).build(),
                create(place, group, CONFIG_SCHEDULE, Type.TEXT, "Other Schedule",
                        "Only used if this is selected as the frequency.", locale).withContext("cronexpression")
                        .withAdvanced(true).build());
    }

    private ConfigDescriptionParameterBuilder create(String place, String group, String name, Type type, String label,
            String description, @Nullable Locale locale) {
        return ConfigDescriptionParameterBuilder.create(getConfigName(place, name), type).withGroupName(group)
                .withLabel(getText(name + ".label", label, locale))
                .withDescription(getText(name + ".description", description, locale));
    }

    private ParameterOption createOption(Frequency frequency, String label, @Nullable Locale locale) {
        return new ParameterOption(frequency.name(),
                getText(CONFIG_FREQUENCY + ".option." + frequency.name(), label, locale));
    }

    private String getText(String key, String defaultText, @Nullable Locale locale) {
        return Objects.requireNonNullElse(
                translationProvider.getText(bundle, "system.config.backup." + key, defaultText, locale), defaultText);
    }
}
