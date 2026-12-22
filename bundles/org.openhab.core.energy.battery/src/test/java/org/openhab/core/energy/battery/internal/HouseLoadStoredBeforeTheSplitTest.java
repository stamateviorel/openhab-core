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
package org.openhab.core.energy.battery.internal;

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
import org.openhab.core.energy.engine.support.StoredBeforeTheSplit;

/**
 * Tests that the house load learned before the split into modules is still read.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class HouseLoadStoredBeforeTheSplitTest {

    @Test
    public void theProfileIsReadAndStoredUnderTheNameOfToday(@TempDir Path userData) throws IOException {
        try (StoredBeforeTheSplit service = new StoredBeforeTheSplit(userData)) {
            service.left(BatteryAlgorithm.STORAGE_NAME, BatteryAlgorithm.LOAD_KEY, "HouseLoadProfile$State",
                    "{ \"watts\": [ 889.2489687581174, 869.4742844903468 ] }");

            new BatteryAlgorithm(BatterySettings.defaults()).setStorageService(service);

            Object kept = service.getStorage(BatteryAlgorithm.STORAGE_NAME, BatteryAlgorithm.class.getClassLoader())
                    .get(BatteryAlgorithm.LOAD_KEY);
            assertThat(kept, is(instanceOf(HouseLoadProfile.State.class)));
            String file = service.onDisk(BatteryAlgorithm.STORAGE_NAME);
            assertThat(file, containsString("org.openhab.core.energy.battery.internal.HouseLoadProfile$State"));
            assertThat(file, containsString("889.2489687581174"));
            assertThat(file, not(containsString("engine.internal")));
        }
    }
}
