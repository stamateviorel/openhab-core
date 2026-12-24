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
package org.openhab.core.energy.engine.support;

import java.time.Duration;

import org.eclipse.jdt.annotation.NonNullByDefault;

/**
 * The reason codes the engine's own algorithms put on their decisions. A user interface keys its wording on them, so
 * a code once published is not renamed.
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public final class ReasonCodes {

    public static final String MODE_OFF = "MODE_OFF";
    public static final String MODE_FAST = "MODE_FAST";
    public static final String MODE_MINSURPLUS = "MODE_MINSURPLUS";
    public static final String LEVEL_GATE = "LEVEL_GATE";
    public static final String SURPLUS_SETPOINT = "SURPLUS_SETPOINT";
    public static final String SURPLUS_BELOW_MINIMUM_STOP = "SURPLUS_BELOW_MINIMUM_STOP";
    public static final String SURPLUS_SWITCH_ON = "SURPLUS_SWITCH_ON";
    public static final String SURPLUS_SWITCH_OFF = "SURPLUS_SWITCH_OFF";

    public static final String DEMAND_DEADLINE = "DEMAND_DEADLINE";
    public static final String DEMAND_FINISH_SLOT = "DEMAND_FINISH_SLOT";
    public static final String DEMAND_BEST_SLOTS = "DEMAND_BEST_SLOTS";
    public static final String DEMAND_NEARLY_AS_GOOD = "DEMAND_NEARLY_AS_GOOD";
    public static final String DEMAND_MET = "DEMAND_MET";
    public static final String DEMAND_LATEST_START = "DEMAND_LATEST_START";

    public static final String PROGRAM_SURPLUS = "PROGRAM_SURPLUS";
    public static final String PROGRAM_MAX_WAIT = "PROGRAM_MAX_WAIT";
    public static final String PROGRAM_DEADLINE = "PROGRAM_DEADLINE";
    public static final String PROGRAM_BEST_WINDOW = "PROGRAM_BEST_WINDOW";

    public static final String BATTERY_SELF_CONSUMPTION = "BATTERY_SELF_CONSUMPTION";
    public static final String BATTERY_GRID_CHARGE = "BATTERY_GRID_CHARGE";
    public static final String BATTERY_HOLD = "BATTERY_HOLD";
    public static final String BATTERY_PEAK_SHAVE = "BATTERY_PEAK_SHAVE";
    public static final String BATTERY_NEUTRAL = "BATTERY_NEUTRAL";

    public static final String SAFE_STATE = "SAFE_STATE";
    public static final String ELECTRICAL_LIMIT_FLOOR = "ELECTRICAL_LIMIT_FLOOR";
    public static final String PHASE_OVERLOAD_REDUCE = "PHASE_OVERLOAD_REDUCE";
    public static final String PHASE_OVERLOAD_SHED = "PHASE_OVERLOAD_SHED";
    public static final String CAPACITY_LIMIT = "CAPACITY_LIMIT";

    private ReasonCodes() {
    }

    /** Rounds watts, amperes or kWh to what a reason shows. */
    public static double round(double value) {
        return Math.round(value * 100) / 100.0;
    }

    public static long seconds(Duration duration) {
        return duration.toSeconds();
    }
}
