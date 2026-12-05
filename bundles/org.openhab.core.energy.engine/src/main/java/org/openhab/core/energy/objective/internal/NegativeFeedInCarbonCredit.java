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

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.energy.objective.ExportCarbonCredit;

/**
 * Export-credit rule that withdraws the credit while the effective feed-in price is negative, on the assumption that
 * the exported energy is then curtailed rather than displacing generation.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class NegativeFeedInCarbonCredit implements ExportCarbonCredit {

    /** The id this rule is selected by. */
    public static final String ID = "withdraw-on-negative-price";

    @Override
    public double creditFactorAt(double effectiveFeedInPrice) {
        return effectiveFeedInPrice < 0 ? 0 : 1;
    }

    @Override
    public String getId() {
        return ID;
    }
}
