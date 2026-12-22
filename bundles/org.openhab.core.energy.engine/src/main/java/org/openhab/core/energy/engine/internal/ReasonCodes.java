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
package org.openhab.core.energy.engine.internal;

import java.time.Duration;

import org.eclipse.jdt.annotation.NonNullByDefault;

/**
 * The reason codes the engine's own algorithms put on their decisions. A user interface keys its wording on them, so
 * a code once published is not renamed.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
final class ReasonCodes {

    static final String MODE_OFF = "MODE_OFF";
    static final String MODE_FAST = "MODE_FAST";
    static final String MODE_MINSURPLUS = "MODE_MINSURPLUS";
    static final String LEVEL_GATE = "LEVEL_GATE";
    static final String SURPLUS_SETPOINT = "SURPLUS_SETPOINT";
    static final String SURPLUS_BELOW_MINIMUM_STOP = "SURPLUS_BELOW_MINIMUM_STOP";
    static final String SURPLUS_SWITCH_ON = "SURPLUS_SWITCH_ON";
    static final String SURPLUS_SWITCH_OFF = "SURPLUS_SWITCH_OFF";

    static final String DEMAND_DEADLINE = "DEMAND_DEADLINE";
    static final String DEMAND_FINISH_SLOT = "DEMAND_FINISH_SLOT";
    static final String DEMAND_BEST_SLOTS = "DEMAND_BEST_SLOTS";
    static final String DEMAND_NEARLY_AS_GOOD = "DEMAND_NEARLY_AS_GOOD";
    static final String DEMAND_MET = "DEMAND_MET";
    static final String DEMAND_LATEST_START = "DEMAND_LATEST_START";

    static final String PROGRAM_SURPLUS = "PROGRAM_SURPLUS";
    static final String PROGRAM_MAX_WAIT = "PROGRAM_MAX_WAIT";
    static final String PROGRAM_DEADLINE = "PROGRAM_DEADLINE";
    static final String PROGRAM_BEST_WINDOW = "PROGRAM_BEST_WINDOW";

    static final String BATTERY_SELF_CONSUMPTION = "BATTERY_SELF_CONSUMPTION";
    static final String BATTERY_GRID_CHARGE = "BATTERY_GRID_CHARGE";
    static final String BATTERY_HOLD = "BATTERY_HOLD";
    static final String BATTERY_PEAK_SHAVE = "BATTERY_PEAK_SHAVE";
    static final String BATTERY_NEUTRAL = "BATTERY_NEUTRAL";

    static final String SAFE_STATE = "SAFE_STATE";
    static final String ELECTRICAL_LIMIT_FLOOR = "ELECTRICAL_LIMIT_FLOOR";
    static final String PHASE_OVERLOAD_REDUCE = "PHASE_OVERLOAD_REDUCE";
    static final String PHASE_OVERLOAD_SHED = "PHASE_OVERLOAD_SHED";
    static final String CAPACITY_LIMIT = "CAPACITY_LIMIT";

    private ReasonCodes() {
    }

    /** Rounds watts, amperes or kWh to what a reason shows. */
    static double round(double value) {
        return Math.round(value * 100) / 100.0;
    }

    static long seconds(Duration duration) {
        return duration.toSeconds();
    }
}
