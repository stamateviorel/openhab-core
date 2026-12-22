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

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.function.ToDoubleBiFunction;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.energy.window.Slot;
import org.openhab.core.energy.window.SlotSeries;

/**
 * Plans a battery against the prices by following its fill level through the slots ahead. The level is simulated
 * with the forecast solar and house load: solar fills the battery up to its upper limit and the rest is exported, a
 * shortfall empties it down to the reserve and what it cannot cover is imported. Each imported shortfall, the dearest
 * first, is then covered from the cheapest earlier source that is worth the storage losses: charging from the grid in
 * a cheaper slot, or holding back the battery in a cheaper slot that would otherwise have drawn on it. A source is
 * only used if the level between it and the shortfall stays below the upper limit, so the battery is never filled
 * with grid energy that the sun would have put there for free.
 *
 * <p>
 * Of the resulting plan only the current slot is acted upon; the plan is made again every cycle from the measured
 * state of charge, so a forecast that turns out wrong is corrected as soon as the battery shows it.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public final class BatteryFillPlanner {

    /** Below this much energy a source or a shortfall is not worth planning for, in kWh. */
    public static final double NEGLIGIBLE_KWH = 0.05;

    private static final int MAX_STEPS = 2000;

    /**
     * What the planner knows about the battery.
     *
     * @param capacityKwh the usable capacity
     * @param soc the state of charge in percent
     * @param reserveSoc the lowest state of charge in percent the battery is discharged to
     * @param maxSoc the highest state of charge in percent the battery is charged to
     * @param efficiencyPercent the round-trip efficiency in percent
     * @param chargeWatts the largest charging power
     * @param dischargeWatts the largest discharging power, positive
     * @param minSpread the smallest price difference per kWh that is worth storing energy for
     * @param gridCharge whether the battery may be charged from the grid; without it only holding is planned
     */
    public record Battery(double capacityKwh, double soc, double reserveSoc, double maxSoc, double efficiencyPercent,
            double chargeWatts, double dischargeWatts, double minSpread, boolean gridCharge) {

        Battery(double capacityKwh, double soc, double reserveSoc, double maxSoc, double efficiencyPercent,
                double chargeWatts, double dischargeWatts, double minSpread) {
            this(capacityKwh, soc, reserveSoc, maxSoc, efficiencyPercent, chargeWatts, dischargeWatts, minSpread, true);
        }
    }

    /**
     * The plan for the slot that is going on.
     *
     * @param chargeWatts the power to charge at from the grid, 0 for none
     * @param dischargeLimitWatts the most the battery may discharge, positive, or infinity for no limit
     * @param reason why, for the log line
     */
    public record Now(double chargeWatts, double dischargeLimitWatts, String reason, double priceNow,
            double coveredPrice) {

        Now(double chargeWatts, double dischargeLimitWatts, String reason) {
            this(chargeWatts, dischargeLimitWatts, reason, Double.NaN, Double.NaN);
        }

        static Now selfConsumption(String reason) {
            return new Now(0, Double.POSITIVE_INFINITY, reason);
        }

        boolean isSelfConsumption() {
            return chargeWatts <= 0 && Double.isInfinite(dischargeLimitWatts);
        }
    }

    private final Instant now;
    private final List<Slot> slots;
    private final double[] hours;
    private final double[] negligible;
    private final double[] solar;
    private final double[] load;
    private final Battery battery;
    private final double chargeEfficiency;
    private final double dischargeEfficiency;

    private final double[] gridCharge;
    private final double[] hold;
    private final double[] coveredValue;
    private final double[] coveredAmount;
    private final int[] coveredFirst;
    private final int[] coveredLast;
    private @Nullable Run planned;

    /** What the battery does in one slot of the plan. */
    public enum Mode {
        GRID_CHARGE,
        HOLD,
        SELF_CONSUMPTION
    }

    /**
     * One slot of the plan.
     *
     * @param energyKwh the energy charged from the grid or held back, 0 on self-consumption
     * @param price the price of the slot
     * @param coveredPrice the energy-weighted price of the later shortfalls this slot's energy covers, NaN for none
     * @param socAfter the state of charge in percent the battery is expected at by the end of the slot
     * @param coveredFrom the start of the first later slot this slot's energy covers, {@code null} for none
     * @param coveredUntil the end of the last later slot this slot's energy covers, {@code null} for none
     */
    public record PlannedSlot(Instant start, Instant end, Mode mode, double energyKwh, double price,
            double coveredPrice, double socAfter, @Nullable Instant coveredFrom, @Nullable Instant coveredUntil) {
    }

    /**
     * @param now the moment of the cycle
     * @param prices the prices per kWh, lower being cheaper
     * @param horizon how far ahead to plan
     * @param solarKwh the forecast solar energy between two instants
     * @param loadKwh the forecast house load between two instants, leaving out what the engine steers
     * @param battery the battery
     */
    public BatteryFillPlanner(Instant now, SlotSeries prices, Duration horizon,
            ToDoubleBiFunction<Instant, Instant> solarKwh, ToDoubleBiFunction<Instant, Instant> loadKwh,
            Battery battery) {
        this.now = now;
        this.battery = battery;
        Instant end = now.plus(horizon);
        List<Slot> ahead = new ArrayList<>();
        for (Slot slot : prices.slots()) {
            if (slot.end().isAfter(now) && slot.start().isBefore(end)) {
                ahead.add(slot);
            }
        }
        this.slots = List.copyOf(ahead);
        int n = slots.size();
        hours = new double[n];
        negligible = new double[n];
        solar = new double[n];
        load = new double[n];
        for (int i = 0; i < n; i++) {
            Slot slot = slots.get(i);
            Instant from = slot.start().isBefore(now) ? now : slot.start();
            hours[i] = Duration.between(from, slot.end()).toMillis() / 3_600_000.0;
            double full = Duration.between(slot.start(), slot.end()).toMillis() / 3_600_000.0;
            // what is left of the slot going on shrinks towards its end, and so must what counts as nothing in it
            negligible[i] = full > 0 ? NEGLIGIBLE_KWH * Math.min(1, hours[i] / full) : NEGLIGIBLE_KWH;
            solar[i] = Math.max(0, solarKwh.applyAsDouble(from, slot.end()));
            load[i] = Math.max(0, loadKwh.applyAsDouble(from, slot.end()));
        }
        double roundTrip = Math.max(0.01, Math.min(1, battery.efficiencyPercent() / 100));
        chargeEfficiency = Math.sqrt(roundTrip);
        dischargeEfficiency = Math.sqrt(roundTrip);
        gridCharge = new double[n];
        hold = new double[n];
        coveredValue = new double[n];
        coveredAmount = new double[n];
        coveredFirst = new int[n];
        coveredLast = new int[n];
        Arrays.fill(coveredFirst, -1);
        Arrays.fill(coveredLast, -1);
    }

    /** Makes the plan and returns what to do in the slot that is going on. */
    public Now plan() {
        if (slots.size() < 2 || !slots.get(0).covers(now) || battery.capacityKwh() <= 0) {
            return Now.selfConsumption("");
        }
        for (int step = 0; step < MAX_STEPS; step++) {
            if (!improve(simulate())) {
                break;
            }
        }
        Run run = simulate();
        planned = run;
        return current(run);
    }

    /** Returns every slot of the plan {@link #plan()} made, empty when it made none. */
    public List<PlannedSlot> slots() {
        Run run = planned;
        if (run == null) {
            return List.of();
        }
        List<PlannedSlot> result = new ArrayList<>(slots.size());
        for (int i = 0; i < slots.size(); i++) {
            Slot slot = slots.get(i);
            Mode mode;
            double energy;
            if (run.bought()[i] > negligible[i]) {
                mode = Mode.GRID_CHARGE;
                energy = run.bought()[i];
            } else if (hold[i] > negligible[i]) {
                mode = Mode.HOLD;
                energy = hold[i];
            } else {
                mode = Mode.SELF_CONSUMPTION;
                energy = 0;
            }
            double covered = mode != Mode.SELF_CONSUMPTION && coveredAmount[i] > 0 ? coveredValue[i] / coveredAmount[i]
                    : Double.NaN;
            double soc = battery.capacityKwh() > 0 ? run.levelAfter()[i] / battery.capacityKwh() * 100 : Double.NaN;
            boolean covers = mode != Mode.SELF_CONSUMPTION && coveredFirst[i] >= 0;
            result.add(new PlannedSlot(slot.start(), slot.end(), mode, energy, price(i), covered, soc,
                    covers ? slots.get(coveredFirst[i]).start() : null,
                    covers ? slots.get(coveredLast[i]).end() : null));
        }
        return List.copyOf(result);
    }

    /** The fill level and the energy flows of every slot under the current plan. */
    private record Run(double[] levelAfter, double[] uncovered, double[] served, double[] chargeRoom, double[] bought) {
    }

    private Run simulate() {
        int n = slots.size();
        double[] levelAfter = new double[n];
        double[] uncovered = new double[n];
        double[] served = new double[n];
        double[] chargeRoom = new double[n];
        double[] boughtPerSlot = new double[n];
        double min = battery.reserveSoc() / 100 * battery.capacityKwh();
        double max = battery.maxSoc() / 100 * battery.capacityKwh();
        double level = battery.soc() / 100 * battery.capacityKwh();
        for (int i = 0; i < n; i++) {
            double chargeLimit = battery.chargeWatts() / 1000 * hours[i];
            double net = solar[i] - load[i];
            if (net >= 0) {
                double stored = Math.min(net, Math.min(chargeLimit, Math.max(0, max - level) / chargeEfficiency));
                level += stored * chargeEfficiency;
                chargeLimit -= stored;
            } else {
                double shortfall = -net;
                double wanted = Math.max(0, shortfall - hold[i]);
                double fromBattery = Math.min(wanted, Math.min(battery.dischargeWatts() / 1000 * hours[i],
                        Math.max(0, level - min) * dischargeEfficiency));
                level -= fromBattery / dischargeEfficiency;
                served[i] = fromBattery;
                uncovered[i] = shortfall - fromBattery;
            }
            double bought = Math.min(gridCharge[i], Math.min(chargeLimit, Math.max(0, max - level) / chargeEfficiency));
            level += bought * chargeEfficiency;
            boughtPerSlot[i] = bought;
            chargeRoom[i] = Math.max(0, chargeLimit - bought);
            levelAfter[i] = level;
        }
        return new Run(levelAfter, uncovered, served, chargeRoom, boughtPerSlot);
    }

    /** Covers the dearest shortfall that can be covered from a cheaper slot, a little at a time. */
    private boolean improve(Run run) {
        int n = slots.size();
        List<Integer> shortfalls = new ArrayList<>();
        for (int d = 1; d < n; d++) {
            if (run.uncovered()[d] > NEGLIGIBLE_KWH) {
                shortfalls.add(d);
            }
        }
        shortfalls.sort(Comparator.comparingDouble((Integer d) -> -price(d)).thenComparing(d -> d));
        double max = battery.maxSoc() / 100 * battery.capacityKwh();
        double roundTrip = chargeEfficiency * dischargeEfficiency;
        for (int d : shortfalls) {
            double best = Double.POSITIVE_INFINITY;
            int source = -1;
            boolean charge = false;
            double amount = 0;
            double headroom = Double.POSITIVE_INFINITY;
            for (int s = d - 1; s >= 0; s--) {
                headroom = Math.min(headroom, max - run.levelAfter()[s]);
                // energy at the shortfall, after the battery's discharge losses
                double deliverable = Math.max(0, headroom) * dischargeEfficiency;
                if (deliverable <= negligible[0]) {
                    break;
                }
                if (deliverable <= negligible[s]) {
                    continue;
                }
                double holdCost = price(s);
                if (run.served()[s] > negligible[s] && holdCost < best) {
                    best = holdCost;
                    source = s;
                    charge = false;
                    amount = Math.min(deliverable, run.served()[s]);
                }
                double chargeCost = price(s) / roundTrip;
                if (battery.gridCharge() && run.chargeRoom()[s] > negligible[s] && chargeCost < best) {
                    best = chargeCost;
                    source = s;
                    charge = true;
                    amount = Math.min(deliverable, run.chargeRoom()[s] * roundTrip);
                }
            }
            if (source < 0 || price(d) - best < battery.minSpread()) {
                continue;
            }
            amount = Math.min(amount, run.uncovered()[d]);
            if (amount <= negligible[source]) {
                continue;
            }
            if (charge) {
                gridCharge[source] += amount / roundTrip;
            } else {
                hold[source] += amount;
            }
            coveredValue[source] += amount * price(d);
            coveredAmount[source] += amount;
            coveredFirst[source] = coveredFirst[source] < 0 ? d : Math.min(coveredFirst[source], d);
            coveredLast[source] = Math.max(coveredLast[source], d);
            return true;
        }
        return false;
    }

    private Now current(Run run) {
        double bought = Math.min(gridCharge[0], gridCharge[0] > 0 ? battery.chargeWatts() / 1000 * hours[0] : 0);
        if (bought > negligible[0] && hours[0] > 0) {
            int until = lastNeed(0);
            return new Now(bought / hours[0] * 1000, Double.POSITIVE_INFINITY,
                    String.format(Locale.ROOT, "price %.3f, grid charging %.2f kWh in this slot for %s", price(0),
                            bought, slots.get(until).start()),
                    price(0), coveredPrice(0));
        }
        double shortfall = Math.max(0, load[0] - solar[0]);
        if (hold[0] > negligible[0] && hours[0] > 0) {
            double allowed = shortfall - hold[0] < negligible[0] ? 0 : shortfall - hold[0];
            int until = lastNeed(0);
            return new Now(0, allowed / hours[0] * 1000, String.format(Locale.ROOT,
                    "price %.3f, saving %.2f kWh of the charge for %s", price(0), hold[0], slots.get(until).start()),
                    price(0), coveredPrice(0));
        }
        return Now.selfConsumption("");
    }

    /** Returns the dearest slot ahead that still imports, which is what the saved energy is for. */
    private int lastNeed(int from) {
        int dearest = from;
        for (int i = from + 1; i < slots.size(); i++) {
            if (price(i) > price(dearest)) {
                dearest = i;
            }
        }
        return dearest;
    }

    private double coveredPrice(int index) {
        return coveredAmount[index] > 0 ? coveredValue[index] / coveredAmount[index] : Double.NaN;
    }

    private double price(int index) {
        return slots.get(index).value();
    }
}
