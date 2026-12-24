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
package org.openhab.core.energy.forecast;

import org.eclipse.jdt.annotation.NonNullByDefault;

/**
 * A condition the forecast plane reports instead of failing silently. None of them is an error and none stops the
 * plane.
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public enum ForecastPlaneCondition {

    /** No source is registered for a requested role, or every source answered empty. */
    SOURCE_UNAVAILABLE,

    /** The selected source's newest run is older than the configured maximum age. */
    SOURCE_STALE,

    /** No maximum forecast age is configured, so no run is counted as stale. */
    STALENESS_UNCONFIGURED,

    /** The preferred source named for a role is not registered; ranking is used instead. */
    PREFERRED_SOURCE_ABSENT,

    /** A source published a series in a unit its role does not carry; the series is refused. */
    UNIT_MISMATCH,

    /** A refresh overwrote entries that a cap had been written onto. */
    CAP_OVERWRITTEN_BY_REFRESH,

    /** No policy is configured for a cap and a refresh landing on the same entry. */
    WRITE_POLICY_UNCONFIGURED,

    /** Writer precedence is selected but no layer order is configured; the write was refused. */
    LAYER_PRECEDENCE_UNCONFIGURED,

    /** A write was refused because a layer of higher precedence already holds the entry. */
    WRITE_REFUSED_BY_PRECEDENCE,

    /** A layered series was requested on a persistence service that cannot modify stored entries. */
    PERSISTENCE_NOT_MODIFIABLE,

    /** The persistence service for a layered series is not running, for example while the system starts. */
    PERSISTENCE_UNAVAILABLE,

    /** Caps are to be kept out of the prediction but no series is configured to hold them. */
    CAP_SERIES_UNCONFIGURED,

    /** A prediction series names an Item that does not exist. */
    ITEM_UNRESOLVED,

    /** No heat-loss coefficient or base temperature is configured, so no heating demand is derived. */
    DEMAND_DERIVATION_UNCONFIGURED,

    /** No solar-gain factor is configured, so a solar forecast does not reduce the derived heating demand. */
    SOLAR_GAIN_UNCONFIGURED,

    /** No pre-heating horizon, drop threshold or share is configured, so demand is not shifted ahead of a drop. */
    PREHEAT_UNCONFIGURED
}
