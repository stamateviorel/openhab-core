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
package org.openhab.core.energy.metering.internal;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.DateTimeException;
import java.time.Instant;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.openhab.core.energy.metering.MeterUsageService;
import org.openhab.core.energy.metering.MeteringUnavailableException;
import org.openhab.core.energy.metering.dto.MeterHistoryDTO;
import org.openhab.core.energy.metering.dto.MeterOverviewDTO;

import jakarta.ws.rs.core.Response;

/**
 * Tests the REST resource of the meters.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class MeteringResourceTest {

    private final MeterUsageService usage = mock(MeterUsageService.class);
    private final MeteringResource resource = new MeteringResource(usage);

    @Test
    public void theOverviewIsServed() throws MeteringUnavailableException {
        MeterOverviewDTO overview = new MeterOverviewDTO();
        when(usage.getOverview(isNull())).thenReturn(overview);

        Response response = resource.getOverview(null);

        assertThat(response.getStatus(), is(200));
        assertThat(response.getEntity(), is(overview));
    }

    @Test
    public void theHistoryIsAskedWithTheParsedRange() throws MeteringUnavailableException {
        MeterHistoryDTO history = new MeterHistoryDTO();
        when(usage.getHistory(any(), any(), any(), any())).thenReturn(history);

        Response response = resource.getHistory("2026-03-09T00:00:00+01:00", "2026-03-10T00:00:00+01:00", "hour",
                "influxdb");

        assertThat(response.getStatus(), is(200));
        assertThat(response.getEntity(), is(history));
        verify(usage).getHistory(eq(Instant.parse("2026-03-08T23:00:00Z")), eq(Instant.parse("2026-03-09T23:00:00Z")),
                eq("hour"), eq("influxdb"));
    }

    @Test
    public void aMissingOrUnreadableDateIsABadRequest() {
        assertThat(resource.getHistory(null, "2026-03-10T00:00:00+01:00", null, null).getStatus(), is(400));
        assertThat(resource.getHistory("2026-03-09T00:00:00+01:00", " ", null, null).getStatus(), is(400));
        assertThat(resource.getHistory("yesterday", "2026-03-10T00:00:00+01:00", null, null).getStatus(), is(400));
    }

    @Test
    public void aRangeTheServiceRefusesIsABadRequest() throws MeteringUnavailableException {
        when(usage.getHistory(any(), any(), any(), any())).thenThrow(new IllegalArgumentException("too long"));

        assertThat(
                resource.getHistory("2026-03-09T00:00:00+01:00", "2026-03-10T00:00:00+01:00", null, null).getStatus(),
                is(400));
    }

    @Test
    public void aDateJavaTimeCannotHandleIsABadRequest() throws MeteringUnavailableException {
        when(usage.getHistory(any(), any(), any(), any())).thenThrow(new DateTimeException("out of range"));

        assertThat(
                resource.getHistory("2026-03-09T00:00:00+01:00", "2026-03-10T00:00:00+01:00", null, null).getStatus(),
                is(400));
        assertThat(
                resource.getHistory("2026-13-45T00:00:00+01:00", "2026-03-10T00:00:00+01:00", null, null).getStatus(),
                is(400));
    }

    @Test
    public void withoutPersistenceTheServiceIsUnavailable() throws MeteringUnavailableException {
        when(usage.getOverview(any())).thenThrow(new MeteringUnavailableException("no persistence"));
        when(usage.getHistory(any(), any(), any(), any()))
                .thenThrow(new MeteringUnavailableException("no persistence"));

        assertThat(resource.getOverview(null).getStatus(), is(503));
        assertThat(
                resource.getHistory("2026-03-09T00:00:00+01:00", "2026-03-10T00:00:00+01:00", null, null).getStatus(),
                is(503));
    }
}
