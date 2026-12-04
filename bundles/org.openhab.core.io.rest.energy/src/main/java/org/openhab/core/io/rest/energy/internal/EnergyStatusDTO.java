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
package org.openhab.core.io.rest.energy.internal;

import java.util.ArrayList;
import java.util.List;

import org.openhab.core.energy.events.EnergyCycleDTO;
import org.openhab.core.energy.events.EnergyDecisionDTO;

/**
 * The state of the energy engine.
 *
 * @author Stamate Viorel - Initial contribution
 */
public class EnergyStatusDTO {

    /** Whether decisions are only logged rather than dispatched. */
    public boolean shadow;

    /** Whether the master stop is engaged. */
    public boolean stopped;

    /** The last cycle, absent before the first one has run. */
    public EnergyCycleDTO lastCycle;

    /** The decisions of the last cycle. */
    public List<EnergyDecisionDTO> lastDecisions = new ArrayList<>();

    /** The algorithms of the next cycle, in evaluation order. */
    public List<AlgorithmDTO> algorithms = new ArrayList<>();
}
