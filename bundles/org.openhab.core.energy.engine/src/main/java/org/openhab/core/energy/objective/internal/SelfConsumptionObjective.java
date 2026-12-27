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

import java.util.Optional;
import java.util.OptionalDouble;
import java.util.Set;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.energy.engine.EnergyContext;
import org.openhab.core.energy.objective.ObjectiveInput;
import org.openhab.core.energy.objective.ObjectiveInputs;
import org.openhab.core.energy.objective.OptimizationObjective;
import org.openhab.core.energy.window.SlotSeries;
import org.osgi.framework.Constants;
import org.osgi.service.component.annotations.Component;

/**
 * Maximum self-consumption: ranks on the forecast surplus, and offers a consumer the surplus of the cycle snapshot.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
@Component(service = OptimizationObjective.class, property = Constants.SERVICE_RANKING + ":Integer="
        + OptimizationObjective.CORE_DEFAULT_RANKING)
public class SelfConsumptionObjective implements OptimizationObjective {

    /** The id this objective is selected by. */
    public static final String ID = "self-consumption";

    @Override
    public String getId() {
        return ID;
    }

    @Override
    public Set<ObjectiveInput> requiredSeries() {
        return Set.of(ObjectiveInput.SURPLUS_FORECAST);
    }

    @Override
    public Optional<SlotSeries> rank(ObjectiveInputs inputs) {
        return inputs.surplusForecastSeries();
    }

    @Override
    public OptionalDouble availableWattsFor(EnergyContext context, int consumerPriority) {
        return context.surplusWattsFor(consumerPriority);
    }

    @Override
    public int getServiceRanking() {
        return CORE_DEFAULT_RANKING;
    }
}
