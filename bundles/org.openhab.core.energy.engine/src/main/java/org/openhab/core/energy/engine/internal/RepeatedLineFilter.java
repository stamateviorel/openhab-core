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

import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.eclipse.jdt.annotation.NonNullByDefault;

/**
 * Tells whether a line about a subject is new, so that a decision the engine keeps re-reaching is
 * reported once rather than on every tick. The engine is a control loop: for as long as the world
 * does not change, every cycle reaches the same decision about the same device and would render
 * exactly the same line.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
class RepeatedLineFilter {

    private final Map<String, String> lastLineBySubject = new ConcurrentHashMap<>();

    /**
     * Records a line and says whether it differs from the one last recorded for the same subject.
     */
    boolean isNew(String subject, String line) {
        return !Objects.equals(lastLineBySubject.put(subject, line), line);
    }

    /** Forgets the line of one subject, so that its next line is new whatever it says. */
    void forget(String subject) {
        lastLineBySubject.remove(subject);
    }

    /**
     * Forgets every subject outside the given set, so that a device which leaves the site and comes
     * back is reported again rather than silently suppressed, and the map cannot grow without
     * bound.
     */
    void retainOnly(Set<String> subjects) {
        lastLineBySubject.keySet().removeIf(key -> {
            int split = key.indexOf('\n');
            return !subjects.contains(split < 0 ? key : key.substring(0, split));
        });
    }
}
