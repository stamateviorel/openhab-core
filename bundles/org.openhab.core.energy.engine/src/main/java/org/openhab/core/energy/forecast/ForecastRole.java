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

import java.util.Locale;
import java.util.Optional;

import javax.measure.Unit;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.energy.window.SeriesSense;
import org.openhab.core.library.unit.SIUnits;
import org.openhab.core.library.unit.Units;

/**
 * What a forecast series is about; the key a source registers under and a site selects a preferred source by.
 * Roles are site-wide.
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public enum ForecastRole {

    /** Expected photovoltaic production, positive while producing. Irradiance series are also accepted. */
    SOLAR_PRODUCTION("solar-production", SeriesSense.HIGHER_IS_BETTER),

    /** Expected outdoor temperature. */
    TEMPERATURE("temperature", SeriesSense.LOWER_IS_BETTER),

    /** Expected cloud cover, as a fraction or a percentage. */
    CLOUD_COVER("cloud-cover", SeriesSense.LOWER_IS_BETTER),

    /** Expected wind speed. */
    WIND("wind", SeriesSense.HIGHER_IS_BETTER),

    /** Expected heating energy need per period, in energy units. Normally derived rather than fetched. */
    HEATING_DEMAND("heating-demand", SeriesSense.LOWER_IS_BETTER);

    private final String id;
    private final SeriesSense defaultSense;

    ForecastRole(String id, SeriesSense defaultSense) {
        this.id = id;
        this.defaultSense = defaultSense;
    }

    /**
     * Returns the stable configuration id of this role.
     *
     * @return the role id as written in configuration
     */
    public String id() {
        return id;
    }

    /**
     * Returns the sense a series of this role takes when its source states none.
     *
     * @return the default sense
     */
    public SeriesSense defaultSense() {
        return defaultSense;
    }

    /**
     * Tells whether the given unit is compatible with the quantity this role carries. No conversion is done.
     *
     * @param unit the unit a source published
     * @return {@code true} if the unit is compatible
     */
    public boolean accepts(Unit<?> unit) {
        return switch (this) {
            case SOLAR_PRODUCTION -> unit.isCompatible(Units.WATT) || unit.isCompatible(Units.KILOWATT_HOUR)
                    || unit.isCompatible(Units.IRRADIANCE);
            case TEMPERATURE -> unit.isCompatible(SIUnits.CELSIUS);
            case CLOUD_COVER -> unit.isCompatible(Units.PERCENT) || unit.isCompatible(Units.ONE);
            case WIND -> unit.isCompatible(Units.METRE_PER_SECOND);
            case HEATING_DEMAND -> unit.isCompatible(Units.KILOWATT_HOUR);
        };
    }

    /**
     * Returns the unit a series of this role is read in when its source carried none.
     *
     * @return the canonical unit of this role
     */
    public Unit<?> canonicalUnit() {
        return switch (this) {
            case SOLAR_PRODUCTION -> Units.WATT;
            case TEMPERATURE -> SIUnits.CELSIUS;
            case CLOUD_COVER -> Units.PERCENT;
            case WIND -> Units.METRE_PER_SECOND;
            case HEATING_DEMAND -> Units.KILOWATT_HOUR;
        };
    }

    /**
     * Resolves a role from its configuration id.
     *
     * @param text the id, case-insensitive, surrounding whitespace ignored
     * @return the role, or empty if no role carries that id
     */
    public static Optional<ForecastRole> fromId(String text) {
        String wanted = text.trim().toLowerCase(Locale.ROOT);
        for (ForecastRole role : values()) {
            if (role.id.equals(wanted)) {
                return Optional.of(role);
            }
        }
        return Optional.empty();
    }
}
