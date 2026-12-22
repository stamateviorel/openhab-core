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
 * Steers setpoint consumers - an EV charger in amperes, a heater in watts - from the live surplus,
 * sharing one {@link SurplusAllocation} with the on/off consumers of {@link
 * DefaultSurplusAlgorithm}. A consumer is set to the surplus it is offered plus what it already
 * draws, rounded down to the setpoint step and clamped to its declared bounds; a current is
 * converted to power over the nominal voltage and the phases the consumer declares, one phase when
 * it declares none.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
@Component(service = EnergyAlgorithm.class)
public class ControllableSurplusAlgorithm implements EnergyAlgorithm {

    /** The id of this algorithm, as it appears in decisions and log lines. */
    public static final String ID = "controllable-surplus";

    private final SurplusAllocation allocation;

    /** Creates the algorithm on an allocation of its own, with the default settings. */
    public ControllableSurplusAlgorithm() {
        this(new SurplusAllocation(SteeringSettings.defaults()));
    }

    /** Creates the algorithm on the shared allocation and joins it. */
    @Activate
    public ControllableSurplusAlgorithm(@Reference SurplusAllocation allocation) {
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
