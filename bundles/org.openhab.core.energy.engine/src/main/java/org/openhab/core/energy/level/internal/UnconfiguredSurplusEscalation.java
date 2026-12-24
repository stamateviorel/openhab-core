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

import javax.measure.quantity.Power;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.energy.EnergyLevel;
import org.openhab.core.energy.level.SurplusEscalationPolicy;
import org.openhab.core.library.types.QuantityType;

/**
 * The policy of a site with no {@code encouragedFrom} threshold: the level stays at its planned value, and
 * {@link #isConfigured()} is {@code false}.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class UnconfiguredSurplusEscalation implements SurplusEscalationPolicy {

    @Override
    public EnergyLevel escalate(EnergyLevel plannedLevel, @Nullable QuantityType<Power> surplus) {
        return plannedLevel;
    }

    @Override
    public boolean isConfigured() {
        return false;
    }

    @Override
    public String toString() {
        return "UnconfiguredSurplusEscalation";
    }
}
