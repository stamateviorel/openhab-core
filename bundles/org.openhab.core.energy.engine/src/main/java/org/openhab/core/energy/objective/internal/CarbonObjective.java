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
package org.openhab.core.energy.objective.internal;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.energy.EnergyConstants;
import org.openhab.core.energy.objective.CarbonSeries;
import org.openhab.core.energy.objective.ExportShare;
import org.openhab.core.energy.objective.ObjectiveCondition;
import org.openhab.core.energy.objective.ObjectiveInput;
import org.openhab.core.energy.objective.ObjectiveInputs;
import org.openhab.core.energy.objective.OptimizationObjective;
import org.openhab.core.energy.window.Slot;
import org.openhab.core.energy.window.SlotSeries;
import org.osgi.framework.Constants;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.ConfigurationPolicy;
import org.osgi.service.component.annotations.Modified;

/**
 * Lowest carbon: ranks slots by the carbon series. For an emission intensity with a known export share, the value is
 * scaled by {@code 1 - s * (1 - k)}, with {@code s} the share of the load's energy that would have been exported and
 * {@code k} the export-credit factor of the slot.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
@Component(service = OptimizationObjective.class, configurationPid = EnergyConstants.CONFIGURATION_PID, configurationPolicy = ConfigurationPolicy.OPTIONAL, property = Constants.SERVICE_RANKING
        + ":Integer=" + OptimizationObjective.CORE_DEFAULT_RANKING)
public class CarbonObjective implements OptimizationObjective {

    /** The id this objective is selected by. */
    public static final String ID = "carbon";

    private volatile ExportCarbonCredit exportCredit;

    /**
     * Creates the objective with the shipped export-credit rule.
     */
    public CarbonObjective() {
        this(new NegativeFeedInCarbonCredit());
    }

    /**
     * Creates the objective with an explicit export-credit rule.
     *
     * @param credit the rule
     */
    public CarbonObjective(ExportCarbonCredit credit) {
        exportCredit = credit;
    }

    /**
     * Creates the objective as OSGi activates it, reading the export-credit rule from the objective plane
     * configuration.
     *
     * @param properties the component configuration
     */
    @Activate
    public CarbonObjective(Map<String, Object> properties) {
        exportCredit = ObjectivePlaneConfiguration.fromProperties(properties).createExportCarbonCredit();
    }

    /**
     * Re-reads the configuration.
     *
     * @param properties the new component configuration
     */
    @Modified
    public void modified(Map<String, Object> properties) {
        exportCredit = ObjectivePlaneConfiguration.fromProperties(properties).createExportCarbonCredit();
    }

    @Override
    public String getId() {
        return ID;
    }

    @Override
    public Set<ObjectiveInput> requiredSeries() {
        return Set.of(ObjectiveInput.CARBON);
    }

    @Override
    public Optional<SlotSeries> rank(ObjectiveInputs inputs) {
        Optional<CarbonSeries> carbon = inputs.carbonSeries();
        if (carbon.isEmpty()) {
            return Optional.empty();
        }
        CarbonSeries series = carbon.get();
        Optional<SlotSeries> feedIn = inputs.feedInPriceSeries();
        if (feedIn.isEmpty() || !series.isEmissionIntensity() || !inputs.exportShare().isDerivedFromData()) {
            return Optional.of(series.values());
        }
        return Optional.of(withExportCredit(series, feedIn.get(), inputs.exportShare()));
    }

    @Override
    public Set<ObjectiveCondition> conditionsFor(ObjectiveInputs inputs) {
        Optional<CarbonSeries> carbon = inputs.carbonSeries();
        if (carbon.isEmpty()) {
            return Set.of();
        }
        Set<ObjectiveCondition> conditions = EnumSet.noneOf(ObjectiveCondition.class);
        if (!carbon.get().isEmissionIntensity()) {
            conditions.add(ObjectiveCondition.CARBON_SERIES_NOT_INTENSITY);
        } else if (!inputs.exportShare().isDerivedFromData()) {
            conditions.add(ObjectiveCondition.EXPORT_SHARE_UNKNOWN);
        }
        return Set.copyOf(conditions);
    }

    /**
     * Returns the export-credit factor for the feed-in price in force now.
     *
     * @param feedInPriceNow the effective feed-in price in force now
     * @return the credit factor, {@code 1} for the full credit and {@code 0} for none
     */
    public double dispatchCreditFactor(double feedInPriceNow) {
        return exportCredit.creditFactorAt(feedInPriceNow);
    }

    /**
     * Returns the export-credit rule in force.
     *
     * @return the rule
     */
    public ExportCarbonCredit getExportCarbonCredit() {
        return exportCredit;
    }

    @Override
    public int getServiceRanking() {
        return CORE_DEFAULT_RANKING;
    }

    private SlotSeries withExportCredit(CarbonSeries carbon, SlotSeries feedIn, ExportShare share) {
        List<Slot> scored = new ArrayList<>(carbon.size());
        for (int index = 0; index < carbon.size(); index++) {
            Slot slot = carbon.slotAt(index);
            double credited = creditFactorAt(feedIn, slot);
            double exported = share.exportedShareAt(index);
            scored.add(new Slot(slot.start(), slot.end(), slot.value() * (1 - exported * (1 - credited))));
        }
        return new SlotSeries(scored, carbon.sense());
    }

    /**
     * Returns the credit factor for a carbon slot, looked up by time because the series need not share a geometry;
     * the full credit where the feed-in series does not reach.
     */
    private double creditFactorAt(SlotSeries feedIn, Slot slot) {
        OptionalInt index = feedIn.indexAt(slot.start());
        return index.isPresent() ? exportCredit.creditFactorAt(feedIn.valueAt(index.getAsInt())) : 1;
    }
}
