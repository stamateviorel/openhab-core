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

    /** The mode of a running consumer is off, so it is switched off or stopped. */
    public static final String MODE_OFF = "MODE_OFF";
    /** The mode of a consumer is fast, so it is switched on or set to its maximum. */
    public static final String MODE_FAST = "MODE_FAST";
    /** The mode keeps a consumer at its minimum while the surplus is below that. */
    public static final String MODE_MINSURPLUS = "MODE_MINSURPLUS";
    /** The site level is below the gate a running on/off consumer declared, so it is switched off. */
    public static final String LEVEL_GATE = "LEVEL_GATE";
    /** The setpoint of a consumer follows the surplus that is available to it. */
    public static final String SURPLUS_SETPOINT = "SURPLUS_SETPOINT";
    /** The surplus stayed below the minimum of a consumer for the stop delay, so it is stopped. */
    public static final String SURPLUS_BELOW_MINIMUM_STOP = "SURPLUS_BELOW_MINIMUM_STOP";
    /** The surplus covered the threshold of an on/off consumer for the switch-on delay, so it is switched on. */
    public static final String SURPLUS_SWITCH_ON = "SURPLUS_SWITCH_ON";
    /** The surplus stayed below the threshold of a running on/off consumer for the switch-off delay, so it goes off. */
    public static final String SURPLUS_SWITCH_OFF = "SURPLUS_SWITCH_OFF";

    /** A consumer has to run now to deliver its missing energy by the deadline. */
    public static final String DEMAND_DEADLINE = "DEMAND_DEADLINE";
    /** A running consumer finishes the slot it was started in. */
    public static final String DEMAND_FINISH_SLOT = "DEMAND_FINISH_SLOT";
    /** A consumer runs, or is planned to run, in the best slots before its deadline. */
    public static final String DEMAND_BEST_SLOTS = "DEMAND_BEST_SLOTS";
    /** A running consumer keeps running because now is nearly as good as the best slots. */
    public static final String DEMAND_NEARLY_AS_GOOD = "DEMAND_NEARLY_AS_GOOD";
    /** A running consumer is switched off because its demand counts as met although it was not delivered. */
    public static final String DEMAND_MET = "DEMAND_MET";
    /** A consumer is planned from the last moment that meets its deadline, as no best slots are picked for it. */
    public static final String DEMAND_LATEST_START = "DEMAND_LATEST_START";

    /** A program starts because the surplus covers its rated power. */
    public static final String PROGRAM_SURPLUS = "PROGRAM_SURPLUS";
    /** A program without a deadline waits for surplus, and starts when it has waited the longest allowed time. */
    public static final String PROGRAM_MAX_WAIT = "PROGRAM_MAX_WAIT";
    /** A program starts, or is planned to start, at the last moment that lets it finish by its deadline. */
    public static final String PROGRAM_DEADLINE = "PROGRAM_DEADLINE";
    /** A program starts, or is planned to start, in the best window before its deadline. */
    public static final String PROGRAM_BEST_WINDOW = "PROGRAM_BEST_WINDOW";

    /** The battery follows self-consumption: neither peak shaving nor the price plan changes its setpoint. */
    public static final String BATTERY_SELF_CONSUMPTION = "BATTERY_SELF_CONSUMPTION";
    /** The price plan charges the battery from the grid in this slot. */
    public static final String BATTERY_GRID_CHARGE = "BATTERY_GRID_CHARGE";
    /** The price plan limits the discharge to save the charge for a dearer slot. */
    public static final String BATTERY_HOLD = "BATTERY_HOLD";
    /** The battery discharges to keep the import of the site inside its budget. */
    public static final String BATTERY_PEAK_SHAVE = "BATTERY_PEAK_SHAVE";
    /** A battery goes back to a setpoint of zero: its readings were unusable too long or the engine stopped. */
    public static final String BATTERY_NEUTRAL = "BATTERY_NEUTRAL";

    /** The measurements are stale, so a consumer is sent to its floor. */
    public static final String SAFE_STATE = "SAFE_STATE";
    /** The electrical limit deferred a decision, and the floor of the participant is sent in its place. */
    public static final String ELECTRICAL_LIMIT_FLOOR = "ELECTRICAL_LIMIT_FLOOR";
    /** A phase is over its budget, so its largest flexible load is reduced. */
    public static final String PHASE_OVERLOAD_REDUCE = "PHASE_OVERLOAD_REDUCE";
    /** A phase is still over its budget with every load at its minimum, so a load is shed. */
    public static final String PHASE_OVERLOAD_SHED = "PHASE_OVERLOAD_SHED";
    /** The site imports more than its power budget, so its largest flexible load is reduced. */
    public static final String SITE_OVERLOAD_REDUCE = "SITE_OVERLOAD_REDUCE";
    /** The site still imports more than its power budget with every load at its minimum, so a load is shed. */
    public static final String SITE_OVERLOAD_SHED = "SITE_OVERLOAD_SHED";
    /** Nothing else is left to shed for an overload, so a load is switched off inside its minimum on time. */
    public static final String OVERLOAD_MIN_ON_CUT = "OVERLOAD_MIN_ON_CUT";
    /** Nothing else is left to shed for an overload, so a load that declares a maximum off time is switched off. */
    public static final String OVERLOAD_MAX_OFF_CUT = "OVERLOAD_MAX_OFF_CUT";
    /** Nothing else is left to shed for an overload, so a charger that holds its minimum is stopped. */
    public static final String OVERLOAD_HOLD_STOP = "OVERLOAD_HOLD_STOP";
    /** A load the overload response stopped or switched off is kept from starting again for a while. */
    public static final String OVERLOAD_RESTART_WAIT = "OVERLOAD_RESTART_WAIT";
    /** A load the overload response shed stays off after its wait, while there is no room for what it draws. */
    public static final String OVERLOAD_RESTART_NO_ROOM = "OVERLOAD_RESTART_NO_ROOM";
    /** A load the overload response turned down is kept from being raised again for a while. */
    public static final String OVERLOAD_RAISE_WAIT = "OVERLOAD_RAISE_WAIT";
    /** A charger that holds its minimum and was stopped for an overload is started at its minimum again. */
    public static final String OVERLOAD_RESTART = "OVERLOAD_RESTART";
    /** This metering slot would set a new demand peak, so the least important load is limited until it ends. */
    public static final String CAPACITY_LIMIT = "CAPACITY_LIMIT";

    private ReasonCodes() {
    }

    /** Rounds watts, amperes or kWh to what a reason shows. */
    public static double round(double value) {
        return Math.round(value * 100) / 100.0;
    }

    /** Returns a duration in whole seconds, as a reason carries it. */
    public static long seconds(Duration duration) {
        return duration.toSeconds();
    }
}
