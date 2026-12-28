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
     * @param shaving whether the plan discharges to keep the site's import inside its budget or the capacity allowance
     * @param chargeCapped whether a charge was cut back for either of the two
     * @param limitWatts the budget or the allowance that shaped the plan, NaN when neither did
     * @param fuseWatts the highest setpoint the budget of the site still accepts, when it is the allowance that shaped
     *            the plan; NaN when it is not
     */
    record Plan(double watts, String reason, boolean protective, boolean shaving, boolean chargeCapped,
            double limitWatts, double fuseWatts) {

        Plan(double watts, String reason, boolean protective) {
            this(watts, reason, protective, false, false, Double.NaN, Double.NaN);
        }

        /** Tells whether the fuse asks for this plan while the given setpoint is in force, and not only the fee. */
        boolean protectsFuse(double running) {
            return Double.isNaN(fuseWatts) || running > fuseWatts + EngineUnits.EPSILON;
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
     * @param capacityAllowanceWatts the most the site should import for its capacity tariff, if that limits it
     */
    record Input(double gridWatts, double batteryWatts, double minWatts, double maxWatts, @Nullable Double soc,
            boolean socDeclared, OptionalDouble reserveItemReading, BatteryFillPlanner.Now price,
            OptionalDouble importBudgetWatts, OptionalDouble capacityAllowanceWatts) {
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
        BatteryLimits.Result limited = limited(input, requested);
        Plan plan = limited.protective() ? new Plan(limited.watts(), reason + "; " + limited.note(), true)
                : new Plan(requested, reason, false);
        return keepAllowance(input, keepBudget(input, plan));
    }

    /**
     * Keeps the battery on the right side of the site's import budget, whatever else it was going to do. A charge is
     * cut back to what the budget leaves on top of the rest of the site. Import past the budget is carried by the
     * battery: a discharge held back for the price or at the reserve is lifted, because a tripped fuse is the worse
     * outage. It covers import and never feeds the grid. Only the battery's own limit, an empty battery and a declared
     * state of charge that cannot be read stop it.
     */
    private Plan keepBudget(Input input, Plan plan) {
        double room = fuseRoom(input);
        if (Double.isInfinite(room)) {
            return plan;
        }
        double budget = input.importBudgetWatts().getAsDouble();
        Double soc = input.soc();
        if (room >= 0 || (soc == null ? input.socDeclared() : soc <= 0)) {
            double most = Math.max(0, room);
            return plan.watts() <= most + EngineUnits.EPSILON ? plan
                    : new Plan(most, plan.reason() + "; the budget of " + format(budget) + " W less "
                            + format(settings.shaveMargin()) + " W leaves " + format(most) + " W to charge with", true,
                            false, true, budget, Double.NaN);
        }
        double target = Math.max(input.minWatts(), room);
        return plan.watts() <= target ? plan
                : new Plan(target,
                        plan.reason() + "; site import would be " + format(importWithoutBattery(input)) + " W, within "
                                + format(settings.shaveMargin()) + " W of the budget of " + format(budget)
                                + " W, discharging",
                        true, true, false, budget, Double.NaN);
    }

    /**
     * Keeps the import inside what the capacity tariff leaves, in the same way. This is about the fee only, so a
     * discharge held back for the price is lifted and the reserve is not. The allowance has its margin taken off
     * already.
     */
    private Plan keepAllowance(Input input, Plan plan) {
        if (input.capacityAllowanceWatts().isEmpty()) {
            return plan;
        }
        double allowance = Math.max(0, input.capacityAllowanceWatts().getAsDouble());
        double room = allowance - importWithoutBattery(input);
        double target = Math.max(input.minWatts(), room);
        if (room >= 0 || limited(input, target).protective()) {
            double most = Math.max(0, room);
            return plan.watts() <= most + EngineUnits.EPSILON ? plan
                    : new Plan(most,
                            plan.reason() + "; the capacity tariff leaves " + format(most) + " W to charge with", true,
                            false, true, allowance, fuseRoom(input));
        }
        return plan.watts() <= target ? plan
                : new Plan(target,
                        plan.reason() + "; site import would be " + format(importWithoutBattery(input))
                                + " W, above the " + format(allowance) + " W the capacity tariff leaves, discharging",
                        true, true, false, allowance, fuseRoom(input));
    }

    /** The highest setpoint the budget of the site leaves the battery, infinite without a budget. */
    private double fuseRoom(Input input) {
        if (input.importBudgetWatts().isEmpty()) {
            return Double.POSITIVE_INFINITY;
        }
        // a budget smaller than the margin puts the line at no import, not at an export
        return Math.max(0, input.importBudgetWatts().getAsDouble() - settings.shaveMargin())
                - importWithoutBattery(input);
    }

    /**
     * What the grid would deliver if the battery did nothing. The battery's own charge or discharge is taken out, so
     * the answer does not change with what the battery is told and the plan cannot flap around the line.
     */
    private static double importWithoutBattery(Input input) {
        return -input.gridWatts() - input.batteryWatts();
    }

    private BatteryLimits.Result limited(Input input, double watts) {
        return BatteryLimits.apply(watts, input.soc(), input.socDeclared(),
                settings.effectiveReserve(input.reserveItemReading()), settings.maxSoc());
    }

    private static String format(double watts) {
        return String.format(Locale.ROOT, "%.0f", watts);
    }

    private static String signed(double watts) {
        return String.format(Locale.ROOT, "%+.0f", watts);
    }
}
