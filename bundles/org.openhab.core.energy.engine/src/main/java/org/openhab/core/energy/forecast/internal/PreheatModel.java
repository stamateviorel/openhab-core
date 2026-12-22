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
package org.openhab.core.energy.forecast.internal;

import java.util.Locale;
import java.util.Optional;

import org.eclipse.jdt.annotation.NonNullByDefault;

/**
 * How pre-heating ahead of a temperature drop affects the total energy of a demand series.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public enum PreheatModel {

    /** Pre-heated energy is added to the earlier hours; later hours are unchanged, so the total grows. */
    ADDITIVE("additive"),

    /** Pre-heated energy is taken from the hours it pre-heats for; the total is unchanged. */
    REDISTRIBUTED("redistributed");

    private final String id;

    PreheatModel(String id) {
        this.id = id;
    }

    /**
     * Returns the stable configuration id of this model.
     *
     * @return the model id
     */
    public String id() {
        return id;
    }

    /**
     * Resolves a model from its configuration id.
     *
     * @param text the id, case-insensitive, surrounding whitespace ignored
     * @return the model, or empty if no model carries that id
     */
    public static Optional<PreheatModel> fromId(String text) {
        String wanted = text.trim().toLowerCase(Locale.ROOT);
        for (PreheatModel model : values()) {
            if (model.id.equals(wanted)) {
                return Optional.of(model);
            }
        }
        return Optional.empty();
    }
}
