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
package org.openhab.core.energy.forecast.internal;

import static org.hamcrest.CoreMatchers.containsString;
import static org.hamcrest.CoreMatchers.instanceOf;
import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.CoreMatchers.not;
import static org.hamcrest.MatcherAssert.assertThat;

import java.io.IOException;
import java.nio.file.Path;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openhab.core.energy.engine.support.StoredBeforeTheSplit;

/**
 * Tests that the solar forecast correction learned before the split into modules is still read.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class SolarForecastStoredBeforeTheSplitTest {

    @Test
    public void whatWasLearnedIsReadAndStoredUnderTheNameOfToday(@TempDir Path userData) throws IOException {
        try (StoredBeforeTheSplit service = new StoredBeforeTheSplit(userData)) {
            service.left(SolarForecastCorrector.STORAGE_NAME, SolarForecastCorrector.STATE_KEY,
                    "SolarForecastCorrection$State",
                    "{ \"learned\": 0.6799, \"days\": 7, \"day\": \"2026-12-22\", \"actualKwh\": 4.08, "
                            + "\"forecastKwh\": 5.25, \"forecastDayKwh\": 15.99, \"peakWatts\": 3457.0, \"peakDays\": 4 }");

            new SolarForecastCorrector().setStorageService(service);

            Object kept = service
                    .getStorage(SolarForecastCorrector.STORAGE_NAME, SolarForecastCorrection.class.getClassLoader())
                    .get(SolarForecastCorrector.STATE_KEY);
            assertThat(kept, is(instanceOf(SolarForecastCorrection.State.class)));
            assertThat(((SolarForecastCorrection.State) kept).learned, is(0.6799));
            assertThat(((SolarForecastCorrection.State) kept).days, is(7));
            String file = service.onDisk(SolarForecastCorrector.STORAGE_NAME);
            assertThat(file, containsString("org.openhab.core.energy.forecast.internal.SolarForecastCorrection$State"));
            assertThat(file, not(containsString("engine.internal")));
        }
    }
}
