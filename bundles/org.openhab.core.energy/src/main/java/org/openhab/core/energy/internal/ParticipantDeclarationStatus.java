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
package org.openhab.core.energy.internal;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.config.core.status.ConfigStatusCallback;
import org.openhab.core.config.core.status.ConfigStatusMessage;
import org.openhab.core.config.core.status.ConfigStatusProvider;
import org.openhab.core.config.core.status.ConfigStatusSource;
import org.openhab.core.energy.DeclarationProblem;
import org.openhab.core.energy.spi.EnergyDeclarations;
import org.osgi.service.component.annotations.Component;

/**
 * The machine-readable report of the declaration plane: which {@code energy:} declarations could not be used, and which
 * were accepted with something redundant in them.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
@Component(immediate = true, service = { ConfigStatusProvider.class, DeclarationStatusReporter.class })
public class ParticipantDeclarationStatus implements ConfigStatusProvider, DeclarationStatusReporter {

    /** The message key suffix of a declaration the parser refused. */
    public static final String KEY_MALFORMED_DECLARATION = "malformed-declaration";

    /** The message key suffix of a declaration that was accepted with something redundant in it. */
    public static final String KEY_DECLARATION_WARNING = "declaration-warning";

    private volatile List<DeclarationProblem> problems = List.of();
    private volatile @Nullable ConfigStatusCallback callback;

    /** Returns the refused declarations first, then the warnings, each by Item name. */
    @Override
    public Collection<ConfigStatusMessage> getConfigStatus() {
        Map<String, ConfigStatusMessage> errors = new TreeMap<>();
        Map<String, ConfigStatusMessage> warnings = new TreeMap<>();
        for (DeclarationProblem problem : problems) {
            String itemName = problem.itemName();
            if (problem.refused()) {
                errors.put(itemName,
                        ConfigStatusMessage.Builder.error(itemName).withMessageKeySuffix(KEY_MALFORMED_DECLARATION)
                                .withArguments(itemName, problem.message()).build());
            } else {
                warnings.put(itemName + ":" + problem.message(),
                        ConfigStatusMessage.Builder.warning(itemName).withMessageKeySuffix(KEY_DECLARATION_WARNING)
                                .withArguments(itemName, problem.message()).build());
            }
        }
        return Stream.concat(errors.values().stream(), warnings.values().stream()).toList();
    }

    @Override
    public boolean supportsEntity(String entityId) {
        return EnergyDeclarations.STATUS_ENTITY_ID.equals(entityId);
    }

    @Override
    public void setConfigStatusCallback(@Nullable ConfigStatusCallback configStatusCallback) {
        callback = configStatusCallback;
    }

    /** Nothing is announced when the same problems are reported again. */
    @Override
    public synchronized void report(List<DeclarationProblem> problems) {
        if (this.problems.equals(problems)) {
            return;
        }
        this.problems = List.copyOf(problems);
        ConfigStatusCallback listener = callback;
        if (listener != null) {
            listener.configUpdated(new ParticipantDeclarationStatusSource());
        }
    }

    @Override
    public Map<String, String> getRejections() {
        Map<String, String> rejections = new TreeMap<>();
        problems.stream().filter(DeclarationProblem::refused)
                .forEach(problem -> rejections.put(problem.itemName(), problem.message()));
        return rejections;
    }

    /**
     * Names the declaration plane as the entity whose configuration status changed.
     *
     * @author Stamate Viorel - Initial contribution
     */
    private static final class ParticipantDeclarationStatusSource extends ConfigStatusSource {

        private ParticipantDeclarationStatusSource() {
            super(EnergyDeclarations.STATUS_ENTITY_ID);
        }

        @Override
        public String getTopic() {
            return "openhab/energy/" + entityId + "/config/status";
        }
    }
}
