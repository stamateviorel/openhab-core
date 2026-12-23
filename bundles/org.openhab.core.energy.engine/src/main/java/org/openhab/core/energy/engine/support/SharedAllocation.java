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

import java.util.List;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.energy.engine.Decision;
import org.openhab.core.energy.engine.EnergyContext;

/**
 * The one walk over the flexible consumers of a cycle, in priority order, that every algorithm handing out power
 * shares, so that a watt one of them gives away is not offered again by another. An algorithm joins under its id and
 * takes the decisions made under that id out of the result.
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public interface SharedAllocation {

    /**
     * Joins the walk, which from then on steers the consumers this algorithm stands for.
     *
     * @param algorithmId one of {@link AlgorithmIds}
     */
    void join(String algorithmId);

    /**
     * Leaves the walk.
     *
     * @param algorithmId the id that joined
     */
    void leave(String algorithmId);

    /**
     * Joins the planner the walk asks whether a program starts.
     *
     * @param planner the planner of the program consumers
     */
    void joinPrograms(ProgramPlanner planner);

    /**
     * Leaves the planner of the program consumers, if it is the one that joined.
     *
     * @param planner the planner that joined
     */
    void leavePrograms(ProgramPlanner planner);

    /**
     * Joins the planner the walk asks whether an energy demand has to run.
     *
     * @param planner the planner of the energy demands
     */
    void joinDemands(DemandPlanner planner);

    /**
     * Leaves the planner of the energy demands, if it is the one that joined.
     *
     * @param planner the planner that joined
     */
    void leaveDemands(DemandPlanner planner);

    /**
     * Walks the consumers of one cycle. The result is the same for every caller of the same cycle.
     *
     * @param context the snapshot of the cycle
     * @return the decisions of every algorithm that joined
     */
    List<Decision> allocate(EnergyContext context);
}
