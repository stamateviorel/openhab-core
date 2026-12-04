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

import java.util.List;
import java.util.Map;
import java.util.OptionalDouble;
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
 * The surplus allocation {@link DefaultSurplusAlgorithm} and {@link ControllableSurplusAlgorithm} share, so that a
 * watt one of them hands out is not offered by the other.
 * <p>
 * Each algorithm joins it while it is active. A profile class whose algorithm has not joined, or is kept in shadow
 * while the engine is live, is left out of the walk: its consumers keep what they draw and nothing is reserved for
 * them. A program is not part of the walk; it is offered what the walk leaves at its priority.
 * <p>
 * The walk is run once per snapshot, however many algorithms ask for it, because it remembers since when each
 * setpoint consumer has been short of its minimum or has covered it.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
@Component(service = SurplusAllocation.class, configurationPid = EnergyEngine.CONFIGURATION_PID, configurationPolicy = ConfigurationPolicy.OPTIONAL)
public class SurplusAllocation {

    private final Set<String> members = ConcurrentHashMap.newKeySet();

    private final SetpointMemory memory = new SetpointMemory();

    private volatile SteeringSettings settings;
    private @Nullable Walked lastWalk;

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
     * Allocates the surplus of one cycle.
     *
     * @param context the snapshot of the cycle
     * @return the decisions for the steered consumers, tagged with the id of the algorithm that owns each
     */
    synchronized List<Decision> allocate(EnergyContext context) {
        SteeringSettings current = settings;
        boolean steerSimple = steers(DefaultSurplusAlgorithm.ID, current);
        boolean steerSetpoints = steers(ControllableSurplusAlgorithm.ID, current);
        Walked previous = lastWalk;
        if (previous != null && previous.context().equals(context) && previous.steerSimple() == steerSimple
                && previous.steerSetpoints() == steerSetpoints) {
            return previous.decisions();
        }
        List<Decision> decisions = List
                .copyOf(new SurplusWalk(current, memory).allocate(context, steerSimple, steerSetpoints));
        lastWalk = new Walked(context, steerSimple, steerSetpoints, decisions);
        return decisions;
    }

    /**
     * Returns what the allocation leaves for a consumer that is not part of it, such as a program.
     *
     * @param context the snapshot of the cycle
     * @param priority the priority of the consumer asking
     * @return the watts left, negative while the site imports, or empty without a grid reading
     */
    synchronized OptionalDouble leftFor(EnergyContext context, int priority) {
        SteeringSettings current = settings;
        return new SurplusWalk(current, memory.copy()).leftFor(context, priority,
                steers(DefaultSurplusAlgorithm.ID, current), steers(ControllableSurplusAlgorithm.ID, current));
    }

    private boolean steers(String algorithmId, SteeringSettings current) {
        return members.contains(algorithmId) && !current.keepsInShadow(algorithmId);
    }

    /**
     * The walk of the last snapshot, which every algorithm sharing the allocation is handed in that cycle.
     *
     * @param context the snapshot
     * @param steerSimple whether on/off consumers were steered
     * @param steerSetpoints whether setpoint consumers were steered
     * @param decisions the decisions of the walk
     *
     * @author Stamate Viorel - Initial contribution
     */
    private record Walked(EnergyContext context, boolean steerSimple, boolean steerSetpoints,
            List<Decision> decisions) {
    }
}
