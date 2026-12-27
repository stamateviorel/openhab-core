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

import java.time.Instant;
import java.util.Collections;
import java.util.EnumSet;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.Set;

import javax.measure.quantity.Power;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.energy.EnergyConstants;
import org.openhab.core.energy.EnergyLevel;
import org.openhab.core.energy.level.CurrentLevelFunction;
import org.openhab.core.energy.level.LevelDerivation;
import org.openhab.core.energy.level.PlannedLevelPublisher;
import org.openhab.core.energy.level.PlannedLevelSchedule;
import org.openhab.core.energy.level.SurplusEscalationPolicy;
import org.openhab.core.energy.window.SlotSeries;
import org.openhab.core.library.types.QuantityType;
import org.openhab.core.library.unit.Units;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.ConfigurationPolicy;
import org.osgi.service.component.annotations.Modified;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The level plane as the engine reaches it: a {@link CurrentLevelFunction} the engine calls,
 * holding the plan and the escalation policy that function is evaluated against.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
@Component(service = { CurrentLevelFunction.class,
        PlannedLevelPublisher.class }, configurationPid = EnergyConstants.CONFIGURATION_PID, configurationPolicy = ConfigurationPolicy.OPTIONAL)
public class EnergyLevelPlane implements CurrentLevelFunction, PlannedLevelPublisher {

    /**
     * The {@code derivation} value selecting the fixed-count derivation, the default.
     */
    public static final String DERIVATION_FIXED_COUNTS = "fixed-counts";

    /** The {@code derivation} value selecting the percentile derivation. */
    public static final String DERIVATION_PERCENTILES = "percentiles";

    /** The level in force wherever the plan does not reach. */
    public static final EnergyLevel LEVEL_OUTSIDE_PLAN = EnergyLevel.NORMAL;

    private static final double FLAT_TOLERANCE = 1e-6;

    private final Logger logger = LoggerFactory.getLogger(EnergyLevelPlane.class);

    private volatile PlannedLevelSchedule plan = PlannedLevelSchedule.empty();
    private volatile LevelDerivation derivation = EnergyLevelConfiguration.defaults().createDerivation();
    private volatile SurplusEscalationPolicy escalation = EnergyLevelConfiguration.defaults().createEscalation();

    /** Creates the level plane as OSGi activates it. */
    @Activate
    public EnergyLevelPlane(Map<String, Object> properties) {
        applyConfiguration(properties);
    }

    /** Re-reads the configuration. */
    @Modified
    public void modified(Map<String, Object> properties) {
        applyConfiguration(properties);
    }

    /** Returns the level in force at one moment, given the surplus measured at that same moment. */
    @Override
    public EnergyLevel levelAt(Instant moment, OptionalDouble surplusWatts) {
        Optional<EnergyLevel> resolved = resolver().currentAt(moment, watts(surplusWatts));
        if (resolved.isPresent()) {
            return resolved.get();
        }
        logger.trace("No planned schedule covers {}; the level is {} and the plan is reported absent", moment,
                LEVEL_OUTSIDE_PLAN);
        return LEVEL_OUTSIDE_PLAN;
    }

    /** Returns what the level plane cannot currently do, for whoever renders the site's status. */
    public Set<LevelPlaneCondition> conditionsAt(Instant moment) {
        Set<LevelPlaneCondition> conditions = EnumSet.noneOf(LevelPlaneCondition.class);
        if (plan.levelAt(moment).isEmpty()) {
            conditions.add(LevelPlaneCondition.PLAN_ABSENT);
        }
        if (!escalation.isConfigured()) {
            conditions.add(LevelPlaneCondition.ESCALATION_UNCONFIGURED);
        }
        return conditions;
    }

    /** Returns the planned schedule currently in force. */
    @Override
    public PlannedLevelSchedule getPlan() {
        return plan;
    }

    /**
     * Installs a planned schedule - the seam a price component, an add-on or a script uses to
     * publish a plan.
     */
    @Override
    public void setPlan(PlannedLevelSchedule schedule) {
        plan = schedule;
        logger.debug("A planned level schedule of {} slots is now in force", schedule.size());
    }

    /**
     * Derives and installs a plan from a price series with the configured derivation. A series that is flat has no
     * better or worse slot, so every slot of it is {@link EnergyLevel#NORMAL}.
     */
    @Override
    public PlannedLevelSchedule derivePlan(SlotSeries series) {
        PlannedLevelSchedule derived = isFlat(series)
                ? LevelSchedules.build(series, Collections.nCopies(series.size(), EnergyLevel.NORMAL))
                : derivation.derive(series);
        setPlan(derived);
        return derived;
    }

    /**
     * Replaces the derivation, which is how the seasonal variant - and any variant a maintainer
     * adds later - is selected without this component having to invent a configuration grammar for
     * it.
     */
    @Override
    public void setDerivation(LevelDerivation levelDerivation) {
        derivation = levelDerivation;
    }

    /** Replaces the surplus escalation policy. */
    @Override
    public void setEscalation(SurplusEscalationPolicy policy) {
        escalation = policy;
    }

    /** Tells whether every slot of a series has the same value, within a millionth of the largest one. */
    static boolean isFlat(SlotSeries series) {
        double min = Double.POSITIVE_INFINITY;
        double max = Double.NEGATIVE_INFINITY;
        for (int index = 0; index < series.size(); index++) {
            double value = series.valueAt(index);
            min = Math.min(min, value);
            max = Math.max(max, value);
        }
        return max - min <= FLAT_TOLERANCE * Math.max(Math.abs(min), Math.abs(max));
    }

    private CurrentLevelResolver resolver() {
        return new CurrentLevelResolver(plan, escalation);
    }

    private static @Nullable QuantityType<Power> watts(OptionalDouble surplusWatts) {
        return surplusWatts.isPresent() ? new QuantityType<>(surplusWatts.getAsDouble(), Units.WATT) : null;
    }

    private void applyConfiguration(Map<String, Object> properties) {
        EnergyLevelConfiguration config = EnergyLevelConfiguration.fromProperties(properties,
                rejected -> logger.warn("{}", rejected));
        derivation = config.createDerivation();
        escalation = config.createEscalation();
        if (escalation.isConfigured()) {
            logger.debug("Energy level plane configured: derivation '{}', escalation {}", config.derivationId(),
                    escalation);
        } else {
            logger.info("Energy level plane configured: derivation '{}'. Surplus escalation is unconfigured - set '{}' "
                    + "in watts to let a photovoltaic surplus raise the current level; there is no shipped default",
                    config.derivationId(), EnergyLevelConfiguration.CONFIG_ENCOURAGED_FROM);
        }
    }
}
