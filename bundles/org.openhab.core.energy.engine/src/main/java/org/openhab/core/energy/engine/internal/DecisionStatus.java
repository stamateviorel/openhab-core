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
 * What became of a proposed decision by the end of a cycle. Every proposal ends in exactly one of
 * these, with a free-text reason alongside it.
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
     * Dropped by the electrical-limit floor: no headroom, and the action could not be trimmed to the participant's
     * minimum.
     */
    DEFERRED,

    /** Held back because an earlier command to the same participant is not acknowledged yet. */
    SUPPRESSED,

    /**
     * Withheld by an engine-owned prohibition: the participant is hands-off, its level gate is closed, or its
     * readiness interlock is open.
     */
    WITHHELD,

    /** Not dispatched because the master stop was engaged while the cycle was in flight. */
    STOPPED,

    /** Discarded before consideration: it named an unknown participant, or the actuation sink refused it. */
    REJECTED
}
