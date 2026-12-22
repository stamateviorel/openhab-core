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
package org.openhab.core.energy.history.internal;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.jdt.annotation.NonNullByDefault;

/**
 * What was left out of the figures of a range, in the words of the response.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
final class HistoryWarnings {

    final List<String> messages = new ArrayList<>();
    final List<String> setup = new ArrayList<>();

    /** Adds a message about the state of the prices rather than about the data of a range. */
    void addSetup(String message) {
        add(message);
        setup.add(message);
    }

    void add(String message) {
        if (!messages.contains(message)) {
            messages.add(message);
        }
    }
}
