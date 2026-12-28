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
package org.openhab.core.energy.engine.support;

import java.util.OptionalDouble;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.energy.engine.EnergyContext;

/**
 * A limit on the grid import below the site's electrical budget, such as the one a capacity tariff sets.
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public interface ImportAllowance {

    /**
     * Returns the most the site should import right now in watts, empty when nothing limits it. Every margin is taken
     * off already.
     */
    OptionalDouble allowedImportWatts(EnergyContext context);

    /**
     * Returns the import in watts that the loads a planner places should stay under together, empty when nothing
     * limits it or nothing is allowed yet.
     */
    OptionalDouble plannedImportWatts();
}
