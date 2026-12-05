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
package org.openhab.core.energy.engine.internal;

import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.energy.engine.Decision;
import org.openhab.core.energy.engine.EnergyContext;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.ConfigurationPolicy;
import org.osgi.service.component.annotations.Modified;

/**
 * The surplus allocation {@link DefaultSurplusAlgorithm}, {@link ControllableSurplusAlgorithm} and
 * {@link BatchWindowAlgorithm} share, so that a watt one of them hands out is not offered by another.
 * <p>
 * Each algorithm joins it while it is active. A profile class whose algorithm has not joined is left out of the walk:
 * its consumers keep what they draw and nothing is reserved for them. So is an on/off or setpoint class whose
 * algorithm is kept in shadow while the engine is live. Programs are still planned while their algorithm is in shadow,
 * so the engine can report what it would have started, but a program that would start is not booked.
 * <p>
 * The walk is run once per snapshot, however many algorithms ask for it, because it remembers since when each
 * setpoint consumer has been short of its minimum or has covered it, and which program has run.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
@Component(service = SurplusAllocation.class, configurationPid = EnergyEngine.CONFIGURATION_PID, configurationPolicy = ConfigurationPolicy.OPTIONAL)
public class SurplusAllocation {

    private final Set<String> members = ConcurrentHashMap.newKeySet();

    private final SetpointMemory memory = new SetpointMemory();

    private volatile SteeringSettings settings;
    private volatile @Nullable ProgramPlanner programs;
    private final Map<EnergyContext, Walked> lastWalk = new IdentityHashMap<>();

    /**
     * Creates the allocation as OSGi activates it.
     *
     * @param properties the engine configuration
     */
    @Activate
    public SurplusAllocation(Map<String, Object> properties) {
        this(SteeringSettings.fromProperties(properties));
    }

    SurplusAllocation(SteeringSettings settings) {
        this.settings = settings;
    }

    /**
     * Re-reads the settings.
     *
     * @param properties the engine configuration
     */
    @Modified
    protected void modified(Map<String, Object> properties) {
        settings = SteeringSettings.fromProperties(properties);
    }

    void join(String algorithmId) {
        members.add(algorithmId);
    }

    void leave(String algorithmId) {
        members.remove(algorithmId);
    }

    /**
     * Joins the planner of the program consumers.
     *
     * @param planner the planner
     */
    void joinPrograms(ProgramPlanner planner) {
        programs = planner;
    }

    /**
     * Leaves the planner of the program consumers, if it is the one that joined.
     *
     * @param planner the planner
     */
    void leavePrograms(ProgramPlanner planner) {
        if (planner.equals(programs)) {
            programs = null;
        }
    }

    /**
     * Allocates the surplus of one cycle.
     *
     * @param context the snapshot of the cycle
     * @return the decisions for the steered consumers, tagged with the id of the algorithm that owns each
     */
    synchronized List<Decision> allocate(EnergyContext context) {
        SteeringSettings current = settings;
        @Nullable
        ProgramPlanner planner = programs;
        Scope scope = new Scope(steers(DefaultSurplusAlgorithm.ID, current),
                steers(ControllableSurplusAlgorithm.ID, current), planner != null,
                !current.keepsInShadow(BatchWindowAlgorithm.ID));
        // keyed on identity: the same snapshot object is the same cycle, an equal one built later is not
        Walked previous = lastWalk.get(context);
        if (previous != null && previous.scope().equals(scope)) {
            return previous.decisions();
        }
        List<Decision> decisions = List.copyOf(new SurplusWalk(current, memory).allocate(context, scope.simple(),
                scope.setpoints(), planner, scope.bookPrograms()));
        lastWalk.clear();
        lastWalk.put(context, new Walked(scope, decisions));
        return decisions;
    }

    private boolean steers(String algorithmId, SteeringSettings current) {
        return members.contains(algorithmId) && !current.keepsInShadow(algorithmId);
    }

    /**
     * Which profile classes a walk steered.
     *
     * @param simple whether on/off consumers were steered
     * @param setpoints whether setpoint consumers were steered
     * @param programs whether programs were planned
     * @param bookPrograms whether a program that starts was booked
     *
     * @author Stamate Viorel - Initial contribution
     */
    private record Scope(boolean simple, boolean setpoints, boolean programs, boolean bookPrograms) {
    }

    /**
     * The walk of the last snapshot, which every algorithm sharing the allocation is handed in that cycle.
     *
     * @param scope what it steered
     * @param decisions the decisions of the walk
     *
     * @author Stamate Viorel - Initial contribution
     */
    private record Walked(Scope scope, List<Decision> decisions) {
    }
}
