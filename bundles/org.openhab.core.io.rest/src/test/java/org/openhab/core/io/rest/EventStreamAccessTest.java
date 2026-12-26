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
package org.openhab.core.io.rest;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.openhab.core.auth.Authentication;
import org.openhab.core.auth.AuthorizationService;
import org.openhab.core.auth.ItemAction;
import org.openhab.core.auth.ResourceType;
import org.openhab.core.events.Event;
import org.openhab.core.items.events.ItemEventFactory;
import org.openhab.core.library.types.OnOffType;

/**
 * Tests {@link EventStreamAccess}. The allowed event types are grouped by the client that needs them, so a test that
 * fails names what would break.
 *
 * @author Dan Cunningham - Initial contribution
 */
@NonNullByDefault
public class EventStreamAccessTest {

    @ParameterizedTest
    @ValueSource(strings = { "ItemCommandEvent", "PlayURLEvent" })
    public void userReceivesEventsMainUiNeedsOnEveryPage(String eventType) {
        assertReceivedByEveryone(eventType);
    }

    @ParameterizedTest
    @ValueSource(strings = { "ConversationCreatedEvent", "ConversationRemovedEvent", "ConversationMessageAddedEvent",
            "ConversationMessagesRemovedEvent" })
    public void userReceivesEventsOfMainUiChat(String eventType) {
        assertReceivedByEveryone(eventType);
    }

    @ParameterizedTest
    @ValueSource(strings = { "PlayURLEvent" })
    public void userReceivesEventsBasicUiNeeds(String eventType) {
        assertReceivedByEveryone(eventType);
    }

    @ParameterizedTest
    @ValueSource(strings = { "ItemStateChangedEvent", "GroupItemStateChangedEvent", "PlayURLEvent" })
    public void userReceivesEventsHabpanelNeeds(String eventType) {
        assertReceivedByEveryone(eventType);
    }

    @ParameterizedTest
    @ValueSource(strings = { "ItemAddedEvent", "ItemUpdatedEvent", "ItemRemovedEvent", "ItemStateChangedEvent",
            "GroupItemStateChangedEvent" })
    public void userReceivesEventsHabotNeeds(String eventType) {
        assertReceivedByEveryone(eventType);
    }

    @ParameterizedTest
    @ValueSource(strings = { "ItemCommandEvent" })
    public void userReceivesEventsAndroidAppNeeds(String eventType) {
        assertReceivedByEveryone(eventType);
    }

    @ParameterizedTest
    @ValueSource(strings = { "ItemStateEvent", "ItemStatePredictedEvent", "ItemStateUpdatedEvent",
            "GroupStateUpdatedEvent", "ItemTimeSeriesEvent", "ItemTimeSeriesUpdatedEvent" })
    public void userReceivesOtherItemEventsLikeTheRestApiGives(String eventType) {
        assertReceivedByEveryone(eventType);
    }

    /**
     * Automation tools outside openHAB, such as other rules engines, listen for button presses. The event carries no
     * configuration.
     */
    @ParameterizedTest
    @ValueSource(strings = { "ChannelTriggeredEvent" })
    public void userReceivesChannelTriggersAutomationToolsNeed(String eventType) {
        assertReceivedByEveryone(eventType);
    }

    @ParameterizedTest
    @ValueSource(strings = { "ThingAddedEvent", "ThingUpdatedEvent", "ThingRemovedEvent", "ThingStatusInfoEvent",
            "ThingStatusInfoChangedEvent", "RuleAddedEvent", "RuleUpdatedEvent", "InboxAddedEvent",
            "ItemChannelLinkAddedEvent", "ConfigStatusInfoEvent", "ChannelDescriptionChangedEvent", "AddonEvent",
            "SomeFutureEvent" })
    public void onlyAdminReceivesOtherEvents(String eventType) {
        assertFalse(EventStreamAccess.mayReceive(eventType, false));
        assertTrue(EventStreamAccess.mayReceive(eventType, true));
    }

    private void assertReceivedByEveryone(String eventType) {
        assertTrue(EventStreamAccess.mayReceive(eventType, false));
        assertTrue(EventStreamAccess.mayReceive(eventType, true));
    }

    @Test
    public void groupEventsNeedPermissionForTheMemberToo() {
        AuthorizationService authorizationService = mock(AuthorizationService.class);
        when(authorizationService.isEnabled()).thenReturn(true);
        when(authorizationService.hasPermission(any(), eq(ResourceType.ITEM), anyString(), eq(ItemAction.READ)))
                .thenAnswer(i -> !"Secret".equals(i.getArgument(2)));
        Authentication kid = new Authentication("alice", "kid");

        assertTrue(EventStreamAccess.mayReceive(groupEvent("Lamp"), kid, false, authorizationService));
        assertFalse(EventStreamAccess.mayReceive(groupEvent("Secret"), kid, false, authorizationService));
        assertTrue(EventStreamAccess.mayReceive(groupEvent("Secret"), kid, true, authorizationService));
    }

    private static Event groupEvent(String memberName) {
        return ItemEventFactory.createGroupStateChangedEvent("Group", memberName, OnOffType.ON, OnOffType.OFF, null,
                null);
    }
}
