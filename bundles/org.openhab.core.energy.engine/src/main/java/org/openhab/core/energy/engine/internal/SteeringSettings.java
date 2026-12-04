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

/**
 * The parameters the built-in steering algorithms read from the engine's configuration.
 * <p>
 * They share the engine's configuration PID, so one settings page carries them. {@code nominalVoltage} and
 * {@code shadowedAlgorithms} are the engine's own parameters, read here as well: a current setpoint has to be weighed
 * in watts, and an algorithm sharing an allocation has to know whether its partner's decisions are carried out.
 *
 * @param nominalVoltage the nominal phase voltage used to convert currents into powers
 * @param currentStep the smallest change of a current setpoint worth sending, in amperes
 * @param powerStep the smallest change of a power setpoint worth sending, in watts
 * @param setpointInterval the shortest time between two changes of one setpoint
 * @param setpointStopDelay how long the surplus offered to a running setpoint consumer stays below its minimum before
 *            a consumer declared to stop there is stopped
 * @param setpointStartDelay how long the surplus offered to a stopped setpoint consumer covers its minimum before it
 *            is started again
 * @param modeDwell the shortest time a mode is held before it is changed again
 * @param batchMaxWait how long a ready program without a deadline waits for surplus before it is started anyway
 * @param shadowedAlgorithms the algorithms kept in shadow while the engine is live
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
record SteeringSettings(double nominalVoltage, double currentStep, double powerStep, Duration setpointInterval,
        Duration setpointStopDelay, Duration setpointStartDelay, Duration modeDwell, Duration batchMaxWait,
        Set<String> shadowedAlgorithms) {

    static final String CONFIG_CURRENT_STEP = "setpointCurrentStep";
    static final String CONFIG_POWER_STEP = "setpointPowerStep";
    static final String CONFIG_SETPOINT_INTERVAL = "setpointInterval";
    static final String CONFIG_SETPOINT_STOP_DELAY = "setpointStopDelay";
    static final String CONFIG_SETPOINT_START_DELAY = "setpointStartDelay";
    static final String CONFIG_MODE_DWELL = "modeDwell";
    static final String CONFIG_BATCH_MAX_WAIT = "batchMaxWait";

    /**
     * The parameters this record adds to the engine's configuration description.
     */
    static final Set<String> CONFIG_KEYS = Set.of(CONFIG_CURRENT_STEP, CONFIG_POWER_STEP, CONFIG_SETPOINT_INTERVAL,
            CONFIG_SETPOINT_STOP_DELAY, CONFIG_SETPOINT_START_DELAY, CONFIG_MODE_DWELL, CONFIG_BATCH_MAX_WAIT);

    static final double DEFAULT_CURRENT_STEP = 1;
    static final double DEFAULT_POWER_STEP = 230;
    static final Duration DEFAULT_SETPOINT_INTERVAL = Duration.ofSeconds(60);
    static final Duration DEFAULT_SETPOINT_STOP_DELAY = Duration.ofMinutes(5);
    static final Duration DEFAULT_SETPOINT_START_DELAY = Duration.ofMinutes(2);
    static final Duration DEFAULT_MODE_DWELL = Duration.ofMinutes(15);
    static final Duration DEFAULT_BATCH_MAX_WAIT = Duration.ofHours(12);

    /**
     * Returns the settings of a site that configured none.
     *
     * @return the defaults
     */
    static SteeringSettings defaults() {
        return fromProperties(Map.of());
    }

    /**
     * Reads the settings out of the engine's component properties. A missing or unusable value falls back to its
     * default.
     *
     * @param properties the component properties
     * @return the settings
     */
    static SteeringSettings fromProperties(Map<String, Object> properties) {
        return new SteeringSettings(
                positive(properties, EnergyEngineConfiguration.CONFIG_NOMINAL_VOLTAGE,
                        EnergyEngineConfiguration.DEFAULT_NOMINAL_VOLTAGE),
                positive(properties, CONFIG_CURRENT_STEP, DEFAULT_CURRENT_STEP),
                positive(properties, CONFIG_POWER_STEP, DEFAULT_POWER_STEP),
                duration(properties, CONFIG_SETPOINT_INTERVAL, 1, DEFAULT_SETPOINT_INTERVAL),
                duration(properties, CONFIG_SETPOINT_STOP_DELAY, 1, DEFAULT_SETPOINT_STOP_DELAY),
                duration(properties, CONFIG_SETPOINT_START_DELAY, 1, DEFAULT_SETPOINT_START_DELAY),
                duration(properties, CONFIG_MODE_DWELL, 60, DEFAULT_MODE_DWELL),
                duration(properties, CONFIG_BATCH_MAX_WAIT, 3600, DEFAULT_BATCH_MAX_WAIT),
                ConfigLists.toSet(properties.get(EnergyEngineConfiguration.CONFIG_SHADOWED_ALGORITHMS)));
    }

    /**
     * Tells whether an algorithm's decisions are only logged while the engine is live.
     *
     * @param algorithmId the algorithm id
     * @return {@code true} if the algorithm is kept in shadow
     */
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
