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

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;

/**
 * The state-of-charge window around a battery setpoint.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class BatteryLimitsTest {

    @Test
    public void aDischargeAtTheReserveIsRefused() {
        BatteryLimits.Result result = BatteryLimits.apply(-2000, 10.0, true, 10, 100);

        assertThat(result.watts(), is(0.0));
        assertThat(result.protective(), is(true));
        assertThat(result.note(), containsString("reserve"));
    }

    @Test
    public void aDischargeAboveTheReserveIsLeftAlone() {
        BatteryLimits.Result result = BatteryLimits.apply(-2000, 10.1, true, 10, 100);

        assertThat(result.watts(), is(-2000.0));
        assertThat(result.protective(), is(false));
    }

    @Test
    public void theReserveNeverStopsACharge() {
        assertThat(BatteryLimits.apply(1500, 3.0, true, 10, 100).watts(), is(1500.0));
    }

    @Test
    public void aChargeAtTheUpperLimitIsRefusedAndADischargeIsNot() {
        assertThat(BatteryLimits.apply(1500, 90.0, true, 10, 90).watts(), is(0.0));
        assertThat(BatteryLimits.apply(-1500, 90.0, true, 10, 90).watts(), is(-1500.0));
    }

    @Test
    public void anUnreadableStateOfChargeBlocksTheDischargeOnly() {
        assertThat(BatteryLimits.apply(-800, null, true, 10, 100).watts(), is(0.0));
        assertThat(BatteryLimits.apply(800, null, true, 10, 100).watts(), is(800.0));
    }

    @Test
    public void aBatteryWithoutAStateOfChargeIsNotConstrained() {
        assertThat(BatteryLimits.apply(-800, null, false, 10, 100).watts(), is(-800.0));
    }
}
