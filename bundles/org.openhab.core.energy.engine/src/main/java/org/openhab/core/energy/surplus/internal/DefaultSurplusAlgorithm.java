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
package org.openhab.core.energy.surplus.internal;

import java.util.List;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.energy.engine.Decision;
import org.openhab.core.energy.engine.EnergyAlgorithm;
import org.openhab.core.energy.engine.EnergyContext;
import org.openhab.core.energy.engine.internal.support.SteeringSettings;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Deactivate;
import org.osgi.service.component.annotations.Reference;

/**
 * The built-in algorithm for on/off consumers: hand the live surplus to Simple consumers in
 * priority order, best priority first, and switch off what the surplus no longer covers. It looks
 * at one figure - current surplus, which is grid export plus the battery charging the claiming
 * consumer outranks - and shares it with the setpoint consumers of {@link
 * ControllableSurplusAlgorithm} through one {@link SurplusAllocation}, so a watt given to a
 * better-priority wallbox is not offered to a boiler as well.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
@Component(service = EnergyAlgorithm.class)
public class DefaultSurplusAlgorithm implements EnergyAlgorithm {

    /** The id of this algorithm, as it appears in decisions and log lines. */
    public static final String ID = "default-surplus";

    private final SurplusAllocation allocation;

    /** Creates the algorithm on an allocation of its own, with the default settings. */
    public DefaultSurplusAlgorithm() {
        this(new SurplusAllocation(SteeringSettings.defaults()));
    }

    /** Creates the algorithm on the shared allocation and joins it. */
    @Activate
    public DefaultSurplusAlgorithm(@Reference SurplusAllocation allocation) {
        this.allocation = allocation;
        allocation.join(ID);
    }

    /** Leaves the shared allocation. */
    @Deactivate
    public void deactivate() {
        allocation.leave(ID);
    }

    @Override
    public String getId() {
        return ID;
    }

    @Override
    public List<Decision> evaluate(EnergyContext context) {
        return allocation.allocate(context).stream().filter(decision -> ID.equals(decision.algorithmId())).toList();
    }
}
