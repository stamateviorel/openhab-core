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
package org.openhab.core.energy.engine.internal.common;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;

import java.time.Duration;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;

/**
 * Tests for {@link Durations}.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
class DurationsTest {

    @Test
    void minutesAndSecondsAreBothWritten() {
        assertThat(Durations.describe(Duration.parse("PT13M45.18S")), is("13 min 45 s"));
    }

    @Test
    void wholeUnitsDropTheZeroOnes() {
        assertThat(Durations.describe(Duration.ofMinutes(15)), is("15 min"));
        assertThat(Durations.describe(Duration.ofHours(2)), is("2 h"));
        assertThat(Durations.describe(Duration.ofHours(2).plusSeconds(5)), is("2 h 5 s"));
    }

    @Test
    void secondsAlone() {
        assertThat(Durations.describe(Duration.ofSeconds(54)), is("54 s"));
    }

    @Test
    void hoursAndMinutes() {
        assertThat(Durations.describe(Duration.ofMinutes(125)), is("2 h 5 min"));
    }

    @Test
    void daysAreUsedFromTwentyFourHours() {
        assertThat(Durations.describe(Duration.ofHours(27)), is("1 d 3 h"));
    }

    @Test
    void fractionsRoundToTheNearestSecond() {
        assertThat(Durations.describe(Duration.ofMillis(1499)), is("1 s"));
        assertThat(Durations.describe(Duration.ofMillis(1500)), is("2 s"));
        assertThat(Durations.describe(Duration.ofMillis(400)), is("0 s"));
    }

    @Test
    void zeroAndNegative() {
        assertThat(Durations.describe(Duration.ZERO), is("0 s"));
        assertThat(Durations.describe(Duration.ofSeconds(-90)), is("-1 min 30 s"));
    }
}
