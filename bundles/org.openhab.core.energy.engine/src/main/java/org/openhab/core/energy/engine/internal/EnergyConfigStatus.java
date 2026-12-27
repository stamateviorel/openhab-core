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

import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.function.BiFunction;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.config.core.status.ConfigStatusCallback;
import org.openhab.core.config.core.status.ConfigStatusMessage;
import org.openhab.core.config.core.status.ConfigStatusProvider;
import org.openhab.core.config.core.status.ConfigStatusSource;
import org.openhab.core.energy.EnergyConstants;
import org.osgi.service.component.annotations.Component;

/**
 * The machine-readable half of the engine's report: a setting that is not used as written, what it
 * is managing with a gap in the declaration, and what the planes could not do as the site asked. Declarations that
 * could not be
 * read at all are reported by the declaration plane itself, in {@code
 * ParticipantDeclarationStatus}.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
@Component(immediate = true, service = { ConfigStatusProvider.class, EnergyConfigStatus.class })
public class EnergyConfigStatus implements ConfigStatusProvider {

    /** The message key suffix of a setting whose value is not used as written. */
    public static final String KEY_SETTING_CONDITION = "setting-condition";

    /** The message key suffix of a participant the engine manages with a gap in its declaration. */
    public static final String KEY_PARTICIPANT_GAP = "participant-gap";

    /**
     * The message key suffix of a condition the engine reports about a participant that needs
     * nothing done.
     */
    public static final String KEY_PARTICIPANT_NOTE = "participant-note";

    /** The message key suffix of something the objective plane could not do as the site asked. */
    public static final String KEY_OBJECTIVE_CONDITION = "objective-condition";

    /**
     * The message key suffix of something the objective plane is reporting that needs nothing done.
     */
    public static final String KEY_OBJECTIVE_NOTE = "objective-note";

    /** The message key suffix of something the forecast plane has to report about a role. */
    public static final String KEY_FORECAST_CONDITION = "forecast-condition";

    /**
     * The message key suffix of something the plan coordinator has to report about its last
     * derivation.
     */
    public static final String KEY_PLAN_CONDITION = "plan-condition";

    /** The message key suffix of something the plan coordinator reports that needs nothing done. */
    public static final String KEY_PLAN_NOTE = "plan-note";

    private static final String SETTING_CONDITIONS = "2:";
    private static final String PARTICIPANT_GAPS = "3:";
    private static final String PARTICIPANT_NOTES = "4:";
    private static final String OBJECTIVE_CONDITIONS = "5:";
    private static final String OBJECTIVE_NOTES = "6:";
    private static final String FORECAST_CONDITIONS = "7:";
    private static final String PLAN_CONDITIONS = "8:";
    private static final String PLAN_NOTES = "9:";

    private final Map<String, ConfigStatusMessage> messages = new ConcurrentSkipListMap<>();

    private final Map<String, Map<String, String>> reported = new HashMap<>();

    private volatile @Nullable ConfigStatusCallback callback;

    @Override
    public Collection<ConfigStatusMessage> getConfigStatus() {
        return List.copyOf(messages.values());
    }

    @Override
    public boolean supportsEntity(String entityId) {
        return EnergyConstants.CONFIGURATION_PID.equals(entityId);
    }

    @Override
    public void setConfigStatusCallback(@Nullable ConfigStatusCallback configStatusCallback) {
        callback = configStatusCallback;
    }

    /** Replaces the set of settings whose value is not used as written, by the name of the setting. */
    public void settingConditions(Map<String, String> conditions) {
        replace(SETTING_CONDITIONS, conditions, (name, text) -> ConfigStatusMessage.Builder.warning(name)
                .withMessageKeySuffix(KEY_SETTING_CONDITION).withArguments(name, text).build());
    }

    /** Replaces the set of gaps in the declarations the engine is currently working from. */
    public void participantGaps(Map<String, String> gaps) {
        replace(PARTICIPANT_GAPS, gaps, (id, text) -> ConfigStatusMessage.Builder.warning(id)
                .withMessageKeySuffix(KEY_PARTICIPANT_GAP).withArguments(id, text).build());
    }

    /** Replaces the set of conditions the engine is reporting that need nothing done. */
    public void participantNotes(Map<String, String> notes) {
        replace(PARTICIPANT_NOTES, notes, (id, text) -> ConfigStatusMessage.Builder.information(id)
                .withMessageKeySuffix(KEY_PARTICIPANT_NOTE).withArguments(id, text).build());
    }

    /**
     * Replaces the set of conditions the objective plane is reporting that a site should act on: an
     * objective that is selected but not installed, one whose data plane is absent, a selection
     * that was degraded or refused, a contributed objective that was refused an id.
     */
    public void objectiveConditions(Map<String, String> conditions) {
        replace(OBJECTIVE_CONDITIONS, conditions, (id, text) -> ConfigStatusMessage.Builder.warning(id)
                .withMessageKeySuffix(KEY_OBJECTIVE_CONDITION).withArguments(id, text).build());
    }

    /**
     * Replaces the set of conditions the objective plane is reporting that need nothing done: a
     * site optimizing for cost because it selected nothing, or a rule that is in force but inert
     * because the data it turns on is not forecast anywhere.
     */
    public void objectiveNotes(Map<String, String> notes) {
        replace(OBJECTIVE_NOTES, notes, (id, text) -> ConfigStatusMessage.Builder.information(id)
                .withMessageKeySuffix(KEY_OBJECTIVE_NOTE).withArguments(id, text).build());
    }

    /**
     * Replaces the set of conditions the forecast plane is reporting: a role nothing is registered
     * for, a source that went dark and left the site planning on a baseline, a run older than the
     * age the site declared, a preferred source that is not installed, a series published in a unit
     * its role does not carry.
     */
    public void forecastConditions(Map<String, String> conditions) {
        replace(FORECAST_CONDITIONS, conditions, (id, text) -> ConfigStatusMessage.Builder.warning(id)
                .withMessageKeySuffix(KEY_FORECAST_CONDITION).withArguments(id, text).build());
    }

    /** Replaces what the plan coordinator has to say about its most recent derivation. */
    public void planConditions(Map<String, String> conditions) {
        replace(PLAN_CONDITIONS, conditions, (id, text) -> ConfigStatusMessage.Builder.warning(id)
                .withMessageKeySuffix(KEY_PLAN_CONDITION).withArguments(id, text).build());
    }

    /** Replaces what the plan coordinator reports about its last derivation that needs nothing done. */
    public void planNotes(Map<String, String> notes) {
        replace(PLAN_NOTES, notes, (id, text) -> ConfigStatusMessage.Builder.information(id)
                .withMessageKeySuffix(KEY_PLAN_NOTE).withArguments(id, text).build());
    }

    /*
     * The planes report on every engine pass, so an unchanged set must not be announced again: each
     * announcement is an event on the bus.
     */
    private synchronized void replace(String prefix, Map<String, String> entries,
            BiFunction<String, String, ConfigStatusMessage> message) {
        Map<String, String> current = Map.copyOf(entries);
        if (current.equals(reported.getOrDefault(prefix, Map.of()))) {
            return;
        }
        reported.put(prefix, current);
        messages.keySet().removeIf(key -> key.startsWith(prefix));
        current.forEach((id, text) -> messages.put(prefix + id, message.apply(id, text)));
        ConfigStatusCallback listener = callback;
        if (listener != null) {
            listener.configUpdated(new EnergyConfigStatusSource());
        }
    }

    /**
     * Names the engine as the entity whose configuration status changed.
     *
     * @author Stamate Viorel - Initial contribution
     */
    private static final class EnergyConfigStatusSource extends ConfigStatusSource {

        private EnergyConfigStatusSource() {
            super(EnergyConstants.CONFIGURATION_PID);
        }

        @Override
        public String getTopic() {
            return "openhab/energy/" + entityId + "/config/status";
        }
    }
}
