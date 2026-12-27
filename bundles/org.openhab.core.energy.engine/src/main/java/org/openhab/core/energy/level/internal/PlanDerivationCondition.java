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
 * Conditions reported about the last attempt to derive the level plan. Each names a reason the plan is less informed
 * than it could be; none is an error.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public enum PlanDerivationCondition {

    /** There was no series to derive a plan from, so the previous plan, if any, still stands. */
    NO_SERIES_TO_DERIVE_FROM,

    /** The price plane could not compose an effective price from its sources. */
    PRICE_COMPOSITION_FAILED,

    /** The objective that ranked the series was not the one the site asked for. */
    OBJECTIVE_DEGRADED,

    /** The surplus forecast was built from the solar forecast alone, so it describes production, not surplus. */
    SURPLUS_FORECAST_IS_PRODUCTION_ONLY,

    /** A demand forecast existed but its slots do not line up with the solar forecast, so it was not netted off. */
    SURPLUS_FORECAST_UNALIGNED,

    /** A surplus forecast could have been built but was withheld because no demand forecast exists. */
    SURPLUS_FORECAST_WITHHELD,

    /** No refresh interval is configured, so the plan is only re-derived when an observable input changes. */
    REFRESH_INTERVAL_UNCONFIGURED,

    /** The solar forecast is in a unit that carries no energy, so it is not used as a production forecast. */
    SOLAR_FORECAST_CARRIES_NO_ENERGY,

    /** The series has the same value in every slot, so no slot is better than another and every one is normal. */
    SERIES_FLAT
}
