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

import java.util.Locale;
import java.util.OptionalDouble;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.energy.engine.support.BatterySettings;
import org.openhab.core.energy.engine.support.EngineUnits;

/**
 * Works out what one battery should do this cycle. A setpoint is signed watts with positive meaning charging, so
 * a discharge is negative.
 *
 * <p>
 * The base behavior is self-consumption: the battery absorbs the solar surplus the site would export and covers
 * the load it would import, which is the battery reading moved by the grid reading. Nothing is ever exported from
 * the battery, since a discharge only grows until the grid reads zero, and nothing is imported to charge it.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
final class BatteryPlanner {

    private final BatterySettings settings;

    BatteryPlanner(BatterySettings settings) {
        this.settings = settings;
    }

    /**
     * What the battery is asked to do.
     *
     * @param watts the setpoint in watts, positive charging
     * @param reason why, for the log line
     * @param protective whether a protection changed the plan, which then is not held back by the write protection
     * @param shaving whether the plan discharges to keep the site's import inside its budget
     * @param chargeCapped whether a charge was cut back to keep the site's import inside its budget
     */
    record Plan(double watts, String reason, boolean protective, boolean shaving, boolean chargeCapped) {

        Plan(double watts, String reason, boolean protective) {
            this(watts, reason, protective, false, false);
        }
    }

    /**
     * What the planner needs to know about one battery and the site in one cycle.
     *
     * @param gridWatts the grid reading, positive when exporting
     * @param batteryWatts the battery reading, positive when charging
     * @param minWatts the largest discharge the battery accepts as a negative number
     * @param maxWatts the largest charge the battery accepts
     * @param soc the state of charge in percent, {@code null} when unreadable
     * @param socDeclared whether the battery declares a state of charge Item
     * @param reserveItemReading the reading of the reserve Item in percent, if it has one
     * @param price what the price plan asks of the battery in the slot that is going on
     * @param importBudgetWatts the most the site may import, if a budget is declared
     */
    record Input(double gridWatts, double batteryWatts, double minWatts, double maxWatts, @Nullable Double soc,
            boolean socDeclared, OptionalDouble reserveItemReading, BatteryFillPlanner.Now price,
            OptionalDouble importBudgetWatts) {
    }

    Plan plan(Input input) {
        double following = input.batteryWatts() + input.gridWatts();
        String reason = "self-consumption, grid " + signed(input.gridWatts()) + " W, battery "
                + signed(input.batteryWatts()) + " W";
        BatteryFillPlanner.Now price = input.price();
        if (price.chargeWatts() > 0) {
            following = Math.max(following, price.chargeWatts());
            reason = "grid charging, " + price.reason();
        } else if (Double.isFinite(price.dischargeLimitWatts())) {
            following = Math.max(-price.dischargeLimitWatts(), following);
            reason += ", holding, " + price.reason();
        }
        double requested = Math.max(input.minWatts(), Math.min(input.maxWatts(), following));
        BatteryLimits.Result limited = BatteryLimits.apply(requested, input.soc(), input.socDeclared(),
                settings.effectiveReserve(input.reserveItemReading()), settings.maxSoc());
        Plan plan = limited.protective() ? new Plan(limited.watts(), reason + "; " + limited.note(), true)
                : new Plan(requested, reason, false);
        return shave(input, plan);
    }

    /**
     * Keeps the battery on the right side of the site's import budget, whatever else it was going to do. A charge is
     * cut back to what the budget leaves on top of the rest of the site. Import past the budget is carried by the
     * battery: a discharge held back for the price or at the reserve is lifted, because a tripped fuse is the worse
     * outage. It covers import and never feeds the grid. Only the battery's own limit, an empty battery and a declared
     * state of charge that cannot be read stop it.
     */
    private Plan shave(Input input, Plan plan) {
        if (input.importBudgetWatts().isEmpty()) {
            return plan;
        }
        // what the grid would deliver if the battery did nothing: the battery's own charge or discharge is taken
        // out, so the answer does not change with what the battery is told and the plan cannot flap around the line
        double importWithoutBattery = -input.gridWatts() - input.batteryWatts();
        // a budget smaller than the margin puts the line at no import, not at an export
        double threshold = Math.max(0, input.importBudgetWatts().getAsDouble() - settings.shaveMargin());
        double room = threshold - importWithoutBattery;
        if (room >= 0) {
            return capCharge(input, plan, room);
        }
        Double soc = input.soc();
        if (soc == null ? input.socDeclared() : soc <= 0) {
            return capCharge(input, plan, 0);
        }
        double target = Math.max(input.minWatts(), room);
        if (plan.watts() <= target) {
            return plan;
        }
        return new Plan(target,
                plan.reason() + "; site import would be " + format(importWithoutBattery) + " W, within "
                        + format(settings.shaveMargin()) + " W of the budget of "
                        + format(input.importBudgetWatts().getAsDouble()) + " W, discharging",
                true, true, false);
    }

    private Plan capCharge(Input input, Plan plan, double room) {
        if (plan.watts() <= room + EngineUnits.EPSILON) {
            return plan;
        }
        return new Plan(room,
                plan.reason() + "; the budget of " + format(input.importBudgetWatts().getAsDouble()) + " W less "
                        + format(settings.shaveMargin()) + " W leaves " + format(room) + " W to charge with",
                true, false, true);
    }

    private static String format(double watts) {
        return String.format(Locale.ROOT, "%.0f", watts);
    }

    private static String signed(double watts) {
        return String.format(Locale.ROOT, "%+.0f", watts);
    }
}
