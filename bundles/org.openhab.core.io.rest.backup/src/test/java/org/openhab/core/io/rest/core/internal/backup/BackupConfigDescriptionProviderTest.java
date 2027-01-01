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

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.net.URI;
import java.util.List;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.openhab.core.backup.BackupDestination;
import org.openhab.core.config.core.ConfigDescription;
import org.openhab.core.config.core.ConfigDescriptionParameter;
import org.openhab.core.config.core.ConfigDescriptionParameterGroup;
import org.openhab.core.i18n.TranslationProvider;

/**
 * Tests {@link BackupConfigDescriptionProvider}.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class BackupConfigDescriptionProviderTest {

    @Test
    public void eachPlaceHasItsOwnSettings() {
        BackupDestination nas = mock(BackupDestination.class);
        when(nas.getId()).thenReturn("nas");
        when(nas.getLabel()).thenReturn("My NAS");
        BackupDestinations destinations = mock(BackupDestinations.class);
        when(destinations.getAll()).thenReturn(List.of(nas));
        TranslationProvider translationProvider = mock(TranslationProvider.class);
        when(translationProvider.getText(any(), anyString(), any(), any())).thenAnswer(call -> call.getArgument(2));
        BackupConfigDescriptionProvider provider = new BackupConfigDescriptionProvider(destinations,
                translationProvider);

        ConfigDescription description = provider.getConfigDescription(URI.create("system:backup"), null);

        assertNotNull(description);
        assertEquals(List.of("openHAB Server", "My NAS"),
                description.getParameterGroups().stream().map(ConfigDescriptionParameterGroup::getLabel).toList());
        assertEquals(
                List.of("frequency", "time", "keep", "schedule", "nasFrequency", "nasTime", "nasKeep", "nasSchedule"),
                description.getParameters().stream().map(ConfigDescriptionParameter::getName).toList());
        assertNull(provider.getConfigDescription(URI.create("system:other"), null));
    }
}
