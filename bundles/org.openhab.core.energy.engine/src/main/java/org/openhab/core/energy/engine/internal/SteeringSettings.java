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

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.config.core.ConfigParser;
import org.openhab.core.energy.util.ConfigLists;

/**
 * The parameters the built-in steering algorithms read from the engine's configuration. They share
 * the engine's configuration PID, so one settings page carries them.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
record SteeringSettings(double nominalVoltage, double currentStep, double powerStep, Duration setpointInterval,
        Duration setpointStopDelay, Duration setpointStartDelay, Duration switchOnDelay, Duration switchOffDelay,
        Duration modeDwell, Duration batchMaxWait, Duration demandSatisfiedAfter, Set<String> shadowedAlgorithms) {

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
    static final Set<String> CONFIG_KEYS = Set.of(CONFIG_CURRENT_STEP, CONFIG_POWER_STEP, CONFIG_SETPOINT_INTERVAL,
            CONFIG_SETPOINT_STOP_DELAY, CONFIG_SETPOINT_START_DELAY, CONFIG_SWITCH_ON_DELAY, CONFIG_SWITCH_OFF_DELAY,
            CONFIG_MODE_DWELL, CONFIG_BATCH_MAX_WAIT, CONFIG_DEMAND_SATISFIED_AFTER);

    static final double DEFAULT_CURRENT_STEP = 1;
    static final double DEFAULT_POWER_STEP = 230;
    static final Duration DEFAULT_SETPOINT_INTERVAL = Duration.ofSeconds(60);
    static final Duration DEFAULT_SETPOINT_STOP_DELAY = Duration.ofMinutes(5);
    static final Duration DEFAULT_SETPOINT_START_DELAY = Duration.ofMinutes(2);
    static final Duration DEFAULT_SWITCH_ON_DELAY = Duration.ofMinutes(2);
    static final Duration DEFAULT_SWITCH_OFF_DELAY = Duration.ofMinutes(5);
    static final Duration DEFAULT_MODE_DWELL = Duration.ofMinutes(15);
    static final Duration DEFAULT_BATCH_MAX_WAIT = Duration.ofHours(12);
    static final Duration DEFAULT_DEMAND_SATISFIED_AFTER = Duration.ofMinutes(15);

    /** Returns the settings of a site that configured none. */
    static SteeringSettings defaults() {
        return fromProperties(Map.of());
    }

    /** Reads the settings out of the engine's component properties. */
    static SteeringSettings fromProperties(Map<String, Object> properties) {
        return new SteeringSettings(EnergyEngineConfiguration.nominalVoltage(properties, rejected -> {
        }), positive(properties, CONFIG_CURRENT_STEP, DEFAULT_CURRENT_STEP),
                positive(properties, CONFIG_POWER_STEP, DEFAULT_POWER_STEP),
                duration(properties, CONFIG_SETPOINT_INTERVAL, 1, DEFAULT_SETPOINT_INTERVAL),
                duration(properties, CONFIG_SETPOINT_STOP_DELAY, 1, DEFAULT_SETPOINT_STOP_DELAY),
                duration(properties, CONFIG_SETPOINT_START_DELAY, 1, DEFAULT_SETPOINT_START_DELAY),
                duration(properties, CONFIG_SWITCH_ON_DELAY, 1, DEFAULT_SWITCH_ON_DELAY),
                duration(properties, CONFIG_SWITCH_OFF_DELAY, 1, DEFAULT_SWITCH_OFF_DELAY),
                duration(properties, CONFIG_MODE_DWELL, 60, DEFAULT_MODE_DWELL),
                duration(properties, CONFIG_BATCH_MAX_WAIT, 3600, DEFAULT_BATCH_MAX_WAIT),
                duration(properties, CONFIG_DEMAND_SATISFIED_AFTER, 60, DEFAULT_DEMAND_SATISFIED_AFTER),
                ConfigLists.toSet(properties.get(EnergyEngineConfiguration.CONFIG_SHADOWED_ALGORITHMS)));
    }

    /** Tells whether an algorithm's decisions are only logged while the engine is live. */
    boolean keepsInShadow(String algorithmId) {
        return shadowedAlgorithms.contains(algorithmId);
    }

    private static double positive(Map<String, Object> properties, String key, double fallback) {
        Double value = ConfigParser.valueAs(properties.get(key), Double.class);
        return value == null || !Double.isFinite(value) || value <= 0 ? fallback : value;
    }

    private static Duration duration(Map<String, Object> properties, String key, long secondsPerUnit,
            Duration fallback) {
        Double value = ConfigParser.valueAs(properties.get(key), Double.class);
        if (value == null || !Double.isFinite(value) || value < 0) {
            return fallback;
        }
        return Duration.ofMillis(Math.round(value * secondsPerUnit * 1000));
    }
}
