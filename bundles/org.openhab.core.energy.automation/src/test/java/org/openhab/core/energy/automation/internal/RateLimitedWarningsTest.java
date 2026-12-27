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
package org.openhab.core.energy.automation.internal;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.junit.jupiter.api.Test;

/**
 * A failing script algorithm complains once a minute, not once a cycle.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
@SuppressWarnings("null")
public class RateLimitedWarningsTest {

    private static final class SteppingClock extends Clock {
        private Instant now = Instant.parse("2026-12-01T10:00:00Z");

        void advance(Duration amount) {
            now = now.plus(amount);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(@Nullable ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    private final SteppingClock clock = new SteppingClock();
    private final RateLimitedWarnings warnings = new RateLimitedWarnings(clock);

    @Test
    public void aRepeatedWarningIsDueOncePerMinute() {
        assertThat(warnings.due("a"), is(true));
        clock.advance(Duration.ofSeconds(59));
        assertThat(warnings.due("a"), is(false));
        clock.advance(Duration.ofSeconds(1));
        assertThat(warnings.due("a"), is(true));
    }

    @Test
    public void eachKeyHasItsOwnMinute() {
        assertThat(warnings.due("a"), is(true));
        assertThat(warnings.due("b"), is(true));
    }

    @Test
    public void aForgottenKeyIsDueAtOnce() {
        warnings.due("a");
        warnings.forget("a");

        assertThat(warnings.due("a"), is(true));
    }
}
