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

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Map;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.openhab.core.energy.forecast.ForecastSeriesSource;
import org.openhab.core.energy.forecast.store.LayeredPredictionStore;
import org.osgi.framework.BundleContext;
import org.osgi.framework.ServiceRegistration;

/**
 * Tests that the registrar follows the properties it is handed.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class ItemForecastSourceRegistrarTest {

    @SuppressWarnings("unchecked")
    @Test
    public void aChangedConfigurationReplacesTheRegisteredSources() {
        BundleContext context = mock(BundleContext.class);
        ServiceRegistration<ForecastSeriesSource> registration = mock(ServiceRegistration.class);
        when(context.registerService(eq(ForecastSeriesSource.class), any(ForecastSeriesSource.class), any()))
                .thenReturn(registration);
        LayeredPredictionStore store = mock(LayeredPredictionStore.class);
        ItemForecastSourceRegistrar registrar = new ItemForecastSourceRegistrar(context, store,
                Map.of("series", "temperature=Temp_Forecast"));

        registrar.modified(Map.of("series", "temperature=Other_Forecast"));

        ArgumentCaptor<ForecastSeriesSource> sources = ArgumentCaptor.forClass(ForecastSeriesSource.class);
        verify(context, org.mockito.Mockito.times(2)).registerService(eq(ForecastSeriesSource.class), sources.capture(),
                any());
        assertThat(sources.getAllValues().get(0).getSourceId(), is("item:Temp_Forecast"));
        assertThat(sources.getAllValues().get(1).getSourceId(), is("item:Other_Forecast"));
        verify(registration).unregister();

        registrar.deactivate();
        verify(registration, org.mockito.Mockito.times(2)).unregister();
    }
}
