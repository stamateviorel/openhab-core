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
package org.openhab.core.energy.engine.internal.support;

import java.time.Duration;
import java.util.Map;
import java.util.Set;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.energy.engine.internal.EnergyEngineConfiguration;
import org.openhab.core.energy.engine.internal.common.ConfigValues;
import org.openhab.core.energy.util.ConfigLists;

/**
 * The parameters the built-in steering algorithms read from the engine's configuration. They share
 * the engine's configuration PID, so one settings page carries them.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public record SteeringSettings(double nominalVoltage, double currentStep, double powerStep, Duration setpointInterval,
        Duration setpointStopDelay, Duration setpointStartDelay, Duration switchOnDelay, Duration switchOffDelay,
        Duration modeDwell, Duration batchMaxWait, Duration demandSatisfiedAfter, Set<String> shadowedAlgorithms) {

    public static final String CONFIG_CURRENT_STEP = "setpointCurrentStep";
    public static final String CONFIG_POWER_STEP = "setpointPowerStep";
    public static final String CONFIG_SETPOINT_INTERVAL = "setpointInterval";
    public static final String CONFIG_SETPOINT_STOP_DELAY = "setpointStopDelay";
    public static final String CONFIG_SETPOINT_START_DELAY = "setpointStartDelay";
    public static final String CONFIG_SWITCH_ON_DELAY = "switchOnDelay";
    public static final String CONFIG_SWITCH_OFF_DELAY = "switchOffDelay";
    public static final String CONFIG_MODE_DWELL = "modeDwell";
    public static final String CONFIG_BATCH_MAX_WAIT = "batchMaxWait";
    public static final String CONFIG_DEMAND_SATISFIED_AFTER = "demandSatisfiedAfter";

    /** The parameters this record adds to the engine's configuration description. */
    public static final Set<String> CONFIG_KEYS = Set.of(CONFIG_CURRENT_STEP, CONFIG_POWER_STEP,
            CONFIG_SETPOINT_INTERVAL, CONFIG_SETPOINT_STOP_DELAY, CONFIG_SETPOINT_START_DELAY, CONFIG_SWITCH_ON_DELAY,
            CONFIG_SWITCH_OFF_DELAY, CONFIG_MODE_DWELL, CONFIG_BATCH_MAX_WAIT, CONFIG_DEMAND_SATISFIED_AFTER);

    public static final double DEFAULT_CURRENT_STEP = 1;
    public static final double DEFAULT_POWER_STEP = 230;
    public static final Duration DEFAULT_SETPOINT_INTERVAL = Duration.ofSeconds(60);
    public static final Duration DEFAULT_SETPOINT_STOP_DELAY = Duration.ofMinutes(5);
    public static final Duration DEFAULT_SETPOINT_START_DELAY = Duration.ofMinutes(2);
    public static final Duration DEFAULT_SWITCH_ON_DELAY = Duration.ofMinutes(2);
    public static final Duration DEFAULT_SWITCH_OFF_DELAY = Duration.ofMinutes(5);
    public static final Duration DEFAULT_MODE_DWELL = Duration.ofMinutes(15);
    public static final Duration DEFAULT_BATCH_MAX_WAIT = Duration.ofHours(12);
    public static final Duration DEFAULT_DEMAND_SATISFIED_AFTER = Duration.ofMinutes(15);

    /** Returns the settings of a site that configured none. */
    public static SteeringSettings defaults() {
        return fromProperties(Map.of());
    }

    /** Reads the settings out of the engine's component properties. */
    public static SteeringSettings fromProperties(Map<String, Object> properties) {
        return new SteeringSettings(EnergyEngineConfiguration.nominalVoltage(properties, rejected -> {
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
                ConfigLists.toSet(properties.get(EnergyEngineConfiguration.CONFIG_SHADOWED_ALGORITHMS)));
    }

    /** Tells whether an algorithm's decisions are only logged while the engine is live. */
    public boolean keepsInShadow(String algorithmId) {
        return shadowedAlgorithms.contains(algorithmId);
    }
}
