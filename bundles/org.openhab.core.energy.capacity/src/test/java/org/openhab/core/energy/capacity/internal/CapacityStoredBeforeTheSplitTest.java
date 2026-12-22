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
package org.openhab.core.energy.capacity.internal;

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
import org.openhab.core.energy.engine.support.BatterySettings;
import org.openhab.core.energy.engine.support.CapacitySettings;
import org.openhab.core.energy.engine.support.SteeringSettings;
import org.openhab.core.energy.engine.support.StoredBeforeTheSplit;

/**
 * Tests that the peaks of the month recorded before the split into modules are still known.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class CapacityStoredBeforeTheSplitTest {

    @Test
    public void thePeaksAreReadAndStoredUnderTheNameOfToday(@TempDir Path userData) throws IOException {
        try (StoredBeforeTheSplit service = new StoredBeforeTheSplit(userData)) {
            service.left(CapacityTariffAlgorithm.STORAGE_NAME, CapacityTariffAlgorithm.STATE_KEY,
                    "CapacityTariffAlgorithm$State", "{ \"period\": \"2026-12\", \"peaks\": [ 19813.64570777777 ] }");

            new CapacityTariffAlgorithm(CapacitySettings.defaults(), SteeringSettings.defaults(),
                    BatterySettings.defaults()).setStorageService(service);

            Object kept = service
                    .getStorage(CapacityTariffAlgorithm.STORAGE_NAME, CapacityTariffAlgorithm.class.getClassLoader())
                    .get(CapacityTariffAlgorithm.STATE_KEY);
            assertThat(kept, is(instanceOf(CapacityTariffAlgorithm.State.class)));
            assertThat(((CapacityTariffAlgorithm.State) kept).period, is("2026-12"));
            String file = service.onDisk(CapacityTariffAlgorithm.STORAGE_NAME);
            assertThat(file, containsString("org.openhab.core.energy.capacity.internal.CapacityTariffAlgorithm$State"));
            assertThat(file, containsString("19813.64570777777"));
            assertThat(file, not(containsString("engine.internal")));
        }
    }
}
