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
package org.openhab.core.energy.forecast.store.internal;

import java.util.Locale;
import java.util.Optional;

import org.eclipse.jdt.annotation.NonNullByDefault;

/**
 * Who wrote an entry of a layered prediction series. Layers carry no rank; precedence is configured through
 * {@link LayeredWritePolicy#WRITER_PRECEDENCE}. Storage does not record the layer, so it is known only for writes made
 * while the framework is running.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public enum SeriesLayer {

    /** The long-range, coarse pre-fill. */
    BASELINE("baseline"),

    /** A live forecast run, refining the baseline. */
    FORECAST("forecast"),

    /** A known limit written onto the entries it applies to. */
    CAP("cap"),

    /** A value corrected from observed history. */
    LEARNED("learned");

    private final String id;

    SeriesLayer(String id) {
        this.id = id;
    }

    /**
     * Returns the stable configuration id of this layer.
     *
     * @return the layer id
     */
    public String id() {
        return id;
    }

    /**
     * Resolves a layer from its configuration id.
     *
     * @param text the id, case-insensitive, surrounding whitespace ignored
     * @return the layer, or empty if no layer carries that id
     */
    public static Optional<SeriesLayer> fromId(String text) {
        String wanted = text.trim().toLowerCase(Locale.ROOT);
        for (SeriesLayer layer : values()) {
            if (layer.id.equals(wanted)) {
                return Optional.of(layer);
            }
        }
        return Optional.empty();
    }
}
