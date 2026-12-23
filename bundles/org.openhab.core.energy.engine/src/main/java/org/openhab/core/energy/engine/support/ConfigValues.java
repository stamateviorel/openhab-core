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

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.config.core.ConfigParser;

/**
 * Reads bounded values from configuration properties. A value that is missing, not a finite number or outside its
 * bounds gives the fallback.
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public final class ConfigValues {

    private ConfigValues() {
    }

    /** Returns the number above zero under the key, or the fallback. */
    public static double positive(Map<String, Object> properties, String key, double fallback) {
        Double value = positive(properties, key);
        return value == null ? fallback : value;
    }

    /** Returns the number above zero under the key, or {@code null}. */
    public static @Nullable Double positive(Map<String, Object> properties, String key) {
        Double value = ConfigParser.valueAs(properties.get(key), Double.class);
        return value == null || !Double.isFinite(value) || value <= 0 ? null : value;
    }

    /** Returns the number of zero or more under the key, or the fallback. */
    public static double notNegative(Map<String, Object> properties, String key, double fallback) {
        Double value = ConfigParser.valueAs(properties.get(key), Double.class);
        return value == null || !Double.isFinite(value) || value < 0 ? fallback : value;
    }

    /** Returns the number between 0 and 100 under the key, or the fallback. */
    public static double percent(Map<String, Object> properties, String key, double fallback) {
        Double value = ConfigParser.valueAs(properties.get(key), Double.class);
        return value == null || !Double.isFinite(value) || value < 0 || value > 100 ? fallback : value;
    }

    /**
     * Returns the duration under the key, or the fallback.
     *
     * @param properties the configuration
     * @param key the key of the value
     * @param secondsPerUnit how many seconds one unit of the configured number is
     * @param minimum the smallest number that is accepted
     * @param fallback what a missing or refused value gives
     * @return the duration
     */
    public static Duration duration(Map<String, Object> properties, String key, long secondsPerUnit, double minimum,
            Duration fallback) {
        Double value = ConfigParser.valueAs(properties.get(key), Double.class);
        if (value == null || !Double.isFinite(value) || value < minimum) {
            return fallback;
        }
        return Duration.ofMillis(Math.round(value * secondsPerUnit * 1000));
    }

    /** Returns the duration above zero under the key, in seconds, or the fallback. */
    public static Duration positiveSeconds(Map<String, Object> properties, String key, Duration fallback) {
        Double value = positive(properties, key);
        return value == null ? fallback : Duration.ofMillis(Math.round(value * 1000));
    }

    /** Returns the trimmed text under the key, or the fallback when there is none or it is empty. */
    public static String text(Map<String, Object> properties, String key, String fallback) {
        String value = ConfigParser.valueAsOrElse(properties.get(key), String.class, fallback).trim();
        return value.isEmpty() ? fallback : value;
    }
}
