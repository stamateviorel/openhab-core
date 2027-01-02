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

import java.util.Objects;
import java.util.Set;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.openhab.core.auth.AuthorizationService;
import org.openhab.core.auth.GenericUser;
import org.openhab.core.auth.ItemAction;
import org.openhab.core.auth.ManagedUser;
import org.openhab.core.auth.ResourceType;
import org.openhab.core.auth.Role;
import org.openhab.core.auth.UserRegistry;
import org.openhab.core.events.AbstractEvent;
import org.openhab.core.events.Event;
import org.openhab.core.items.events.GroupItemStateChangedEvent;
import org.openhab.core.items.events.ItemEventFactory;
import org.openhab.core.items.events.ItemStateChangedEvent;
import org.openhab.core.items.events.ItemStateUpdatedEvent;
import org.openhab.core.items.events.ItemUpdatedEvent;
import org.openhab.core.library.items.SwitchItem;
import org.openhab.core.library.types.OnOffType;

import com.google.gson.Gson;

import jakarta.ws.rs.core.SecurityContext;

/**
 * Tests {@link ConnectionAccess}.
 *
 * @author Stamate Viorel - Initial contribution
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@NonNullByDefault
public class ConnectionAccessTest {

    private static final Event COMMAND = ItemEventFactory.createCommandEvent("Lamp", OnOffType.ON, null);

    private @Mock @NonNullByDefault({}) AuthorizationService authorizationServiceMock;
    private @Mock @NonNullByDefault({}) UserRegistry userRegistryMock;

    @BeforeEach
    public void setup() {
        when(authorizationServiceMock.isEnabled()).thenReturn(true);
        permitReading("Lamp", "Group");
    }

    private void permitReading(String... itemNames) {
        when(authorizationServiceMock.hasPermission(any(), eq(ResourceType.ITEM), anyString(), eq(ItemAction.READ)))
                .thenAnswer(i -> Set.of(itemNames).contains(i.<String> getArgument(2)));
    }

    /** Connects a user that has the given roles now, or a client without credentials. */
    private ConnectionAccess connect(@Nullable String userName, String... roles) {
        SecurityContext securityContext = mock(SecurityContext.class);
        when(securityContext.isUserInRole(any())).thenAnswer(i -> Set.of(roles).contains(i.<String> getArgument(0)));
        if (userName != null) {
            when(securityContext.getUserPrincipal()).thenReturn(new GenericUser(userName, Set.of(roles)));
            setCurrentRoles(userName, roles);
        }
        return new ConnectionAccess(securityContext, authorizationServiceMock, userRegistryMock);
    }

    private void setCurrentRoles(String userName, String... roles) {
        when(userRegistryMock.get(userName)).thenReturn(new GenericUser(userName, Set.of(roles)));
    }

    @Test
    public void itemEventsNeedReadPermission() {
        ConnectionAccess kid = connect("alice", "kid");

        assertSame(COMMAND, kid.filter(COMMAND));
        permitReading();
        assertNull(kid.filter(COMMAND));
        assertSame(COMMAND, connect("boss", Role.ADMIN).filter(COMMAND));
        when(authorizationServiceMock.isEnabled()).thenReturn(false);
        assertSame(COMMAND, kid.filter(COMMAND));
    }

    @Test
    public void otherEventsNeedUserRole() {
        Event event = event("PlayURLEvent", "{}");

        assertNull(connect("alice", "kid").filter(event));
        assertNull(connect(null, Role.GUEST).filter(event));
        assertSame(event, connect("bob", Role.USER).filter(event));
        assertNull(connect("bob", Role.USER).filter(event("ThingAddedEvent", "{}")));
    }

    @Test
    public void groupEventsDoNotNameUnreadableMembers() {
        ConnectionAccess kid = connect("alice", "kid");
        Event lampChanged = groupChangedBy("Lamp");
        Event safeChanged = groupChangedBy("Safe");

        assertSame(lampChanged, kid.filter(lampChanged));
        ItemStateChangedEvent changed = assertInstanceOf(ItemStateChangedEvent.class, kid.filter(safeChanged));
        assertFalse(changed instanceof GroupItemStateChangedEvent);
        assertEquals("openhab/items/Group/statechanged", changed.getTopic());
        assertEquals(OnOffType.ON, changed.getItemState());
        assertEquals(OnOffType.OFF, changed.getOldItemState());

        Event updated = kid.filter(
                ItemEventFactory.createGroupStateUpdatedEvent("Group", "Safe", OnOffType.ON, null, "source$Safe"));
        assertEquals("openhab/items/Group/stateupdated",
                assertInstanceOf(ItemStateUpdatedEvent.class, updated).getTopic());
        assertNull(Objects.requireNonNull(updated).getSource());

        permitReading("Lamp");
        assertNull(kid.filter(lampChanged));
    }

    @Test
    public void itemRegistryEventsDoNotNameUnreadableGroups() {
        SwitchItem oldLamp = new SwitchItem("Lamp");
        oldLamp.addGroupNames("Group", "Cellar");
        SwitchItem lamp = new SwitchItem("Lamp");
        lamp.addGroupNames("Group", "Attic");
        ConnectionAccess kid = connect("alice", "kid");

        Event updated = kid.filter(ItemEventFactory.createUpdateEvent(lamp, oldLamp));
        String payload = assertInstanceOf(ItemUpdatedEvent.class, updated).getPayload();
        assertTrue(payload.contains("\"groupNames\":[\"Group\"]"), payload);
        assertFalse(payload.contains("Attic") || payload.contains("Cellar"), payload);

        permitReading("Lamp", "Group", "Attic");
        Event added = ItemEventFactory.createAddedEvent(lamp);
        assertSame(added, kid.filter(added));
    }

    /**
     * The permissions never open up the chat of another user, whether role-based access control is enabled or not.
     */
    @ParameterizedTest
    @ValueSource(booleans = { true, false })
    public void conversationEventsStayWithTheirOwner(boolean enabled) {
        when(authorizationServiceMock.isEnabled()).thenReturn(enabled);
        Event event = event("ConversationMessageAddedEvent", "{\"owner\":\"user:alice\"}");

        assertSame(event, connect("alice", Role.USER).filter(event));
        assertNull(connect("bob", Role.USER).filter(event));
        assertNull(connect(null, Role.GUEST).filter(event));
        assertSame(event, connect("boss", Role.ADMIN).filter(event));
    }

    @Test
    public void connectionIsOutdatedWhenUserLosesRoleOrIsRemoved() {
        ConnectionAccess kid = connect("alice", "kid");

        assertFalse(kid.isOutdated());
        setCurrentRoles("alice", "kid", Role.USER);
        assertFalse(kid.isOutdated());
        setCurrentRoles("alice", Role.USER);
        assertTrue(kid.isOutdated());
        when(userRegistryMock.get("alice")).thenReturn(new Gson().fromJson("{'name': 'alice'}", ManagedUser.class));
        assertTrue(kid.isOutdated());
        when(userRegistryMock.get("alice")).thenReturn(null);
        assertTrue(kid.isOutdated());
        assertFalse(connect(null, Role.GUEST).isOutdated());
    }

    @Test
    public void roleTakenAwayWhileConnectingIsNoticed() {
        SecurityContext securityContext = mock(SecurityContext.class);
        when(securityContext.getUserPrincipal()).thenReturn(new GenericUser("alice", Set.of("kid")));
        setCurrentRoles("alice");

        assertTrue(new ConnectionAccess(securityContext, authorizationServiceMock, userRegistryMock).isOutdated());
    }

    @ParameterizedTest
    @ValueSource(booleans = { true, false })
    public void connectionIsOutdatedWhenAccessControlIsSwitched(boolean enabled) {
        when(authorizationServiceMock.isEnabled()).thenReturn(enabled);
        ConnectionAccess user = connect("bob", Role.USER);
        ConnectionAccess anonymous = connect(null, enabled ? Role.GUEST : Role.USER);

        assertFalse(user.isOutdated() || anonymous.isOutdated());
        when(authorizationServiceMock.isEnabled()).thenReturn(!enabled);
        assertTrue(user.isOutdated() && anonymous.isOutdated());
    }

    @Test
    public void lostRolesDoNotMatterWhileDisabled() {
        when(authorizationServiceMock.isEnabled()).thenReturn(false);
        ConnectionAccess user = connect("bob", Role.USER);

        when(userRegistryMock.get("bob")).thenReturn(null);
        assertFalse(user.isOutdated());
    }

    private static Event groupChangedBy(String memberName) {
        return ItemEventFactory.createGroupStateChangedEvent("Group", memberName, OnOffType.ON, OnOffType.OFF, null,
                null);
    }

    private static Event event(String type, String payload) {
        return new AbstractEvent("openhab/test", payload, null) {
            @Override
            public String getType() {
                return type;
            }
        };
    }
}
