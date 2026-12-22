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

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;

/**
 * Keeps a battery setpoint inside its state-of-charge window: no discharge at or below the reserve, no charge at or
 * above the upper limit. Setpoints are signed watts with positive meaning charging.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public final class BatteryLimits {

    private BatteryLimits() {
    }

    /**
     * The setpoint left after the window was applied.
     *
     * @param watts the setpoint in watts
     * @param note why it differs from the request, empty when it does not
     * @param protective whether the window changed it
     */
    public record Result(double watts, String note, boolean protective) {
    }

    /**
     * Applies the window to a requested setpoint.
     *
     * @param requested the requested setpoint in watts, positive charging
     * @param soc the state of charge in percent, or {@code null} when it could not be read
     * @param socDeclared whether the battery declares a state of charge at all; without one the window cannot be
     *            enforced and the request passes
     * @param reserve the reserve in percent
     * @param ceiling the upper limit in percent
     * @return the setpoint to use
     */
    public static Result apply(double requested, @Nullable Double soc, boolean socDeclared, double reserve,
            double ceiling) {
        if (!socDeclared) {
            return new Result(requested, "", false);
        }
        if (soc == null) {
            return requested < 0 ? new Result(0, "state of charge unknown, no discharge", true)
                    : new Result(requested, "", false);
        }
        if (requested < 0 && soc <= reserve) {
            return new Result(0, "state of charge " + format(soc) + " % is at the reserve of " + format(reserve) + " %",
                    true);
        }
        if (requested > 0 && soc >= ceiling) {
            return new Result(0,
                    "state of charge " + format(soc) + " % is at the upper limit of " + format(ceiling) + " %", true);
        }
        return new Result(requested, "", false);
    }

    private static String format(double percent) {
        return String.format(java.util.Locale.ROOT, "%.0f", percent);
    }
}
