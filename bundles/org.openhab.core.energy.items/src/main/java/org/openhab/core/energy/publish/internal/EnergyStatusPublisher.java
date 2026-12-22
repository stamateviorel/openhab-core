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
package org.openhab.core.energy.publish.internal;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.energy.EnergyConstants;
import org.openhab.core.energy.events.EnergyCycleDTO;
import org.openhab.core.energy.events.EnergyCycleEvent;
import org.openhab.core.energy.events.EnergyDecisionEvent;
import org.openhab.core.energy.publish.EnergyItems;
import org.openhab.core.events.AbstractEvent;
import org.openhab.core.events.Event;
import org.openhab.core.events.EventFilter;
import org.openhab.core.events.EventPublisher;
import org.openhab.core.events.EventSubscriber;
import org.openhab.core.events.TopicPrefixEventFilter;
import org.openhab.core.i18n.LocaleProvider;
import org.openhab.core.i18n.TranslationProvider;
import org.openhab.core.items.events.ItemEventFactory;
import org.openhab.core.library.types.StringType;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.ConfigurationPolicy;
import org.osgi.service.component.annotations.Modified;
import org.osgi.service.component.annotations.Reference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Turns the energy framework's cycle and decision events into the two status Items. It posts state updates only,
 * and only when the text changes, and nothing while the Items are switched off.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
@Component(immediate = true, service = EventSubscriber.class, configurationPid = EnergyConstants.CONFIGURATION_PID, configurationPolicy = ConfigurationPolicy.OPTIONAL)
public class EnergyStatusPublisher implements EventSubscriber {

    private static final Set<String> SUBSCRIBED = Set.of(EnergyCycleEvent.TYPE, EnergyDecisionEvent.TYPE);
    private static final EventFilter TOPIC_FILTER = new TopicPrefixEventFilter("openhab/energy/");
    private static final String SEPARATOR = " · ";
    private static final String SOURCE = AbstractEvent.buildSource(EnergyConstants.EVENT_SOURCE, "status");

    private final Logger logger = LoggerFactory.getLogger(EnergyStatusPublisher.class);

    private final EventPublisher eventPublisher;
    private final EnergyTexts texts;
    private final Object lock = new Object();

    private @Nullable EnergyCycleDTO lastCycle;
    private String lastDecision = "";
    private String publishedStatus = "";
    private String publishedLevel = "";
    private boolean enabled;

    /** Creates a publisher with English texts and the Items on. */
    public EnergyStatusPublisher(EventPublisher eventPublisher) {
        this(eventPublisher, EnergyTexts.english(), Map.of(EnergyItemProvider.CONFIG_ENABLED, true));
    }

    @Activate
    public EnergyStatusPublisher(final @Reference EventPublisher eventPublisher,
            final @Reference TranslationProvider translations, final @Reference LocaleProvider locales,
            Map<String, Object> properties) {
        this(eventPublisher, new EnergyTexts(translations, locales), properties);
    }

    EnergyStatusPublisher(EventPublisher eventPublisher, EnergyTexts texts, Map<String, Object> properties) {
        this.eventPublisher = eventPublisher;
        this.texts = texts;
        this.enabled = EnergyItemProvider.isEnabled(properties);
    }

    /** Applies a changed configuration; switching the Items on publishes the last cycle again. */
    @Modified
    public void modified(Map<String, Object> properties) {
        synchronized (lock) {
            boolean wanted = EnergyItemProvider.isEnabled(properties);
            if (wanted == enabled) {
                return;
            }
            enabled = wanted;
            publishedStatus = "";
            publishedLevel = "";
            if (wanted) {
                publish();
            }
        }
    }

    @Override
    public Set<String> getSubscribedEventTypes() {
        return SUBSCRIBED;
    }

    @Override
    public @Nullable EventFilter getEventFilter() {
        return TOPIC_FILTER;
    }

    @Override
    public void receive(Event event) {
        synchronized (lock) {
            if (event instanceof EnergyCycleEvent cycleEvent) {
                lastCycle = cycleEvent.getCycle();
            } else if (event instanceof EnergyDecisionEvent decisionEvent) {
                lastDecision = decisionEvent.getStatus() + " " + decisionEvent.getParticipantId() + " "
                        + decisionEvent.getDecision().action;
            } else {
                return;
            }
            if (enabled) {
                publish();
            }
        }
    }

    private void publish() {
        EnergyCycleDTO cycle = lastCycle;
        if (cycle == null) {
            return;
        }
        String level = cycle.stopped ? texts.get("state.stopped", EnergyItems.UNKNOWN_WHILE_STOPPED) : cycle.level;
        if (!level.equals(publishedLevel)) {
            publishedLevel = level;
            post(EnergyItems.CURRENT_LEVEL, level);
        }
        String status = statusLine(cycle);
        if (!status.equals(publishedStatus)) {
            publishedStatus = status;
            post(EnergyItems.ENGINE_STATUS, status);
        }
    }

    /**
     * Posts a state update for one Item; a failure is logged and swallowed.
     *
     *
     * @param itemName the Item to update
     * @param value what it should say
     */
    private void post(String itemName, String value) {
        try {
            eventPublisher.post(ItemEventFactory.createStateEvent(itemName, new StringType(value), SOURCE));
        } catch (RuntimeException e) {
            logger.debug("Could not update {}: {}", itemName, e.getMessage());
        }
    }

    /**
     * Renders one cycle as the sentence the status Item carries.
     *
     * @param cycle the cycle summary as it came off the bus
     * @return the status line
     */
    private String statusLine(EnergyCycleDTO cycle) {
        if (cycle.stopped) {
            return texts.get("status.stopped",
                    "Master stop engaged - no evaluation runs and no device protection is enforced");
        }
        List<String> parts = new ArrayList<>();
        parts.add(cycle.level);
        parts.add(cycle.shadow ? texts.get("status.shadow", "shadow") : texts.get("status.live", "live"));
        parts.add(cycle.participants == 1 ? texts.get("status.participant", "{0} participant", cycle.participants)
                : texts.get("status.participants", "{0} participants", cycle.participants));
        if (cycle.measurementsStale) {
            parts.add(texts.get("status.measurementsStale", "measurements stale"));
        }
        int conditions = cycle.participantGaps.size();
        if (conditions > 0) {
            parts.add(conditions == 1 ? texts.get("status.condition", "{0} participant condition", conditions)
                    : texts.get("status.conditions", "{0} participant conditions", conditions));
        }
        parts.add(cycle.outcomes.isEmpty() ? texts.get("status.nothingToDecide", "nothing to decide")
                : outcomes(cycle.outcomes));
        if (!lastDecision.isEmpty()) {
            parts.add(texts.get("status.last", "last: {0}", lastDecision));
        }
        return String.join(SEPARATOR, parts);
    }

    /**
     * Renders the outcome counts of a cycle, in outcome-name order so the line is stable.
     *
     * @param counts how many decisions ended in each outcome
     * @return the rendering
     */
    private static String outcomes(Map<String, Integer> counts) {
        List<String> rendered = new ArrayList<>();
        counts.entrySet().stream().sorted(Map.Entry.comparingByKey())
                .forEach(entry -> rendered.add(entry.getValue() + " " + entry.getKey().toLowerCase(Locale.ROOT)));
        return String.join(", ", rendered);
    }
}
