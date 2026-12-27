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

import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.eclipse.jdt.annotation.NonNullByDefault;

/**
 * A forecast worked out from other forecasts, such as a heating demand from the outside temperature.
 * <p>
 * The {@link ForecastRegistry} reads the input roles and hands their series over, and offers the result under
 * {@link #getRole()} like the series of any other source. A derivation therefore holds no reference to the registry.
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public interface ForecastDerivation {

    /**
     * The source id of the heating demand that core derives from the temperature forecast.
     */
    String DERIVED_HEATING_DEMAND = "derived-heating-demand";

    /**
     * Returns the id this derivation is known under among the sources of its role.
     *
     * @return the source id
     */
    String getSourceId();

    /**
     * Returns what this derivation forecasts.
     *
     * @return the role of its series
     */
    ForecastRole getRole();

    /**
     * Returns the roles without which nothing can be derived. While nobody forecasts one of them, the derivation
     * counts as not installed. Must not contain {@link #getRole()}.
     *
     * @return the roles this derivation needs
     */
    Set<ForecastRole> getRequiredRoles();

    /**
     * Returns the roles that refine the result when somebody forecasts them.
     *
     * @return the roles this derivation uses when they are there
     */
    default Set<ForecastRole> getOptionalRoles() {
        return Set.of();
    }

    /**
     * Derives the forecast.
     *
     * @param inputs the series of the required and optional roles that have one now
     * @return the derived forecast, or empty when it cannot be derived from these inputs
     */
    Optional<ForecastSeries> derive(Map<ForecastRole, ForecastSeries> inputs);
}
