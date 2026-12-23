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
package org.openhab.core.energy.objective;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.energy.window.SlotSeries;

/**
 * How much of a load's energy in one slot would have been exported had the load not run. Used by the carbon
 * objective to withhold the export credit.
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public sealed interface ExportShare {

    /**
     * Returns the share of the load's energy in one slot that would otherwise have been exported.
     *
     * @param slotIndex the slot index in the series being ranked
     * @return the share, clamped to 0..1
     */
    double exportedShareAt(int slotIndex);

    /**
     * Returns whether this share was derived from data at all, as opposed to being a zero placeholder.
     *
     * @return {@code true} if the share comes from data, {@code false} if it is the placeholder for an absent input
     */
    boolean isDerivedFromData();

    /**
     * Returns the share for a site that cannot answer the question.
     *
     * @return a share of zero everywhere, marked as not derived from data
     */
    static ExportShare unknown() {
        return new None();
    }

    /**
     * No data: the share is zero everywhere.
     *
     * @author Stamate Viorel - Initial contribution
     */
    record None() implements ExportShare {

        @Override
        public double exportedShareAt(int slotIndex) {
            return 0;
        }

        @Override
        public boolean isDerivedFromData() {
            return false;
        }
    }

    /**
     * The share derived from a forecast surplus series: a load drawing less than the forecast surplus is fed
     * entirely from it, a load drawing more is fed from it in proportion.
     *
     * @param surplusWatts the forecast surplus series, in watts, higher meaning more surplus
     * @param loadWatts the load's own draw in watts
     *
     * @author Stamate Viorel - Initial contribution
     */
    record FromSurplusForecast(SlotSeries surplusWatts, double loadWatts) implements ExportShare {

        /**
         * Validates the inputs.
         *
         * @throws IllegalArgumentException if the load draws nothing
         */
        public FromSurplusForecast {
            if (loadWatts <= 0) {
                throw new IllegalArgumentException("loadWatts must be positive but was " + loadWatts);
            }
        }

        @Override
        public double exportedShareAt(int slotIndex) {
            if (slotIndex < 0 || slotIndex >= surplusWatts.size()) {
                return 0;
            }
            return clamp(surplusWatts.valueAt(slotIndex) / loadWatts);
        }

        @Override
        public boolean isDerivedFromData() {
            return true;
        }
    }

    /**
     * The share derived from the live surplus of one cycle snapshot.
     *
     * @param surplusWatts the surplus the snapshot measured, in watts
     * @param loadWatts the load's own draw in watts
     *
     * @author Stamate Viorel - Initial contribution
     */
    record Live(double surplusWatts, double loadWatts) implements ExportShare {

        /**
         * Validates the inputs.
         *
         * @throws IllegalArgumentException if the load draws nothing
         */
        public Live {
            if (loadWatts <= 0) {
                throw new IllegalArgumentException("loadWatts must be positive but was " + loadWatts);
            }
        }

        @Override
        public double exportedShareAt(int slotIndex) {
            return clamp(surplusWatts / loadWatts);
        }

        @Override
        public boolean isDerivedFromData() {
            return true;
        }
    }

    /**
     * Clamps a raw ratio into 0..1; NaN becomes 0.
     */
    private static double clamp(double raw) {
        if (Double.isNaN(raw) || raw < 0) {
            return 0;
        }
        return Math.min(1, raw);
    }
}
