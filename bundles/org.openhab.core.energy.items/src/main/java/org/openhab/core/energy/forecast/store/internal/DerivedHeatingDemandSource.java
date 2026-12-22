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
package org.openhab.core.energy.forecast.store.internal;

import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.energy.forecast.DerivedDemand;
import org.openhab.core.energy.forecast.ForecastDerivation;
import org.openhab.core.energy.forecast.ForecastPlaneCondition;
import org.openhab.core.energy.forecast.ForecastRole;
import org.openhab.core.energy.forecast.ForecastSeries;
import org.openhab.core.energy.forecast.HeatingDemandDerivation;
import org.openhab.core.energy.forecast.HeatingDemandParameters;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.ConfigurationPolicy;
import org.osgi.service.component.annotations.Modified;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The heating demand derived from the temperature forecast and, when there is one, the solar forecast. The
 * derivation itself is {@link HeatingDemandDerivation}; {@link HeatingDemandPublisher} writes the result to an Item.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
@Component(service = ForecastDerivation.class, configurationPid = DerivedHeatingDemandSource.CONFIGURATION_PID, configurationPolicy = ConfigurationPolicy.OPTIONAL)
public class DerivedHeatingDemandSource implements ForecastDerivation {

    public static final String CONFIGURATION_PID = "org.openhab.core.energy.forecast";

    public static final String CONFIG_URI = "system:energy-forecast";

    public static final String SOURCE_ID = "derived-heating-demand";

    private final Logger logger = LoggerFactory.getLogger(DerivedHeatingDemandSource.class);

    private volatile HeatingDemandParameters parameters = HeatingDemandParameters.unconfigured();
    private volatile Set<ForecastPlaneCondition> conditions = Set.of(ForecastPlaneCondition.SOURCE_UNAVAILABLE);

    @Activate
    public DerivedHeatingDemandSource(Map<String, Object> properties) {
        modified(properties);
    }

    @Modified
    public void modified(Map<String, Object> properties) {
        parameters = HeatingDemandParameters.fromProperties(properties,
                rejected -> logger.warn("Energy derived-demand configuration: {}", rejected));
    }

    @Override
    public String getSourceId() {
        return SOURCE_ID;
    }

    @Override
    public ForecastRole getRole() {
        return ForecastRole.HEATING_DEMAND;
    }

    @Override
    public Set<ForecastRole> getRequiredRoles() {
        return Set.of(ForecastRole.TEMPERATURE);
    }

    @Override
    public Set<ForecastRole> getOptionalRoles() {
        return Set.of(ForecastRole.SOLAR_PRODUCTION);
    }

    @Override
    public Optional<ForecastSeries> derive(Map<ForecastRole, ForecastSeries> inputs) {
        return demand(inputs).series();
    }

    /** Returns why the last derivation produced what it did. */
    public Set<ForecastPlaneCondition> getConditions() {
        return conditions;
    }

    DerivedDemand demand(Map<ForecastRole, ForecastSeries> inputs) {
        @Nullable
        ForecastSeries temperature = inputs.get(ForecastRole.TEMPERATURE);
        if (temperature == null) {
            conditions = Set.of(ForecastPlaneCondition.SOURCE_UNAVAILABLE);
            return DerivedDemand.none(conditions);
        }
        DerivedDemand derived = HeatingDemandDerivation.derive(temperature, inputs.get(ForecastRole.SOLAR_PRODUCTION),
                parameters, SOURCE_ID);
        conditions = derived.conditions();
        return derived;
    }
}
