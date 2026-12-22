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

import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.energy.EnergyConstants;
import org.openhab.core.energy.engine.Decision;
import org.openhab.core.energy.engine.EnergyContext;
import org.openhab.core.energy.engine.internal.support.DemandPlanner;
import org.openhab.core.energy.engine.internal.support.ProgramPlanner;
import org.openhab.core.energy.engine.internal.support.SteeringSettings;
import org.openhab.core.energy.plan.internal.BatchWindowAlgorithm;
import org.openhab.core.energy.plan.internal.DemandWindowAlgorithm;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.ConfigurationPolicy;
import org.osgi.service.component.annotations.Modified;

/**
 * The surplus allocation {@link DefaultSurplusAlgorithm}, {@link ControllableSurplusAlgorithm} and
 * {@link BatchWindowAlgorithm} share, so that a watt one of them hands out is not offered by
 * another. Each algorithm joins it while it is active. The walk runs once per snapshot and its
 * result is reused for every caller of the same cycle, as long as the set of steered profile classes
 * is unchanged.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
@Component(service = SurplusAllocation.class, configurationPid = EnergyConstants.CONFIGURATION_PID, configurationPolicy = ConfigurationPolicy.OPTIONAL)
public class SurplusAllocation {

    private final Set<String> members = ConcurrentHashMap.newKeySet();

    private final SetpointMemory memory = new SetpointMemory();

    private volatile SteeringSettings settings;
    private volatile @Nullable ProgramPlanner programs;
    private volatile @Nullable DemandPlanner demands;
    private final Map<EnergyContext, Walked> lastWalk = new IdentityHashMap<>();

    /** Creates the allocation as OSGi activates it. */
    @Activate
    public SurplusAllocation(Map<String, Object> properties) {
        this(SteeringSettings.fromProperties(properties));
    }

    public SurplusAllocation(SteeringSettings settings) {
        this.settings = settings;
    }

    /** Re-reads the settings. */
    @Modified
    protected void modified(Map<String, Object> properties) {
        settings = SteeringSettings.fromProperties(properties);
    }

    public void join(String algorithmId) {
        members.add(algorithmId);
    }

    public void leave(String algorithmId) {
        members.remove(algorithmId);
    }

    /** Joins the planner of the program consumers. */
    public void joinPrograms(ProgramPlanner planner) {
        programs = planner;
    }

    /** Leaves the planner of the program consumers, if it is the one that joined. */
    public void leavePrograms(ProgramPlanner planner) {
        if (planner.equals(programs)) {
            programs = null;
        }
    }

    /** Allocates the surplus of one cycle. */
    public void joinDemands(DemandPlanner planner) {
        demands = planner;
    }

    public void leaveDemands(DemandPlanner planner) {
        if (planner.equals(demands)) {
            demands = null;
        }
    }

    public synchronized List<Decision> allocate(EnergyContext context) {
        SteeringSettings current = settings;
        @Nullable
        ProgramPlanner planner = programs;
        @Nullable
        DemandPlanner demandPlanner = demands;
        Scope scope = new Scope(steers(DefaultSurplusAlgorithm.ID, current),
                steers(ControllableSurplusAlgorithm.ID, current), planner != null,
                !current.keepsInShadow(BatchWindowAlgorithm.ID),
                demandPlanner != null && !current.keepsInShadow(DemandWindowAlgorithm.ID));
        // keyed on identity: the same snapshot object is the same cycle, an equal one built later
        // is not
        Walked previous = lastWalk.get(context);
        if (previous != null && previous.scope().equals(scope)) {
            return previous.decisions();
        }
        List<Decision> decisions = List.copyOf(new SurplusWalk(current, memory).allocate(context, scope.simple(),
                scope.setpoints(), planner, scope.bookPrograms(), scope.demands() ? demandPlanner : null));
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
     * @author Stamate Viorel - Initial contribution
     */
    private record Scope(boolean simple, boolean setpoints, boolean programs, boolean bookPrograms, boolean demands) {
    }

    /**
     * The walk of the last snapshot, which every algorithm sharing the allocation is handed in that
     * cycle.
     *
     * @author Stamate Viorel - Initial contribution
     */
    private record Walked(Scope scope, List<Decision> decisions) {
    }
}
