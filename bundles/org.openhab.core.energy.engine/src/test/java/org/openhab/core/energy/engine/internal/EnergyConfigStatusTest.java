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

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import java.util.Map;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openhab.core.config.core.status.ConfigStatusCallback;
import org.openhab.core.config.core.status.ConfigStatusMessage;
import org.openhab.core.config.core.status.ConfigStatusSource;

/**
 * Tests that {@link EnergyConfigStatus} only announces a change.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
class EnergyConfigStatusTest {

    private final EnergyConfigStatus status = new EnergyConfigStatus();
    private final ConfigStatusCallback callback = mock(ConfigStatusCallback.class);

    @BeforeEach
    void setUp() {
        status.setConfigStatusCallback(callback);
    }

    @Test
    void anUnchangedReportIsNotAnnouncedAgain() {
        status.participantGaps(Map.of("Boiler", "no phases"));
        status.participantGaps(Map.of("Boiler", "no phases"));
        status.participantGaps(Map.of("Boiler", "no phases"));

        verify(callback, times(1)).configUpdated(any(ConfigStatusSource.class));
        assertThat(status.getConfigStatus(), hasSize(1));
    }

    @Test
    void aChangedOrClearedReportIsAnnounced() {
        status.participantGaps(Map.of("Boiler", "no phases"));
        status.participantGaps(Map.of("Boiler", "no meter"));
        status.participantGaps(Map.of());

        verify(callback, times(3)).configUpdated(any(ConfigStatusSource.class));
        assertThat(status.getConfigStatus(), is(empty()));
    }

    @Test
    void anEmptyFirstReportIsNotAnnounced() {
        status.forecastConditions(Map.of());

        verify(callback, never()).configUpdated(any(ConfigStatusSource.class));
    }

    @Test
    void aSettingThatIsNotUsedAsWrittenIsAWarningOnThatSetting() {
        status.settingConditions(Map.of("capacityAction", "is neither of the two"));

        ConfigStatusMessage message = status.getConfigStatus().iterator().next();
        assertThat(message.parameterName, is("capacityAction"));
        assertThat(message.type, is(ConfigStatusMessage.Type.WARNING));
    }

    @Test
    void eachPlaneKeepsItsOwnMessages() {
        status.participantGaps(Map.of("Boiler", "no phases"));
        status.planConditions(Map.of("plan", "stale"));
        status.participantGaps(Map.of());

        assertThat(status.getConfigStatus(), hasSize(1));
    }
}
