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
 * What a script can do to the energy engine. It is the {@code energy} object of the {@code energy} script preset:
 * 
 * <pre>
 * // openhab-js
 * const { energy } = require('@runtime/energy');
 * </pre>
 * 
 * Other JSR223 languages import the preset with {@code scriptExtension.importPreset("energy")}.
 * <h2>Overriding a participant for a while</h2>
 * An override replaces what the engine would have decided for one participant until it expires or is released. An
 * electrical limit and a device protection (minimum on or off time) still outrank it, the electrical-limit floor still
 * trims what does not fit, and shadow mode and the master stop still apply. A closed level gate does not stop it. An
 * override lasts at most 24 hours; a rule that needs longer renews it.
 * <p>
 * Force a car to charge at 16 A for two hours when a calendar event says an early departure:
 * 
 * <pre>
 * const { energy } = require('@runtime/energy');
 *
 * rules.JSRule({
 *   name: 'Early departure',
 *   triggers: [triggers.ItemStateChangeTrigger('Calendar_EarlyDeparture', 'OFF', 'ON')],
 *   execute: () =&gt; {
 *     energy.override('car', '16 A', 2 * 3600, 'early departure');
 *   }
 * });
 * </pre>
 * 
 * The action is one of {@code "16 A"}, {@code "-2000 W"}, {@code "ON"}, {@code "OFF"}, {@code "mode boost"},
 * {@code "stop"} or {@code "hold"}. A power or current outside the declared range of the participant, or a negative one
 * for a consumer, is refused.
 * <h2>Adding an algorithm</h2>
 * An algorithm is a function that gets a read-only view of the cycle and returns the decisions it proposes. They are
 * arbitrated like those of any algorithm, at the priority it was registered with, as optimization decisions. A proposal
 * whose power or current is outside the declared range is skipped and logged:
 * 
 * <pre>
 * const { energy } = require('@runtime/energy');
 *
 * // keep the boiler off while the sauna runs
 * energy.registerAlgorithm('sauna-blocks-boiler', 50, (ctx) =&gt; {
 *   if (items.getItem('Sauna_Power').numericState &gt; 500) {
 *     return [{ participant: 'boiler', action: 'OFF', reason: 'sauna is running' }];
 *   }
 *   return [];
 * });
 * </pre>
 * 
 * The view has {@code timestamp} (ISO 8601), {@code level}, {@code gridW}, {@code pvW}, {@code batteryW} (power in
 * watts, absent when unknown, grid positive when exporting), {@code measurementsStale}, {@code participants} (each with
 * {@code id}, {@code kind}, {@code role}, {@code measuredW}, {@code ready}, {@code mode}, {@code stateOfCharge},
 * {@code setpoint}, {@code priority}), {@code prices} (slots with {@code start}, {@code end}, {@code price}, in
 * {@code priceCurrency} per kWh) and {@code solarForecast} (slots with {@code start}, {@code end}, {@code value}, in
 * {@code solarForecastUnit}).
 * <h2>Threads</h2>
 * The engine calls the function from its own cycle, so the call is made under the script's lock when the script
 * language has one, on a worker thread, and has 200 ms. A function that throws, does not return in time or cannot get
 * the lock is skipped for that cycle and logged at most once a minute. While a call is still running the algorithm is
 * not called again. An algorithm a script registered is removed when the script is unloaded; an override is not, it
 * runs out on its own.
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
     * @param action what to do, for example {@code "16 A"}, {@code "-2000 W"}, {@code "ON"}, {@code "OFF"},
     *            {@code "mode boost"}, {@code "stop"} or {@code "hold"}
     * @param durationSeconds how long it lasts, more than zero and at most 86400
     * @param reason why, shown in the engine status and the decision reason
     * @return the override in force: {@code participant}, {@code action}, {@code expiresAt}, {@code reason}
     * @throws IllegalArgumentException if the participant is unknown, the action is not one the participant takes, a
     *             power or current is outside its declared range or the duration is out of range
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
     * Returns the state of the engine as plain values: {@code shadow}, {@code stopped}, {@code actuating},
     * {@code level} of the last cycle, {@code decisions} of the last cycle ({@code participant}, {@code algorithm},
     * {@code action}, {@code status}, {@code reason}), {@code overrides} in force and {@code algorithms}.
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
     * Registers an algorithm under an id, replacing one this script registered under the same id. It is removed when
     * the script is unloaded.
     *
     * @param id the algorithm id, which also names it in shadow configuration and logs
     * @param priority the priority its decisions carry, lower is stronger
     * @param function the function that gets the view of the cycle and returns a list of
     *            {@code {participant, action, reason}}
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
