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
package org.openhab.core.energy;

import java.util.Collections;
import java.util.Map;
import java.util.OptionalDouble;
import java.util.TreeMap;

import javax.measure.quantity.Power;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.energy.util.ModelChecks;
import org.openhab.core.library.types.QuantityType;
import org.openhab.core.library.unit.Units;

/**
 * The site's declared electrical limits: a total power budget and, where declared, a per-phase budget.
 *
 * @param totalBudget the maximum total site draw the engine may plan for, or {@code null} for unconstrained
 * @param phaseBudgets the maximum draw per phase number, empty for unconstrained
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public record ElectricalLimits(@Nullable QuantityType<Power> totalBudget,
        Map<Integer, QuantityType<Power>> phaseBudgets) {

    private static final ElectricalLimits UNLIMITED = new ElectricalLimits(null, Map.of());

    /**
     * Validates the limits and takes an immutable, key-ordered copy of the phase budgets.
     *
     * @throws IllegalArgumentException if a budget is not a power, is negative, or a phase number is below one
     */
    public ElectricalLimits {
        QuantityType<Power> total = totalBudget;
        if (total != null) {
            ModelChecks.requireCompatible(total, Units.WATT, "totalBudget");
            ModelChecks.requireNotNegative(total, "totalBudget");
        }
        Map<Integer, QuantityType<Power>> copy = new TreeMap<>();
        for (Map.Entry<Integer, QuantityType<Power>> entry : phaseBudgets.entrySet()) {
            Integer phase = entry.getKey();
            if (phase < 1) {
                throw new IllegalArgumentException("phase numbers start at 1 but was " + phase);
            }
            QuantityType<Power> budget = entry.getValue();
            ModelChecks.requireCompatible(budget, Units.WATT, "phaseBudget");
            ModelChecks.requireNotNegative(budget, "phaseBudget");
            copy.put(phase, budget);
        }
        phaseBudgets = Collections.unmodifiableMap(copy);
    }

    /** Returns the limits of a site that declares none. */
    public static ElectricalLimits unlimited() {
        return UNLIMITED;
    }

    /**
     * Creates limits with a total budget only.
     *
     * @param watts the total budget in watts
     */
    public static ElectricalLimits ofWatts(double watts) {
        return new ElectricalLimits(new QuantityType<>(watts, Units.WATT), Map.of());
    }

    /**
     * Creates limits from a per-phase current rating, the usual way an installation is stamped.
     *
     * @param amperesPerPhase the per-phase current limit in amperes
     * @param nominalVolts the nominal phase voltage used to convert to power
     * @param phaseCount the number of phases, each getting the same budget
     */
    public static ElectricalLimits ofAmperesPerPhase(double amperesPerPhase, double nominalVolts, int phaseCount) {
        if (phaseCount < 1) {
            throw new IllegalArgumentException("phaseCount must be at least 1 but was " + phaseCount);
        }
        double perPhaseWatts = amperesPerPhase * nominalVolts;
        Map<Integer, QuantityType<Power>> budgets = new TreeMap<>();
        for (int phase = 1; phase <= phaseCount; phase++) {
            budgets.put(phase, new QuantityType<>(perPhaseWatts, Units.WATT));
        }
        return new ElectricalLimits(new QuantityType<>(perPhaseWatts * phaseCount, Units.WATT), budgets);
    }

    /** Returns a copy of these limits with one phase budget added or replaced. */
    public ElectricalLimits withPhaseWatts(int phase, double watts) {
        Map<Integer, QuantityType<Power>> budgets = new TreeMap<>(phaseBudgets);
        budgets.put(phase, new QuantityType<>(watts, Units.WATT));
        return new ElectricalLimits(totalBudget, budgets);
    }

    /**
     * Returns a copy whose total budget is the lower of the present one and the given power, the per-phase budgets
     * unchanged.
     *
     * @param watts the power the site may draw in total, in watts
     * @throws IllegalArgumentException if the power is negative
     */
    public ElectricalLimits cappedAt(double watts) {
        OptionalDouble present = totalBudgetWatts();
        return present.isPresent() && present.getAsDouble() <= watts ? this
                : new ElectricalLimits(new QuantityType<>(watts, Units.WATT), phaseBudgets);
    }

    /** Tests whether any limit at all is declared. */
    public boolean isUnlimited() {
        return totalBudget == null && phaseBudgets.isEmpty();
    }

    /** Returns the total budget in watts. */
    public OptionalDouble totalBudgetWatts() {
        QuantityType<Power> total = totalBudget;
        return total == null ? OptionalDouble.empty()
                : OptionalDouble.of(ModelChecks.toDouble(total, Units.WATT, "totalBudget"));
    }

    /**
     * Returns the budget of one phase in watts.
     *
     * @param phase the phase number, starting at 1
     */
    public OptionalDouble phaseBudgetWatts(int phase) {
        QuantityType<Power> budget = phaseBudgets.get(phase);
        return budget == null ? OptionalDouble.empty()
                : OptionalDouble.of(ModelChecks.toDouble(budget, Units.WATT, "phaseBudget"));
    }
}
