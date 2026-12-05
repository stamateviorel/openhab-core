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
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Consumer;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.config.core.ConfigParser;
import org.openhab.core.energy.ElectricalLimits;

/**
 * Everything about the engine that is a choice rather than a rule, read once from the component
 * properties into an immutable value. Durations are configured in seconds, budgets in watts and the
 * nominal voltage in volts.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public record EnergyEngineConfiguration(boolean shadow, boolean stopped, Duration cycleInterval,
        Duration triggerDebounce, Duration ackWindow, boolean ackSuppressChangedCommands, String ackHandlingId,
        String actuationSinkId, Set<String> shadowedAlgorithms, Set<String> shadowedParticipants,
        ElectricalLimits limits, double nominalVoltage, @Nullable Duration staleAfter) {

    /** The cadence the engine falls back to. */
    public static final Duration DEFAULT_CYCLE_INTERVAL = Duration.ofMinutes(1);

    /** The acknowledgement window the engine falls back to. */
    public static final Duration DEFAULT_ACK_WINDOW = Duration.ofSeconds(60);

    /** The shortest time between two triggered cycles when none is configured. */
    public static final Duration DEFAULT_TRIGGER_DEBOUNCE = Duration.ofSeconds(5);

    /** The nominal phase voltage used when none is configured. */
    public static final double DEFAULT_NOMINAL_VOLTAGE = 230;

    static final String CONFIG_SHADOW = "shadow";
    static final String CONFIG_STOPPED = "stopped";
    static final String CONFIG_CYCLE_INTERVAL = "cycleInterval";
    static final String CONFIG_TRIGGER_DEBOUNCE = "triggerDebounce";
    static final String CONFIG_ACK_HANDLING = "ackHandling";
    static final String CONFIG_ACK_WINDOW = "ackWindow";
    static final String CONFIG_ACK_SUPPRESS_CHANGED_COMMANDS = "ackSuppressChangedCommands";
    static final String CONFIG_ACTUATION_SINK = "actuationSink";
    static final String CONFIG_SHADOWED_ALGORITHMS = "shadowedAlgorithms";
    static final String CONFIG_SHADOWED_PARTICIPANTS = "shadowedParticipants";
    static final String CONFIG_BUDGET = "budget";
    static final String CONFIG_PHASE_BUDGETS = "phaseBudgets";
    static final String CONFIG_NOMINAL_VOLTAGE = "nominalVoltage";
    static final String CONFIG_STALE_AFTER = "staleAfter";

    /**
     * Every parameter this record reads, so that the configuration description and the code can be
     * held to each other instead of drifting apart.
     */
    static final Set<String> CONFIG_KEYS = Set.of(CONFIG_SHADOW, CONFIG_STOPPED, CONFIG_CYCLE_INTERVAL,
            CONFIG_TRIGGER_DEBOUNCE, CONFIG_ACK_HANDLING, CONFIG_ACK_WINDOW, CONFIG_ACK_SUPPRESS_CHANGED_COMMANDS,
            CONFIG_ACTUATION_SINK, CONFIG_SHADOWED_ALGORITHMS, CONFIG_SHADOWED_PARTICIPANTS, CONFIG_BUDGET,
            CONFIG_PHASE_BUDGETS, CONFIG_NOMINAL_VOLTAGE, CONFIG_STALE_AFTER);

    /** Takes immutable copies of the collection-valued parameters. */
    public EnergyEngineConfiguration {
        shadowedAlgorithms = Set.copyOf(shadowedAlgorithms);
        shadowedParticipants = Set.copyOf(shadowedParticipants);
    }

    /**
     * Returns the configuration of an engine nobody has configured: shadow on, nothing stopped, no
     * limits.
     */
    public static EnergyEngineConfiguration defaults() {
        return fromProperties(Map.of());
    }

    /** Reads a configuration out of OSGi component properties. */
    public static EnergyEngineConfiguration fromProperties(Map<String, Object> properties) {
        return fromProperties(properties, rejected -> {
        });
    }

    /**
     * Reads a configuration out of OSGi component properties, reporting anything it had to reject.
     */
    public static EnergyEngineConfiguration fromProperties(Map<String, Object> properties, Consumer<String> rejected) {
        double budget = doubleValue(properties, CONFIG_BUDGET, Double.NaN);
        ElectricalLimits limits = Double.isNaN(budget) ? ElectricalLimits.unlimited()
                : ElectricalLimits.ofWatts(budget);
        for (Map.Entry<Integer, Double> entry : parsePhaseBudgets(stringValue(properties, CONFIG_PHASE_BUDGETS, ""),
                rejected).entrySet()) {
            limits = limits.withPhaseWatts(entry.getKey(), entry.getValue());
        }
        Duration staleAfter = duration(properties, CONFIG_STALE_AFTER, Duration.ZERO, true);
        return new EnergyEngineConfiguration(booleanValue(properties, CONFIG_SHADOW, true),
                booleanValue(properties, CONFIG_STOPPED, false),
                duration(properties, CONFIG_CYCLE_INTERVAL, DEFAULT_CYCLE_INTERVAL, false),
                duration(properties, CONFIG_TRIGGER_DEBOUNCE, DEFAULT_TRIGGER_DEBOUNCE, true),
                duration(properties, CONFIG_ACK_WINDOW, DEFAULT_ACK_WINDOW, false),
                booleanValue(properties, CONFIG_ACK_SUPPRESS_CHANGED_COMMANDS, false),
                stringValue(properties, CONFIG_ACK_HANDLING, EngineAcknowledgementTracker.ID),
                stringValue(properties, CONFIG_ACTUATION_SINK, ""),
                ConfigLists.toSet(properties.get(CONFIG_SHADOWED_ALGORITHMS)),
                ConfigLists.toSet(properties.get(CONFIG_SHADOWED_PARTICIPANTS)), limits,
                doubleValue(properties, CONFIG_NOMINAL_VOLTAGE, DEFAULT_NOMINAL_VOLTAGE),
                staleAfter.isZero() ? null : staleAfter);
    }

    /**
     * Returns a copy of this configuration with a different shadow flag, so the runtime control and
     * the configuration never drift apart.
     */
    public EnergyEngineConfiguration withShadow(boolean newShadow) {
        return new EnergyEngineConfiguration(newShadow, stopped, cycleInterval, triggerDebounce, ackWindow,
                ackSuppressChangedCommands, ackHandlingId, actuationSinkId, shadowedAlgorithms, shadowedParticipants,
                limits, nominalVoltage, staleAfter);
    }

    /** Returns a copy of this configuration with a different master-stop flag. */
    public EnergyEngineConfiguration withStopped(boolean newStopped) {
        return new EnergyEngineConfiguration(shadow, newStopped, cycleInterval, triggerDebounce, ackWindow,
                ackSuppressChangedCommands, ackHandlingId, actuationSinkId, shadowedAlgorithms, shadowedParticipants,
                limits, nominalVoltage, staleAfter);
    }

    private static boolean booleanValue(Map<String, Object> properties, String key, boolean fallback) {
        return ConfigParser.valueAsOrElse(properties.get(key), Boolean.class, fallback);
    }

    private static double doubleValue(Map<String, Object> properties, String key, double fallback) {
        return ConfigParser.valueAsOrElse(properties.get(key), Double.class, fallback);
    }

    private static String stringValue(Map<String, Object> properties, String key, String fallback) {
        return ConfigParser.valueAsOrElse(properties.get(key), String.class, fallback).trim();
    }

    /** Reads a parameter declared in seconds. */
    private static Duration duration(Map<String, Object> properties, String key, Duration fallback, boolean allowZero) {
        Double seconds = ConfigParser.valueAs(properties.get(key), Double.class);
        if (seconds == null || !Double.isFinite(seconds) || seconds < 0 || (seconds == 0 && !allowZero)) {
            return fallback;
        }
        return Duration.ofMillis(Math.round(seconds * 1000));
    }

    /** Parses {@code "1:5750,2:5750,3:5750"} into per-phase budgets in watts. */
    private static Map<Integer, Double> parsePhaseBudgets(String value, Consumer<String> rejected) {
        Map<Integer, Double> budgets = new TreeMap<>();
        if (value.isBlank()) {
            return budgets;
        }
        for (String element : value.split(",")) {
            if (element.isBlank()) {
                continue;
            }
            String[] parts = element.split(":");
            if (parts.length != 2) {
                reject(rejected, CONFIG_PHASE_BUDGETS, element, "expected 'phase:watts'");
                continue;
            }
            try {
                budgets.put(Integer.parseInt(parts[0].trim()), Double.parseDouble(parts[1].trim()));
            } catch (NumberFormatException e) {
                reject(rejected, CONFIG_PHASE_BUDGETS, element, "expected 'phase:watts' with two numbers");
            }
        }
        return budgets;
    }

    /** Reports a rejected entry of a multi-part parameter. */
    private static void reject(Consumer<String> rejected, String key, String entry, String reason) {
        rejected.accept("ignoring '" + entry.trim() + "' in the '" + key + "' configuration: " + reason);
    }
}
