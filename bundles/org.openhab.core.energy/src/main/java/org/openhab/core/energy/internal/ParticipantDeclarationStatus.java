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
import java.util.concurrent.ConcurrentSkipListMap;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.config.core.status.ConfigStatusCallback;
import org.openhab.core.config.core.status.ConfigStatusMessage;
import org.openhab.core.config.core.status.ConfigStatusProvider;
import org.openhab.core.config.core.status.ConfigStatusSource;
import org.osgi.service.component.annotations.Component;

/**
 * The machine-readable report of the declaration plane: which {@code energy:} declarations could not be used, and
 * which were accepted with something redundant in them.
 * <p>
 * A malformed declaration skips the <em>whole</em> participant, never half of it, and the requirement is that this
 * is reported rather than inferred from a warning somebody has to be tailing the log to see. A pull-based status
 * provider is the surface core already has for that; it needs neither an event nor an Item write.
 * <p>
 * Core asks only the <em>first</em> provider that supports an entity, so this provider answers for its own entity
 * id and cannot share one with the engine's status provider.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
@Component(immediate = true, service = { ConfigStatusProvider.class, ParticipantDeclarationStatus.class })
public class ParticipantDeclarationStatus implements ConfigStatusProvider {

    /**
     * The entity whose configuration status this provider reports.
     */
    public static final String ENTITY_ID = "org.openhab.energy.participants";

    /**
     * The message key suffix of a declaration the parser refused.
     */
    public static final String KEY_MALFORMED_DECLARATION = "malformed-declaration";

    /**
     * The message key suffix of a declaration that was accepted with something redundant in it.
     */
    public static final String KEY_DECLARATION_WARNING = "declaration-warning";

    private static final String ERRORS = "1:";
    private static final String DECLARATION_WARNINGS = "2:";

    private final Map<String, ConfigStatusMessage> messages = new ConcurrentSkipListMap<>();

    private volatile @Nullable ConfigStatusCallback callback;

    @Override
    public Collection<ConfigStatusMessage> getConfigStatus() {
        return List.copyOf(messages.values());
    }

    @Override
    public boolean supportsEntity(String entityId) {
        return ENTITY_ID.equals(entityId);
    }

    @Override
    public void setConfigStatusCallback(@Nullable ConfigStatusCallback configStatusCallback) {
        callback = configStatusCallback;
    }

    /**
     * Records that a declaration was refused whole, replacing anything previously reported about that item.
     *
     * @param itemName the item carrying the declaration
     * @param reason why it could not be used
     */
    public void declarationRejected(String itemName, String reason) {
        boolean changed = forget(itemName);
        changed |= messages.put(ERRORS + itemName, ConfigStatusMessage.Builder.error(itemName)
                .withMessageKeySuffix(KEY_MALFORMED_DECLARATION).withArguments(itemName, reason).build()) == null;
        announce(changed);
    }

    /**
     * Records that a declaration was accepted, with whatever was redundant in it.
     *
     * @param itemName the item carrying the declaration
     * @param warnings what the parser reported, possibly empty
     */
    public void declarationAccepted(String itemName, List<String> warnings) {
        boolean changed = forget(itemName);
        for (String warning : warnings) {
            changed |= messages.put(DECLARATION_WARNINGS + itemName + ":" + warning,
                    ConfigStatusMessage.Builder.warning(itemName).withMessageKeySuffix(KEY_DECLARATION_WARNING)
                            .withArguments(itemName, warning).build()) == null;
        }
        announce(changed);
    }

    /**
     * Forgets everything reported about one item, which is what deleting its declaration means.
     *
     * @param itemName the item that no longer declares anything
     */
    public void declarationWithdrawn(String itemName) {
        announce(forget(itemName));
    }

    private boolean forget(String itemName) {
        return messages.keySet().removeIf(
                key -> key.equals(ERRORS + itemName) || key.startsWith(DECLARATION_WARNINGS + itemName + ":"));
    }

    private void announce(boolean changed) {
        ConfigStatusCallback listener = callback;
        if (changed && listener != null) {
            listener.configUpdated(new ParticipantDeclarationStatusSource());
        }
    }

    /**
     * Names the declaration plane as the entity whose configuration status changed.
     *
     * @author Stamate Viorel - Initial contribution
     */
    private static final class ParticipantDeclarationStatusSource extends ConfigStatusSource {

        private ParticipantDeclarationStatusSource() {
            super(ENTITY_ID);
        }

        @Override
        public String getTopic() {
            return "openhab/energy/" + entityId + "/config/status";
        }
    }
}
