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

import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.energy.engine.support.BatterySettings;

/**
 * Keeps the setpoint written to a battery from changing on every wobble of the grid reading. A change is let through
 * only when it is at least a step away from the last one sent and the minimum interval has passed. What a protection
 * of the battery asks for, such as stopping a discharge at the reserve, is let through at once, but still only when
 * it is a change. A charge that is cut back for the import budget is let through at once when it comes down, and waits
 * like any other change when it may go up again.
 *
 * <p>
 * Whether a command is repeated while the device has not confirmed it is the business of the actuation sink and the
 * acknowledgement tracking; this guard only decides what is worth sending at all. It remembers what it let through,
 * which is not always what reached the device: a plan may only have been logged, may have lost to another decision or
 * its write may have been refused. A plan the steered Item does not show, see {@link #observe}, is let through again,
 * marked as a repetition. The Item may well show what a stronger decision put there, so a repetition must not outrank
 * one.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
final class BatteryWriteGuard {

    private static final double SAME_WATTS = 0.5;

    private final Map<String, Sent> sent = new ConcurrentHashMap<>();

    /**
     * What was let through last.
     *
     * @param watts the setpoint
     * @param at when
     * @param shown the setpoint the Item reports in its place, {@code null} when it shows the right one or none
     * @param forFuse whether it was sent because the fuse needs it, which no other decision outranks
     * @param answer the first setpoint the Item reported after it, which is what the device made of it; {@code null}
     *            until then
     */
    private record Sent(double watts, Instant at, @Nullable Double shown, boolean forFuse, @Nullable Double answer) {

        Sent(double watts, Instant at) {
            this(watts, at, null, false, null);
        }
    }

    /**
     * A plan worth sending.
     *
     * @param plan the plan
     * @param repeated whether the plan itself has not changed and is only sent again because the Item does not show it
     */
    record Admitted(BatteryPlanner.Plan plan, boolean repeated) {
    }

    /**
     * Decides whether a plan is worth sending.
     *
     * @param id the battery
     * @param plan what the planner wants
     * @param now the moment of the cycle
     * @param settings the step and the interval
     * @return the plan, or empty when it is too close to the last one or too soon after it
     */
    Optional<Admitted> admit(String id, BatteryPlanner.Plan plan, Instant now, BatterySettings settings) {
        Sent last = sent.get(id);
        if (last == null || last.at().isAfter(now)) {
            return remember(id, plan, now, false);
        }
        Double shown = last.shown();
        if (shown != null && Math.abs(plan.watts() - shown) < SAME_WATTS) {
            // the Item already shows the plan, however it got there
            sent.put(id, new Sent(shown, last.at()));
            return Optional.empty();
        }
        double change = Math.abs(plan.watts() - last.watts());
        // a charge cut back for the import budget is urgent on its way down only
        boolean urgent = plan.protective() && !(plan.chargeCapped() && plan.watts() > last.watts());
        if (change >= SAME_WATTS && (urgent
                || change >= settings.setpointStep() && !now.isBefore(last.at().plus(settings.minInterval())))) {
            return remember(id, plan, now, false);
        }
        // the interval is up when a setpoint is shown, see observe
        return shown != null && (urgent || Math.abs(plan.watts() - shown) >= settings.setpointStep())
                ? remember(id, plan, now, true)
                : Optional.empty();
    }

    /**
     * Decides whether a plan is worth sending that the power budget of the site needs, while the setpoint in force is
     * above it. It is sent at once. The same plan is sent again before the interval is up only when the setpoint went
     * up since the device answered it. A device that rounds or clamps a setpoint, or never shows it, has not been
     * overruled by anything.
     *
     * @param id the battery
     * @param plan what the planner wants
     * @param running the setpoint in force in watts
     * @param otherPending whether another command is still on its way, behind which this one may be held back
     * @param now the moment of the cycle
     * @param settings the interval
     * @return the plan, or empty when the device already gave its answer to it
     */
    Optional<Admitted> admitForFuse(String id, BatteryPlanner.Plan plan, double running, boolean otherPending,
            Instant now, BatterySettings settings) {
        Sent last = sent.get(id);
        if (last != null && last.forFuse() && Math.abs(plan.watts() - last.watts()) < SAME_WATTS
                && !last.at().isAfter(now) && now.isBefore(last.at().plus(settings.minInterval()))) {
            Double answer = last.answer();
            if (answer == null || running <= answer + SAME_WATTS) {
                return Optional.empty();
            }
        }
        sent.put(id, new Sent(plan.watts(), now, null, !otherPending, null));
        return Optional.of(new Admitted(plan, false));
    }

    /**
     * Takes note of what the steered Item reports. Once the minimum interval has passed and the Item reports a
     * setpoint at least a step away from the last one let through, that one did not arrive or was replaced, so the
     * plan is worth sending again. A device whose Item never reports what it was sent is written once per interval at
     * most.
     *
     * @param id the battery
     * @param reportedWatts the setpoint its steered Item reports, in the sign convention of the plans; empty when it
     *            says nothing
     * @param now the moment of the cycle
     * @param settings the step and the interval
     */
    void observe(String id, OptionalDouble reportedWatts, Instant now, BatterySettings settings) {
        Sent last = sent.get(id);
        if (last == null) {
            return;
        }
        boolean differs = reportedWatts.isPresent() && !now.isBefore(last.at().plus(settings.minInterval()))
                && Math.abs(reportedWatts.getAsDouble() - last.watts()) >= settings.setpointStep();
        Double answer = last.answer() == null && reportedWatts.isPresent() ? Double.valueOf(reportedWatts.getAsDouble())
                : last.answer();
        sent.put(id, new Sent(last.watts(), last.at(), differs ? reportedWatts.getAsDouble() : null, last.forFuse(),
                answer));
    }

    /** Records that a battery was sent back to neutral. */
    void sentNeutral(String id, Instant now) {
        sent.put(id, new Sent(0, now));
    }

    /** Tells whether a battery was last sent to neutral and its Item shows nothing else. */
    boolean isNeutral(String id) {
        Sent last = sent.get(id);
        if (last == null || Math.abs(last.watts()) >= SAME_WATTS) {
            return false;
        }
        Double shown = last.shown();
        return shown == null || Math.abs(shown) < SAME_WATTS;
    }

    /** Tells whether the last thing sent to a battery was neutral, whatever its Item shows. */
    boolean wasSentNeutral(String id) {
        Sent last = sent.get(id);
        return last != null && Math.abs(last.watts()) < SAME_WATTS;
    }

    /** Forgets every battery but the given ones. */
    void retain(Set<String> ids) {
        sent.keySet().retainAll(ids);
    }

    /** Returns what was last sent to a battery, if anything. */
    @Nullable
    Double lastWatts(String id) {
        Sent last = sent.get(id);
        return last == null ? null : last.watts();
    }

    private Optional<Admitted> remember(String id, BatteryPlanner.Plan plan, Instant now, boolean repeated) {
        sent.put(id, new Sent(plan.watts(), now));
        return Optional.of(new Admitted(plan, repeated));
    }
}
