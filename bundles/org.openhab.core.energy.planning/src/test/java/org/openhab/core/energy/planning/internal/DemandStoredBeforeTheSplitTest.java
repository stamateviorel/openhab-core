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
package org.openhab.core.energy.planning.internal;

import static org.hamcrest.CoreMatchers.containsString;
import static org.hamcrest.CoreMatchers.instanceOf;
import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.CoreMatchers.not;
import static org.hamcrest.MatcherAssert.assertThat;

import java.io.IOException;
import java.nio.file.Path;
import java.time.ZoneOffset;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openhab.core.energy.engine.support.SteeringSettings;
import org.openhab.core.energy.engine.support.StoredBeforeTheSplit;
import org.openhab.core.energy.surplus.internal.SurplusAllocation;

/**
 * Tests that what a boiler was delivered before the split into modules is still counted.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class DemandStoredBeforeTheSplitTest {

    @Test
    public void theCountIsReadAndStoredUnderTheNameOfToday(@TempDir Path userData) throws IOException {
        try (StoredBeforeTheSplit service = new StoredBeforeTheSplit(userData)) {
            service.left(DemandWindowAlgorithm.STORAGE_NAME, "Boiler_technical_room_real", "DemandWindowAlgorithm$Kept",
                    "{ \"deadline\": \"2026-12-23T06:00:00Z\", \"deliveredWh\": 1250.0, \"satisfied\": false }");

            new DemandWindowAlgorithm(new SurplusAllocation(SteeringSettings.defaults()), () -> ZoneOffset.UTC)
                    .setStorageService(service);

            Object kept = service
                    .getStorage(DemandWindowAlgorithm.STORAGE_NAME, DemandWindowAlgorithm.class.getClassLoader())
                    .get("Boiler_technical_room_real");
            assertThat(kept, is(instanceOf(DemandWindowAlgorithm.Kept.class)));
            assertThat(((DemandWindowAlgorithm.Kept) kept).deliveredWh, is(1250.0));
            String file = service.onDisk(DemandWindowAlgorithm.STORAGE_NAME);
            assertThat(file, containsString("org.openhab.core.energy.planning.internal.DemandWindowAlgorithm$Kept"));
            assertThat(file, not(containsString("engine.internal")));
        }
    }
}
