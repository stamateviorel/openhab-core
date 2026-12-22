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
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.energy.engine.internal.support.BatterySettings;

/**
 * Keeps the setpoint written to a battery from changing on every wobble of the grid reading. A change is let through
 * only when it is at least a step away from the last one sent and the minimum interval has passed. What a protection
 * of the battery asks for, such as stopping a discharge at the reserve, is let through at once, but still only when
 * it is a change.
 *
 * <p>
 * Whether a command is repeated while the device has not confirmed it is the business of the actuation sink and the
 * acknowledgement tracking; this guard only decides what is worth sending at all. It remembers what it let through,
 * not what the device did, so a command that fails is not retried by it.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public final class BatteryWriteGuard {

    private static final double SAME_WATTS = 0.5;

    private final Map<String, Sent> sent = new ConcurrentHashMap<>();

    private record Sent(double watts, Instant at) {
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
    public Optional<BatteryPlanner.Plan> admit(String id, BatteryPlanner.Plan plan, Instant now,
            BatterySettings settings) {
        Sent last = sent.get(id);
        if (last == null || last.at().isAfter(now)) {
            return remember(id, plan, now);
        }
        double change = Math.abs(plan.watts() - last.watts());
        if (change < SAME_WATTS) {
            return Optional.empty();
        }
        if (!plan.protective()
                && (change < settings.setpointStep() || now.isBefore(last.at().plus(settings.minInterval())))) {
            return Optional.empty();
        }
        return remember(id, plan, now);
    }

    /** Records that a battery was sent back to neutral. */
    public void sentNeutral(String id, Instant now) {
        sent.put(id, new Sent(0, now));
    }

    /** Tells whether the last thing sent to a battery was neutral. */
    public boolean isNeutral(String id) {
        Sent last = sent.get(id);
        return last != null && Math.abs(last.watts()) < SAME_WATTS;
    }

    /** Forgets every battery but the given ones. */
    public void retain(Set<String> ids) {
        sent.keySet().retainAll(ids);
    }

    /** Returns what was last sent to a battery, if anything. */
    @Nullable
    public Double lastWatts(String id) {
        Sent last = sent.get(id);
        return last == null ? null : last.watts();
    }

    private Optional<BatteryPlanner.Plan> remember(String id, BatteryPlanner.Plan plan, Instant now) {
        sent.put(id, new Sent(plan.watts(), now));
        return Optional.of(plan);
    }
}
