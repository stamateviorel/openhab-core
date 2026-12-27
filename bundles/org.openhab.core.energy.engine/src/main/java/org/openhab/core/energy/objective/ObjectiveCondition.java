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
package org.openhab.core.energy.objective;

import org.eclipse.jdt.annotation.NonNullByDefault;

/**
 * A condition the objective plane reports instead of failing silently. None is an error; planning continues.
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public enum ObjectiveCondition {

    /** No objective is configured, so the cost objective is in force. */
    OBJECTIVE_UNCONFIGURED,

    /** The configured objective id is not registered. */
    OBJECTIVE_UNKNOWN,

    /** The selected objective's data is not installed or currently empty. */
    DATA_PLANE_ABSENT,

    /** The selection was degraded to the cost objective. */
    DEGRADED_TO_COST,

    /** The selection was refused; nothing ranks and no plan is derived. */
    SELECTION_REFUSED,

    /** The carbon export-credit rule could not be evaluated over future slots, so the ranking is the plain series. */
    EXPORT_SHARE_UNKNOWN,

    /** The carbon series is not an intensity, so the export-credit term is dropped. */
    CARBON_SERIES_NOT_INTENSITY,

    /** A second objective tried to register under a taken id and was refused. */
    DUPLICATE_OBJECTIVE_REFUSED
}
