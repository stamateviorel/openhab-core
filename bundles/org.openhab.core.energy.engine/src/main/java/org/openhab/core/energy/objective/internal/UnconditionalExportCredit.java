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
 * Export-credit rule that credits every export whatever the feed-in price is.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class UnconditionalExportCredit implements ExportCarbonCredit {

    /** The id this rule is selected by. */
    public static final String ID = "always";

    @Override
    public double creditFactorAt(double effectiveFeedInPrice) {
        return 1;
    }

    @Override
    public String getId() {
        return ID;
    }
}
