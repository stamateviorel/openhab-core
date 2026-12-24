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
package org.openhab.core.energy.automation;

import java.util.List;
import java.util.Map;
import java.util.function.Function;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;

/**
 * What a script can do to the energy engine: the {@code energy} object of the {@code energy} script preset
 * ({@code const { energy } = require('@runtime/energy');} in openhab-js, {@code scriptExtension.importPreset("energy")}
 * elsewhere).
 * <p>
 * An override replaces what the engine would decide for one participant until it expires or is released, for at most 24
 * hours. Electrical limits and device protection still outrank it, and shadow mode and the master stop still apply.
 * The action is one of {@code "16 A"}, {@code "-2000 W"}, {@code "ON"}, {@code "OFF"}, {@code "mode boost"},
 * {@code "stop"} or {@code "hold"}.
 * <p>
 * An algorithm is a function that gets a read-only view of the cycle and returns {@code {participant, action, reason}}
 * proposals, arbitrated at its registered priority as optimization decisions:
 *
 * <pre>
 * energy.registerAlgorithm('sauna-blocks-boiler', 50, (ctx) =&gt; {
 *   if (items.getItem('Sauna_Power').numericState &gt; 500) {
 *     return [{ participant: 'boiler', action: 'OFF', reason: 'sauna is running' }];
 *   }
 *   return [];
 * });
 * </pre>
 *
 * The view has {@code timestamp} (ISO 8601), {@code level}, {@code gridW}, {@code pvW}, {@code batteryW} (watts, absent
 * when unknown, grid positive when exporting), {@code measurementsStale}, {@code participants} ({@code id},
 * {@code kind}, {@code role}, {@code measuredW}, {@code ready}, {@code mode}, {@code stateOfCharge}, {@code setpoint},
 * {@code priority}), {@code prices} ({@code start}, {@code end}, {@code price} in {@code priceCurrency} per kWh) and
 * {@code solarForecast} ({@code start}, {@code end}, {@code value} in {@code solarForecastUnit}).
 * <p>
 * The engine calls the function from a worker thread under the script's lock when the language has one, with a 200 ms
 * budget. A function that throws, is late or cannot get the lock is skipped for that cycle (logged at most once a
 * minute) and is not called again while a call is still running. A registered algorithm is removed when the script is
 * unloaded; an override is not, it runs out on its own.
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public interface EnergyActions {

    /**
     * Overrides what the engine does to a participant, replacing an override already in force for it.
     *
     * @param participantId the participant id, as listed by {@link #participants()}
     * @param action what to do, for example {@code "16 A"} or {@code "OFF"}
     * @param durationSeconds how long it lasts, more than zero and at most 86400
     * @param reason why, shown in the engine status and the decision reason
     * @return the override in force: {@code participant}, {@code action}, {@code expiresAt}, {@code reason}
     * @throws IllegalArgumentException if the participant is unknown, the action is not one it takes or the duration is
     *             out of range
     */
    Map<String, @Nullable Object> override(String participantId, String action, long durationSeconds, String reason);

    /**
     * Ends the override of a participant before it expires.
     *
     * @param participantId the participant id
     * @return {@code true} if an override was in force
     */
    boolean release(String participantId);

    /**
     * Asks the engine for a cycle now instead of at its next tick.
     *
     * @return {@code true} if a cycle was started or queued, {@code false} if the engine is stopped
     */
    boolean evaluate();

    /**
     * Returns the engine state as plain values: {@code shadow}, {@code stopped}, {@code actuating}, {@code level},
     * {@code decisions} of the last cycle, {@code overrides} in force and {@code algorithms}.
     *
     * @return the status
     */
    Map<String, @Nullable Object> status();

    /**
     * Returns the participants the engine knows.
     *
     * @return one map per participant with {@code id}, {@code kind} ({@code consumer} or {@code provider}) and
     *         {@code role}
     */
    List<Map<String, @Nullable Object>> participants();

    /**
     * Registers an algorithm, replacing one this script registered under the same id.
     *
     * @param id the algorithm id, which also names it in shadow configuration and logs
     * @param priority the priority its decisions carry, lower is stronger
     * @param function gets the view of the cycle, returns a list of {@code {participant, action, reason}}
     * @throws IllegalArgumentException if the id is blank or taken by another algorithm
     */
    void registerAlgorithm(String id, int priority, Function<Map<String, @Nullable Object>, @Nullable Object> function);

    /**
     * Removes an algorithm this script registered.
     *
     * @param id the algorithm id
     * @return {@code true} if one was removed
     */
    boolean unregisterAlgorithm(String id);
}
