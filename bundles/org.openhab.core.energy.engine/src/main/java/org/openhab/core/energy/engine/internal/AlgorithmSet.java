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

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.energy.engine.AlgorithmInfo;
import org.openhab.core.energy.engine.Decision;
import org.openhab.core.energy.engine.EnergyAlgorithm;
import org.openhab.core.energy.engine.EnergyContext;
import org.openhab.core.energy.engine.EnergyOverrides;
import org.openhab.core.energy.engine.OverrideInfo;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The algorithms the engine evaluates: the ones contributed as OSGi services and the ones registered under an id, as a
 * script does.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
final class AlgorithmSet {

    private final Logger logger = LoggerFactory.getLogger(AlgorithmSet.class);
    private final List<EnergyAlgorithm> contributed = new CopyOnWriteArrayList<>();
    private final Map<String, EnergyAlgorithm> registered = new ConcurrentHashMap<>();

    void contribute(EnergyAlgorithm algorithm) {
        contributed.add(algorithm);
        logger.debug("Energy algorithm '{}' contributed", algorithm.getId());
    }

    void withdraw(EnergyAlgorithm algorithm) {
        contributed.remove(algorithm);
        logger.debug("Energy algorithm '{}' withdrawn", algorithm.getId());
    }

    void register(String id, int priority, EnergyAlgorithm algorithm) {
        registered.put(id, new NamedAlgorithm(id, priority, algorithm));
        logger.debug("Registered energy algorithm '{}' with priority {}", id, priority);
    }

    boolean unregister(String id) {
        boolean removed = registered.remove(id) != null;
        if (removed) {
            logger.debug("Unregistered energy algorithm '{}'", id);
        }
        return removed;
    }

    /** Returns the algorithms of the next cycle, in the order they will be evaluated in. */
    List<EnergyAlgorithm> ordered() {
        List<EnergyAlgorithm> all = new ArrayList<>(contributed);
        all.addAll(registered.values());
        return EvaluationPass.ordered(all);
    }

    List<AlgorithmInfo> infos() {
        return ordered().stream().map(algorithm -> new AlgorithmInfo(algorithm.getId(), algorithm.getPriority()))
                .toList();
    }

    /** Returns the overrides of the contributed algorithm that keeps them, or none. */
    List<OverrideInfo> overrides() {
        for (EnergyAlgorithm algorithm : contributed) {
            if (algorithm instanceof EnergyOverrides overrides) {
                return overrides.overrides();
            }
        }
        return List.of();
    }

    /** Returns the algorithms of one class, a registered one unwrapped from its id. */
    <T extends EnergyAlgorithm> List<T> ofType(Class<T> type) {
        return ordered().stream()
                .map(algorithm -> algorithm instanceof NamedAlgorithm named ? named.delegate() : algorithm)
                .filter(type::isInstance).map(type::cast).toList();
    }

    /**
     * An algorithm registered under an explicit identity, which is how a bare lambda from a script gets an id and a
     * priority without the script having to implement three methods.
     */
    private record NamedAlgorithm(String id, int priority, EnergyAlgorithm delegate) implements EnergyAlgorithm {

        @Override
        public List<Decision> evaluate(EnergyContext context) {
            return delegate.evaluate(context);
        }

        @Override
        public String getId() {
            return id;
        }

        @Override
        public int getPriority() {
            return priority;
        }
    }
}
