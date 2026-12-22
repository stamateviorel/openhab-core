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

import java.util.Arrays;

import org.eclipse.jdt.annotation.NonNullByDefault;

/**
 * What the battery tests share.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public final class BatteryTestFixtures {

    private BatteryTestFixtures() {
    }

    /**
     * A house load profile that has learned the same load for every quarter of every day.
     *
     * @param watts the load
     * @return the profile
     */
    public static HouseLoadProfile flatHouseLoad(double watts) {
        HouseLoadProfile.State state = new HouseLoadProfile.State();
        Arrays.fill(state.watts, watts);
        Arrays.fill(state.days, 1);
        return new HouseLoadProfile(state);
    }
}
