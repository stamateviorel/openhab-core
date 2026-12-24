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
     * What the battery is asked to do. A protective plan is not held back by the write guard; {@code shaving} marks
     * a discharge that keeps the site's import inside its budget.
     */
    record Plan(double watts, String reason, boolean protective, boolean shaving) {

        Plan(double watts, String reason, boolean protective) {
            this(watts, reason, protective, false);
        }
    }

    /**
     * What the planner needs for one battery in one cycle. Grid watts are positive when exporting, battery watts
     * positive when charging, {@code minWatts} is the largest discharge as a negative number, and the state of charge
     * is in percent ({@code null} when unreadable).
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
     * Lets the battery carry what pushes the site's import past its budget, whatever else it was going to do: a
     * discharge held back for the price or at the reserve is lifted, because a tripped fuse is the worse outage.
     * Only the battery's own limit and an empty battery stop it.
     */
    private Plan shave(Input input, Plan plan) {
        if (input.importBudgetWatts().isEmpty()) {
            return plan;
        }
        // what the grid would deliver if the battery did nothing: the battery's own charge or discharge is taken
        // out, so the answer does not change with what the battery is told and the plan cannot flap around the line
        double importWithoutBattery = -input.gridWatts() - input.batteryWatts();
        double threshold = input.importBudgetWatts().getAsDouble() - settings.shaveMargin();
        if (importWithoutBattery <= threshold) {
            return plan;
        }
        Double soc = input.soc();
        if (soc != null && soc <= 0) {
            return plan;
        }
        double target = Math.max(input.minWatts(), -(importWithoutBattery - threshold));
        if (plan.watts() <= target) {
            return plan;
        }
        return new Plan(target,
                plan.reason() + "; site import would be " + format(importWithoutBattery) + " W, within "
                        + format(settings.shaveMargin()) + " W of the budget of "
                        + format(input.importBudgetWatts().getAsDouble()) + " W, discharging",
                true, true);
    }

    private static String format(double watts) {
        return String.format(Locale.ROOT, "%.0f", watts);
    }

    private static String signed(double watts) {
        return String.format(Locale.ROOT, "%+.0f", watts);
    }
}
