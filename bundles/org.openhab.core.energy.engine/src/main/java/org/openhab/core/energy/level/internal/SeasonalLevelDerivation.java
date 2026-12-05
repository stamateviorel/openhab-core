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

import java.time.LocalDate;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.energy.level.LevelDerivation;
import org.openhab.core.energy.level.PlannedLevelSchedule;
import org.openhab.core.energy.level.SeasonalParameters;
import org.openhab.core.energy.window.SlotSeries;

/**
 * Picks a derivation by the local date of the first slot's start and applies it to the whole series.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class SeasonalLevelDerivation implements LevelDerivation {

    private final SeasonalParameters parameters;

    /**
     * Creates the derivation.
     *
     * @param parameters the seasons, their derivations and the fallback outside them
     */
    public SeasonalLevelDerivation(SeasonalParameters parameters) {
        this.parameters = parameters;
    }

    @Override
    public PlannedLevelSchedule derive(SlotSeries series) {
        LocalDate date = series.start().atZone(parameters.zone()).toLocalDate();
        return parameters.derivationFor(date).derive(series);
    }

    /**
     * Returns the configured seasons.
     *
     * @return the seasonal parameters this derivation applies
     */
    public SeasonalParameters parameters() {
        return parameters;
    }

    @Override
    public String toString() {
        return "SeasonalLevelDerivation[" + parameters.seasons().size() + " seasons in " + parameters.zone() + "]";
    }
}
