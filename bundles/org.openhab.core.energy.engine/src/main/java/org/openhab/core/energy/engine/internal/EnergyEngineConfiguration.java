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
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Consumer;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.config.core.ConfigParser;
import org.openhab.core.energy.ElectricalLimits;
import org.openhab.core.energy.engine.BatteryDischarge;
import org.openhab.core.energy.engine.internal.common.ConfigValues;
import org.openhab.core.energy.util.ConfigLists;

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
        ElectricalLimits limits, double nominalVoltage, @Nullable Duration staleAfter,
        BatteryDischarge batteryDischarge, Map<Integer, String> phaseCurrentItems, Duration phaseCurrentStaleAfter,
        @Nullable String limitItem) {

    /** The cadence the engine falls back to. */
    public static final Duration DEFAULT_CYCLE_INTERVAL = Duration.ofMinutes(1);

    /** The acknowledgement window the engine falls back to. */
    public static final Duration DEFAULT_ACK_WINDOW = Duration.ofSeconds(60);

    /** The shortest time between two triggered cycles when none is configured. */
    public static final Duration DEFAULT_TRIGGER_DEBOUNCE = Duration.ofSeconds(5);

    /** The nominal phase voltage used when none is configured. */
    public static final double DEFAULT_NOMINAL_VOLTAGE = 230;

    /** The lowest and highest nominal phase voltage accepted. */
    static final double MIN_NOMINAL_VOLTAGE = 50;
    static final double MAX_NOMINAL_VOLTAGE = 500;

    /**
     * How old a grid reading may be when the site sets no {@code staleAfter}: long enough for a
     * meter that reports every few minutes, short enough that a dead one does not steer for long.
     */
    public static final Duration DEFAULT_SAFETY_STALE_AFTER = Duration.ofMinutes(5);

    /** How old a per-phase current reading may be when the site sets no {@code phaseCurrentStaleAfter}. */
    public static final Duration DEFAULT_PHASE_CURRENT_STALE_AFTER = Duration.ofSeconds(30);

    static final String CONFIG_SHADOW = "shadow";
    static final String CONFIG_STOPPED = "stopped";
    static final String CONFIG_CYCLE_INTERVAL = "cycleInterval";
    static final String CONFIG_TRIGGER_DEBOUNCE = "triggerDebounce";
    static final String CONFIG_ACK_HANDLING = "ackHandling";
    static final String CONFIG_ACK_WINDOW = "ackWindow";
    static final String CONFIG_ACK_SUPPRESS_CHANGED_COMMANDS = "ackSuppressChangedCommands";
    static final String CONFIG_ACTUATION_SINK = "actuationSink";
    public static final String CONFIG_SHADOWED_ALGORITHMS = "shadowedAlgorithms";
    static final String CONFIG_SHADOWED_PARTICIPANTS = "shadowedParticipants";
    static final String CONFIG_BUDGET = "budget";
    static final String CONFIG_PHASE_BUDGETS = "phaseBudgets";
    static final String CONFIG_NOMINAL_VOLTAGE = "nominalVoltage";
    static final String CONFIG_STALE_AFTER = "staleAfter";
    static final String CONFIG_BATTERY_DISCHARGE = "batteryDischarge";
    static final String CONFIG_PHASE_CURRENT_ITEMS = "phaseCurrentItems";
    static final String CONFIG_PHASE_CURRENT_LIMIT = "phaseCurrentLimit";
    static final String CONFIG_PHASE_CURRENT_STALE_AFTER = "phaseCurrentStaleAfter";
    static final String CONFIG_LIMIT_ITEM = "limitItem";

    /**
     * Every parameter this record reads, so that the configuration description and the code can be
     * held to each other instead of drifting apart.
     */
    static final Set<String> CONFIG_KEYS = Set.of(CONFIG_SHADOW, CONFIG_STOPPED, CONFIG_CYCLE_INTERVAL,
            CONFIG_TRIGGER_DEBOUNCE, CONFIG_ACK_HANDLING, CONFIG_ACK_WINDOW, CONFIG_ACK_SUPPRESS_CHANGED_COMMANDS,
            CONFIG_ACTUATION_SINK, CONFIG_SHADOWED_ALGORITHMS, CONFIG_SHADOWED_PARTICIPANTS, CONFIG_BUDGET,
            CONFIG_PHASE_BUDGETS, CONFIG_NOMINAL_VOLTAGE, CONFIG_STALE_AFTER, CONFIG_BATTERY_DISCHARGE,
            CONFIG_PHASE_CURRENT_ITEMS, CONFIG_PHASE_CURRENT_LIMIT, CONFIG_PHASE_CURRENT_STALE_AFTER,
            CONFIG_LIMIT_ITEM);

    /** Takes immutable copies of the collection-valued parameters. */
    public EnergyEngineConfiguration {
        shadowedAlgorithms = Set.copyOf(shadowedAlgorithms);
        shadowedParticipants = Set.copyOf(shadowedParticipants);
        phaseCurrentItems = Map.copyOf(new TreeMap<>(phaseCurrentItems));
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
        Map<Integer, Double> budgets = parsePhaseBudgets(stringValue(properties, CONFIG_PHASE_BUDGETS, ""), rejected);
        double volts = nominalVoltage(properties, rejected);
        Map<Integer, String> currentItems = parsePhaseCurrentItems(
                stringValue(properties, CONFIG_PHASE_CURRENT_ITEMS, ""), rejected);
        double budget = doubleValue(properties, CONFIG_BUDGET, Double.NaN);
        double currentLimit = doubleValue(properties, CONFIG_PHASE_CURRENT_LIMIT, Double.NaN);
        if (Double.isFinite(currentLimit) && currentLimit > 0) {
            Collection<Integer> phases = currentItems.isEmpty() ? List.of(1, 2, 3) : currentItems.keySet();
            for (Integer phase : phases) {
                budgets.putIfAbsent(phase, currentLimit * volts);
            }
            if (Double.isNaN(budget)) {
                budget = currentLimit * phases.size() * volts;
            }
        }
        ElectricalLimits limits = Double.isNaN(budget) ? ElectricalLimits.unlimited()
                : ElectricalLimits.ofWatts(budget);
        for (Map.Entry<Integer, Double> entry : budgets.entrySet()) {
            limits = limits.withPhaseWatts(entry.getKey(), entry.getValue());
        }
        String limitItem = stringValue(properties, CONFIG_LIMIT_ITEM, "");
        Duration staleAfter = properties.get(CONFIG_STALE_AFTER) == null ? null
                : ConfigValues.duration(properties, CONFIG_STALE_AFTER, 1, 0, DEFAULT_SAFETY_STALE_AFTER);
        return new EnergyEngineConfiguration(booleanValue(properties, CONFIG_SHADOW, true),
                booleanValue(properties, CONFIG_STOPPED, false),
                ConfigValues.positiveSeconds(properties, CONFIG_CYCLE_INTERVAL, DEFAULT_CYCLE_INTERVAL),
                ConfigValues.duration(properties, CONFIG_TRIGGER_DEBOUNCE, 1, 0, DEFAULT_TRIGGER_DEBOUNCE),
                ConfigValues.positiveSeconds(properties, CONFIG_ACK_WINDOW, DEFAULT_ACK_WINDOW),
                booleanValue(properties, CONFIG_ACK_SUPPRESS_CHANGED_COMMANDS, false),
                stringValue(properties, CONFIG_ACK_HANDLING, EngineAcknowledgementTracker.ID),
                stringValue(properties, CONFIG_ACTUATION_SINK, ""),
                ConfigLists.toSet(properties.get(CONFIG_SHADOWED_ALGORITHMS)),
                ConfigLists.toSet(properties.get(CONFIG_SHADOWED_PARTICIPANTS)), limits, volts, staleAfter,
                batteryDischarge(properties, rejected), currentItems, ConfigValues.duration(properties,
                        CONFIG_PHASE_CURRENT_STALE_AFTER, 1, 0, DEFAULT_PHASE_CURRENT_STALE_AFTER),
                limitItem.isBlank() ? null : limitItem.trim());
    }

    /**
     * Returns a copy of this configuration with a different shadow flag, so the runtime control and
     * the configuration never drift apart.
     */
    public EnergyEngineConfiguration withShadow(boolean newShadow) {
        return new EnergyEngineConfiguration(newShadow, stopped, cycleInterval, triggerDebounce, ackWindow,
                ackSuppressChangedCommands, ackHandlingId, actuationSinkId, shadowedAlgorithms, shadowedParticipants,
                limits, nominalVoltage, staleAfter, batteryDischarge, phaseCurrentItems, phaseCurrentStaleAfter,
                limitItem);
    }

    /** Returns a copy of this configuration with a different master-stop flag. */
    public EnergyEngineConfiguration withStopped(boolean newStopped) {
        return new EnergyEngineConfiguration(shadow, newStopped, cycleInterval, triggerDebounce, ackWindow,
                ackSuppressChangedCommands, ackHandlingId, actuationSinkId, shadowedAlgorithms, shadowedParticipants,
                limits, nominalVoltage, staleAfter, batteryDischarge, phaseCurrentItems, phaseCurrentStaleAfter,
                limitItem);
    }

    private static BatteryDischarge batteryDischarge(Map<String, Object> properties, Consumer<String> rejected) {
        String value = stringValue(properties, CONFIG_BATTERY_DISCHARGE, BatteryDischarge.IGNORE.key());
        Optional<BatteryDischarge> choice = BatteryDischarge.parse(value);
        if (choice.isPresent()) {
            return choice.get();
        }
        rejected.accept("ignoring '" + value + "' in the '" + CONFIG_BATTERY_DISCHARGE
                + "' configuration: expected ignore, subtract or priority");
        return BatteryDischarge.IGNORE;
    }

    /** Reads the nominal phase voltage, falling back to the default outside the accepted range. */
    public static double nominalVoltage(Map<String, Object> properties, Consumer<String> rejected) {
        double volts = doubleValue(properties, CONFIG_NOMINAL_VOLTAGE, DEFAULT_NOMINAL_VOLTAGE);
        if (Double.isFinite(volts) && volts >= MIN_NOMINAL_VOLTAGE && volts <= MAX_NOMINAL_VOLTAGE) {
            return volts;
        }
        rejected.accept("ignoring '" + properties.get(CONFIG_NOMINAL_VOLTAGE) + "' in the '" + CONFIG_NOMINAL_VOLTAGE
                + "' configuration: expected a phase voltage between " + (int) MIN_NOMINAL_VOLTAGE + " and "
                + (int) MAX_NOMINAL_VOLTAGE + " V, using " + (int) DEFAULT_NOMINAL_VOLTAGE + " V");
        return DEFAULT_NOMINAL_VOLTAGE;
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

    /** Parses {@code "1:Amps_L1,2:Amps_L2,3:Amps_L3"} into the Item that reports the current of each phase. */
    private static Map<Integer, String> parsePhaseCurrentItems(String value, Consumer<String> rejected) {
        Map<Integer, String> items = new TreeMap<>();
        for (String element : value.split(",")) {
            if (element.isBlank()) {
                continue;
            }
            String[] parts = element.split(":");
            if (parts.length != 2 || parts[1].isBlank()) {
                reject(rejected, CONFIG_PHASE_CURRENT_ITEMS, element, "expected 'phase:ItemName'");
                continue;
            }
            try {
                int phase = Integer.parseInt(parts[0].trim());
                if (phase < 1 || phase > 3) {
                    reject(rejected, CONFIG_PHASE_CURRENT_ITEMS, element, "the phase must be 1, 2 or 3");
                    continue;
                }
                items.put(phase, parts[1].trim());
            } catch (NumberFormatException e) {
                reject(rejected, CONFIG_PHASE_CURRENT_ITEMS, element, "expected 'phase:ItemName' with a phase number");
            }
        }
        return items;
    }

    /** Reports a rejected entry of a multi-part parameter. */
    private static void reject(Consumer<String> rejected, String key, String entry, String reason) {
        rejected.accept("ignoring '" + entry.trim() + "' in the '" + key + "' configuration: " + reason);
    }
}
