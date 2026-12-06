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
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.function.ToDoubleBiFunction;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.energy.window.Slot;
import org.openhab.core.energy.window.SlotSeries;

/**
 * Shifts a battery's charging to the cheapest hours. Over the coming horizon the cheapest share of the slots counts
 * as cheap and the dearest share as expensive. While the current slot is cheap and an expensive one lies ahead the
 * battery is held, which means it may charge but is not discharged, so that its energy is there for the expensive
 * hours. If the solar forecast says the battery will not be full by the time the expensive hours begin, the
 * missing energy is charged from the grid, in the cheapest of the cheap slots before that.
 *
 * <p>
 * The battery is only moved between slots whose price difference, after the losses of storing, is at least the
 * configured spread. Without prices, without expensive slots ahead, and when prices are flat nothing is asked and
 * the battery stays on self-consumption.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
final class BatteryPriceStrategy {

    private static final double NEGLIGIBLE_KWH = 0.1;

    private final BatterySettings settings;

    BatteryPriceStrategy(BatterySettings settings) {
        this.settings = settings;
    }

    /** What the price plane asks of the battery. */
    enum Kind {
        /** No request: self-consumption stands. */
        NONE,
        /** The battery may charge but is not to discharge. */
        HOLD,
        /** The battery is to charge from the grid at its largest power. */
        CHARGE
    }

    /**
     * The request of the price plane.
     *
     * @param kind what is asked
     * @param reason why, for the log line, empty for none
     */
    record Request(Kind kind, String reason) {

        static final Request NONE = new Request(Kind.NONE, "");
    }

    /**
     * Decides what the price plane asks of the battery now.
     *
     * @param now the moment of the cycle
     * @param prices the prices per kWh, lower being cheaper
     * @param solarKwh the forecast solar energy between two instants in kWh, or {@code null} without a forecast
     * @param soc the state of charge in percent, {@code null} when unknown
     * @param chargeWatts the largest power the battery charges at, 0 when not declared
     * @return the request
     */
    Request request(Instant now, SlotSeries prices, @Nullable ToDoubleBiFunction<Instant, Instant> solarKwh,
            @Nullable Double soc, double chargeWatts) {
        List<Slot> ahead = slotsAhead(now, prices);
        if (ahead.size() < 2) {
            return Request.NONE;
        }
        Slot current = ahead.get(0);
        if (!current.covers(now)) {
            return Request.NONE;
        }
        double[] sorted = ahead.stream().mapToDouble(Slot::value).sorted().toArray();
        double cheapLimit = sorted[Math.max(0, (int) Math.ceil(settings.cheapPercent() / 100 * sorted.length) - 1)];
        double expensiveLimit = sorted[Math.min(sorted.length - 1,
                sorted.length - (int) Math.ceil(settings.expensivePercent() / 100 * sorted.length))];
        if (!(expensiveLimit > cheapLimit)) {
            return Request.NONE;
        }
        List<Slot> expensive = ahead.stream().filter(slot -> slot.value() >= expensiveLimit).toList();
        double expensiveAverage = expensive.stream().mapToDouble(Slot::value).average().orElse(0);
        Slot firstExpensive = expensive.get(0);
        if (firstExpensive.equals(current) || current.value() >= expensiveLimit
                || !worthShifting(current, expensiveAverage)) {
            return Request.NONE;
        }
        if (current.value() > cheapLimit) {
            return Request.NONE;
        }

        String why = "price " + format(current.value()) + " is cheap, " + format(expensiveAverage) + " ahead";
        double needed = gridKwhNeeded(now, firstExpensive.start(), solarKwh, soc);
        if (needed > NEGLIGIBLE_KWH && chargeWatts > 0
                && chargesNow(ahead, current, firstExpensive, cheapLimit, expensiveAverage, needed, chargeWatts)) {
            return new Request(Kind.CHARGE,
                    why + ", grid charging " + format(needed) + " kWh before " + firstExpensive.start());
        }
        return new Request(Kind.HOLD, why + ", saving the charge");
    }

    /** Tells whether the slot is cheap enough, against the dear ones, to be worth the storage losses. */
    private boolean worthShifting(Slot slot, double expensiveAverage) {
        return expensiveAverage - slot.value() / (settings.efficiencyPercent() / 100) >= settings.minSpread();
    }

    /** Returns how much the grid has to deliver before the expensive hours for the battery to be full. */
    private double gridKwhNeeded(Instant now, Instant until, @Nullable ToDoubleBiFunction<Instant, Instant> solarKwh,
            @Nullable Double soc) {
        Double capacity = settings.capacityKwh();
        if (capacity == null || soc == null) {
            return 0;
        }
        double room = Math.max(0, settings.maxSoc() - soc) / 100 * capacity;
        double solar = solarKwh == null ? 0 : solarKwh.applyAsDouble(now, until) * settings.solarSharePercent() / 100;
        return room - solar;
    }

    /** Tells whether the current slot is among the cheapest slots that together can deliver the energy needed. */
    private boolean chargesNow(List<Slot> ahead, Slot current, Slot firstExpensive, double cheapLimit,
            double expensiveAverage, double neededKwh, double chargeWatts) {
        List<Slot> candidates = new ArrayList<>();
        for (Slot slot : ahead) {
            if (!slot.start().isBefore(firstExpensive.start())) {
                break;
            }
            if (slot.value() <= cheapLimit && worthShifting(slot, expensiveAverage)) {
                candidates.add(slot);
            }
        }
        candidates.sort(Comparator.comparingDouble(Slot::value).thenComparing(Slot::start));
        double delivered = 0;
        for (Slot slot : candidates) {
            if (delivered >= neededKwh) {
                break;
            }
            if (slot.equals(current)) {
                return true;
            }
            delivered += chargeWatts / 1000 * hours(slot.duration());
        }
        return false;
    }

    /** Returns the slots from the one covering now to the end of the horizon, in time order. */
    private List<Slot> slotsAhead(Instant now, SlotSeries prices) {
        Instant horizonEnd = now.plus(settings.horizon());
        List<Slot> ahead = new ArrayList<>();
        for (Slot slot : prices.slots()) {
            if (slot.end().isAfter(now) && slot.start().isBefore(horizonEnd)) {
                ahead.add(slot);
            }
        }
        return ahead;
    }

    private static double hours(Duration duration) {
        return duration.toMillis() / 3_600_000.0;
    }

    private static String format(double value) {
        return String.format(Locale.ROOT, "%.3f", value);
    }
}
