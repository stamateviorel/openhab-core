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
import static org.hamcrest.CoreMatchers.nullValue;
import static org.hamcrest.MatcherAssert.assertThat;

import java.time.Instant;
import java.time.ZoneOffset;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.openhab.core.library.types.DecimalType;
import org.openhab.core.types.UnDefType;

/**
 * Tests how far back the last numeric reading is looked for.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class PersistenceMeterReadingsTest {

    private static final Instant MOMENT = Instant.parse("2026-03-10T00:00:00Z");

    private final InMemoryPersistence store = new InMemoryPersistence();
    private final PersistenceMeterReadings readings = new PersistenceMeterReadings(store, ZoneOffset.UTC);

    private void undefinedBefore(int count) {
        for (int i = 1; i <= count; i++) {
            store.put("Gas", MOMENT.minusSeconds(i).toString(), UnDefType.UNDEF);
        }
    }

    @Test
    public void theLastNumberIsFoundBehindUndefinedReadings() {
        store.put("Gas", "2026-03-01T00:00:00Z", new DecimalType(42));
        undefinedBefore(PersistenceMeterReadings.MAX_LOOK_BACK - 1);

        assertThat(readings.at("Gas", MOMENT), is(new DecimalType(42)));
    }

    @Test
    public void theLookBackGivesUpAfterAFixedNumberOfReadings() {
        store.put("Gas", "2026-03-01T00:00:00Z", new DecimalType(42));
        undefinedBefore(PersistenceMeterReadings.MAX_LOOK_BACK);

        assertThat(readings.at("Gas", MOMENT), is(nullValue()));
    }

    @Test
    public void anItemWithNoNumberAtAllHasNoReading() {
        undefinedBefore(3);

        assertThat(readings.at("Gas", MOMENT), is(nullValue()));
        assertThat(readings.at("Nothing", MOMENT), is(nullValue()));
    }
}
