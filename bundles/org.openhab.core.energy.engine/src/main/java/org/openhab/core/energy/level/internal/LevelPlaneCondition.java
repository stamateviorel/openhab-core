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
package org.openhab.core.energy.level.internal;

import org.eclipse.jdt.annotation.NonNullByDefault;

/**
 * Conditions the level plane reports instead of failing quietly. Neither stops the engine.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public enum LevelPlaneCondition {

    /** No planned schedule covers the moment being resolved; the level reads normal. */
    PLAN_ABSENT,

    /** No {@code encouragedFrom} surplus threshold is declared, so the current level never escalates. */
    ESCALATION_UNCONFIGURED
}
