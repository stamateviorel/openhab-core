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
package org.openhab.core.energy.engine.support;

import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.config.core.ConfigParser;
import org.openhab.core.energy.engine.internal.ConfigLists;

/**
 * The parameters the built-in steering algorithms read from the engine's configuration. They share
 * the engine's configuration PID, so one settings page carries them.
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public record SteeringSettings(double nominalVoltage, double currentStep, double powerStep, Duration setpointInterval,
        Duration setpointStopDelay, Duration setpointStartDelay, Duration switchOnDelay, Duration switchOffDelay,
        Duration modeDwell, Duration batchMaxWait, Duration demandSatisfiedAfter, Set<String> shadowedAlgorithms) {

    /** The setting that keeps the decisions of the listed algorithms in the log only. */
    public static final String CONFIG_SHADOWED_ALGORITHMS = "shadowedAlgorithms";

    /** The setting for the voltage a current is converted to power with. */
    public static final String CONFIG_NOMINAL_VOLTAGE = "nominalVoltage";

    /** The nominal phase voltage used when none is configured. */
    public static final double DEFAULT_NOMINAL_VOLTAGE = 230;

    private static final double MIN_NOMINAL_VOLTAGE = 50;
    private static final double MAX_NOMINAL_VOLTAGE = 500;

    static final String CONFIG_CURRENT_STEP = "setpointCurrentStep";
    static final String CONFIG_POWER_STEP = "setpointPowerStep";
    static final String CONFIG_SETPOINT_INTERVAL = "setpointInterval";
    static final String CONFIG_SETPOINT_STOP_DELAY = "setpointStopDelay";
    static final String CONFIG_SETPOINT_START_DELAY = "setpointStartDelay";
    static final String CONFIG_SWITCH_ON_DELAY = "switchOnDelay";
    static final String CONFIG_SWITCH_OFF_DELAY = "switchOffDelay";
    static final String CONFIG_MODE_DWELL = "modeDwell";
    static final String CONFIG_BATCH_MAX_WAIT = "batchMaxWait";
    static final String CONFIG_DEMAND_SATISFIED_AFTER = "demandSatisfiedAfter";

    /** The parameters this record adds to the engine's configuration description. */
    public static final Set<String> CONFIG_KEYS = Set.of(CONFIG_CURRENT_STEP, CONFIG_POWER_STEP,
            CONFIG_SETPOINT_INTERVAL, CONFIG_SETPOINT_STOP_DELAY, CONFIG_SETPOINT_START_DELAY, CONFIG_SWITCH_ON_DELAY,
            CONFIG_SWITCH_OFF_DELAY, CONFIG_MODE_DWELL, CONFIG_BATCH_MAX_WAIT, CONFIG_DEMAND_SATISFIED_AFTER);

    /** The smallest change of a current setpoint when none is configured, in amperes. */
    public static final double DEFAULT_CURRENT_STEP = 1;
    /** The smallest change of a power setpoint when none is configured, in watts. */
    public static final double DEFAULT_POWER_STEP = 230;
    static final Duration DEFAULT_SETPOINT_INTERVAL = Duration.ofSeconds(60);
    static final Duration DEFAULT_SETPOINT_STOP_DELAY = Duration.ofMinutes(5);
    static final Duration DEFAULT_SETPOINT_START_DELAY = Duration.ofMinutes(2);
    /** How long the surplus has to cover an on/off consumer before it is switched on, when not configured. */
    public static final Duration DEFAULT_SWITCH_ON_DELAY = Duration.ofMinutes(2);
    /** How long the surplus has to stay too small before an on/off consumer is switched off, when not configured. */
    public static final Duration DEFAULT_SWITCH_OFF_DELAY = Duration.ofMinutes(5);
    static final Duration DEFAULT_MODE_DWELL = Duration.ofMinutes(15);
    static final Duration DEFAULT_BATCH_MAX_WAIT = Duration.ofHours(12);
    static final Duration DEFAULT_DEMAND_SATISFIED_AFTER = Duration.ofMinutes(15);

    /** Returns the settings of a site that configured none. */
    public static SteeringSettings defaults() {
        return fromProperties(Map.of());
    }

    /** Reads the settings out of the engine's component properties. */
    public static SteeringSettings fromProperties(Map<String, Object> properties) {
        return new SteeringSettings(nominalVoltage(properties, rejected -> {
        }), ConfigValues.positive(properties, CONFIG_CURRENT_STEP, DEFAULT_CURRENT_STEP),
                ConfigValues.positive(properties, CONFIG_POWER_STEP, DEFAULT_POWER_STEP),
                ConfigValues.duration(properties, CONFIG_SETPOINT_INTERVAL, 1, 0, DEFAULT_SETPOINT_INTERVAL),
                ConfigValues.duration(properties, CONFIG_SETPOINT_STOP_DELAY, 1, 0, DEFAULT_SETPOINT_STOP_DELAY),
                ConfigValues.duration(properties, CONFIG_SETPOINT_START_DELAY, 1, 0, DEFAULT_SETPOINT_START_DELAY),
                ConfigValues.duration(properties, CONFIG_SWITCH_ON_DELAY, 1, 0, DEFAULT_SWITCH_ON_DELAY),
                ConfigValues.duration(properties, CONFIG_SWITCH_OFF_DELAY, 1, 0, DEFAULT_SWITCH_OFF_DELAY),
                ConfigValues.duration(properties, CONFIG_MODE_DWELL, 60, 0, DEFAULT_MODE_DWELL),
                ConfigValues.duration(properties, CONFIG_BATCH_MAX_WAIT, 3600, 0, DEFAULT_BATCH_MAX_WAIT),
                ConfigValues.duration(properties, CONFIG_DEMAND_SATISFIED_AFTER, 60, 0, DEFAULT_DEMAND_SATISFIED_AFTER),
                ConfigLists.toSet(properties.get(CONFIG_SHADOWED_ALGORITHMS)));
    }

    /** Reads the nominal phase voltage, falling back to the default outside the accepted range. */
    public static double nominalVoltage(Map<String, Object> properties, Consumer<String> rejected) {
        double volts = ConfigParser.valueAsOrElse(properties.get(CONFIG_NOMINAL_VOLTAGE), Double.class,
                DEFAULT_NOMINAL_VOLTAGE);
        if (Double.isFinite(volts) && volts >= MIN_NOMINAL_VOLTAGE && volts <= MAX_NOMINAL_VOLTAGE) {
            return volts;
        }
        rejected.accept("ignoring '" + properties.get(CONFIG_NOMINAL_VOLTAGE) + "' in the '" + CONFIG_NOMINAL_VOLTAGE
                + "' configuration: expected a phase voltage between " + (int) MIN_NOMINAL_VOLTAGE + " and "
                + (int) MAX_NOMINAL_VOLTAGE + " V, using " + (int) DEFAULT_NOMINAL_VOLTAGE + " V");
        return DEFAULT_NOMINAL_VOLTAGE;
    }

    /** Tells whether an algorithm's decisions are only logged while the engine is live. */
    public boolean keepsInShadow(String algorithmId) {
        return shadowedAlgorithms.contains(algorithmId);
    }
}
