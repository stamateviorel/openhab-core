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

import java.util.Locale;
import java.util.OptionalDouble;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;

/**
 * Works out what one battery should do this cycle. A setpoint is signed watts with positive meaning charging, so
 * a discharge is negative.
 *
 * <p>
 * The base behaviour is self-consumption: the battery absorbs the solar surplus the site would export and covers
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
     * @param protective whether a protection of the battery changed the plan
     */
    record Plan(double watts, String reason, boolean protective) {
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
     * @param price what the price plane asks of the battery
     */
    record Input(double gridWatts, double batteryWatts, double minWatts, double maxWatts, @Nullable Double soc,
            boolean socDeclared, OptionalDouble reserveItemReading, BatteryPriceStrategy.Request price) {
    }

    Plan plan(Input input) {
        double following = input.batteryWatts() + input.gridWatts();
        String reason = "self-consumption, grid " + signed(input.gridWatts()) + " W, battery "
                + signed(input.batteryWatts()) + " W";
        switch (input.price().kind()) {
            case CHARGE -> {
                following = Math.max(following, input.maxWatts());
                reason = "grid charging, " + input.price().reason();
            }
            case HOLD -> {
                following = Math.max(0, following);
                reason += ", holding, " + input.price().reason();
            }
            case NONE -> {
            }
        }
        double requested = Math.max(input.minWatts(), Math.min(input.maxWatts(), following));
        BatteryLimits.Result limited = BatteryLimits.apply(requested, input.soc(), input.socDeclared(),
                settings.effectiveReserve(input.reserveItemReading()), settings.maxSoc());
        if (limited.protective()) {
            return new Plan(limited.watts(), reason + "; " + limited.note(), true);
        }
        return new Plan(requested, reason, false);
    }

    private static String signed(double watts) {
        return String.format(Locale.ROOT, "%+.0f", watts);
    }
}
