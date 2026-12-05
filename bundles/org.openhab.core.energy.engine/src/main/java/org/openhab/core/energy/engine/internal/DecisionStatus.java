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

import org.eclipse.jdt.annotation.NonNullByDefault;

/**
 * What became of a proposed decision by the end of a cycle. Every proposal a cycle sees ends in
 * exactly one of these, carrying a free-text reason alongside it, which is what makes a shadow run
 * comparable against an existing automation line by line.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public enum DecisionStatus {

    /** Dispatched to the actuation sink. */
    APPLIED,

    /** Would have been dispatched, but shadow mode is on for it. */
    SHADOWED,

    /** Lost the conflict for its participant to a stronger decision in the same cycle. */
    SUPERSEDED,

    /**
     * Dropped by the electrical-limit floor: there was no headroom for it, and the action could not
     * be trimmed to fit within the participant's declared minimum.
     */
    DEFERRED,

    /**
     * Held back because an earlier command to the same participant has not been acknowledged yet.
     */
    SUPPRESSED,

    /**
     * Withheld by one of the engine-owned prohibitions - the participant is hands-off, its
     * user-declared level gate is closed, or its readiness interlock is open - rather than by
     * anything the engine or an algorithm wanted.
     */
    WITHHELD,

    /** Not dispatched because the master stop was engaged while the cycle was in flight. */
    STOPPED,

    /**
     * Discarded before it was ever considered - a decision naming a participant this cycle does not
     * know, or one the actuation sink refused.
     */
    REJECTED
}
