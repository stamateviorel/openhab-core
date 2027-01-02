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

import java.util.Iterator;
import java.util.List;
import java.util.Set;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.auth.Authentication;
import org.openhab.core.auth.AuthorizationService;
import org.openhab.core.auth.ItemAction;
import org.openhab.core.auth.ResourceType;
import org.openhab.core.auth.Role;
import org.openhab.core.auth.User;
import org.openhab.core.auth.UserRegistry;
import org.openhab.core.events.Event;
import org.openhab.core.items.events.AbstractItemRegistryEvent;
import org.openhab.core.items.events.GroupItemStateChangedEvent;
import org.openhab.core.items.events.GroupStateUpdatedEvent;
import org.openhab.core.items.events.ItemEvent;
import org.openhab.core.items.events.ItemEventFactory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import jakarta.ws.rs.core.SecurityContext;

/**
 * Decides what the client of a long-lived connection, such as an event stream, may receive and change.
 * <p>
 * The client is only authenticated when it connects, but permissions can change later. So they have to be checked for
 * each event, and the connection has to be closed as soon as {@link #isOutdated()} tells that the client would be
 * authenticated differently now. The client then connects again and gets what it may still receive. A changed password
 * or a revoked token does not close connections.
 * <p>
 * While role-based access control is disabled, only the rules of {@link EventStreamAccess} apply.
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public final class ConnectionAccess {

    private final Logger logger = LoggerFactory.getLogger(ConnectionAccess.class);

    private final Authentication authentication;
    private final boolean admin;
    private final boolean permissionsEnabled;
    private final AuthorizationService authorizationService;
    private final UserRegistry userRegistry;

    /**
     * @param securityContext the security context of the request that opens the connection
     * @param authorizationService the service to check permissions with
     * @param userRegistry the registry with the current roles of the users
     */
    public ConnectionAccess(SecurityContext securityContext, AuthorizationService authorizationService,
            UserRegistry userRegistry) {
        this.authentication = RequestAuthentication.of(securityContext);
        this.admin = securityContext.isUserInRole(Role.ADMIN);
        this.permissionsEnabled = authorizationService.isEnabled();
        this.authorizationService = authorizationService;
        this.userRegistry = userRegistry;
    }

    /**
     * Tells whether the connection has to be closed, because role-based access control was switched on or off, or
     * because the user was removed or lost a role since the client connected.
     *
     * @return true if the client has to authenticate again
     */
    public boolean isOutdated() {
        if (authorizationService.isEnabled() != permissionsEnabled) {
            return true;
        }
        String userName = authentication.getUsername();
        if (!permissionsEnabled || userName.isEmpty()) {
            return false;
        }
        User user = userRegistry.get(userName);
        return user == null || !rolesOf(user).containsAll(authentication.getRoles());
    }

    /**
     * Gets who the client was authenticated as when it connected.
     *
     * @return the authentication of the client
     */
    public Authentication getAuthentication() {
        return authentication;
    }

    /**
     * Tells whether the client has the administrator role.
     *
     * @return true if it is an administrator
     */
    public boolean isAdmin() {
        return admin;
    }

    /**
     * Checks whether the client may read an item.
     *
     * @param itemName the name of the item
     * @return true if the client may read it
     */
    public boolean mayRead(String itemName) {
        return hasPermission(itemName, ItemAction.READ);
    }

    /**
     * Checks whether the client may send commands and state updates to an item.
     *
     * @param itemName the name of the item
     * @return true if the client may command it
     */
    public boolean mayCommand(String itemName) {
        return hasPermission(itemName, ItemAction.COMMAND);
    }

    /**
     * Gets what the client may receive of an event. Item events need the permission to read the item, and all other
     * events of {@link EventStreamAccess} need the user role.
     * <p>
     * An event of a readable item can name other items: the group member that caused a new state of the group, or the
     * groups of an added or changed item. If the client may not read those, it receives a copy without their names, so
     * that it does not miss the event.
     * <p>
     * The permissions of a removed item can only be checked by its name. Clients that could read it because of its
     * group, tag or location do not receive the event for its removal.
     *
     * @param event the event
     * @return the event itself, a copy without the names of other items, or null if the client may not receive it
     */
    public @Nullable Event filter(Event event) {
        String userName = authentication.getUsername();
        if (!EventStreamAccess.mayReceive(event, admin, userName.isEmpty() ? null : userName)) {
            return null;
        }
        if (admin || !authorizationService.isEnabled()) {
            return event;
        }
        return switch (event) {
            case ItemEvent itemEvent -> mayRead(itemEvent.getItemName()) ? withoutUnreadableMember(itemEvent) : null;
            case AbstractItemRegistryEvent registryEvent ->
                mayRead(registryEvent.getItem().name) ? withoutUnreadableGroups(registryEvent) : null;
            default -> authentication.getRoles().contains(Role.USER) ? event : null;
        };
    }

    private Event withoutUnreadableMember(ItemEvent event) {
        if (event instanceof GroupItemStateChangedEvent changed && !mayRead(changed.getMemberName())) {
            return ItemEventFactory.createStateChangedEvent(changed.getItemName(), changed.getItemState(),
                    changed.getOldItemState(), changed.getLastStateUpdate(), changed.getLastStateChange());
        }
        if (event instanceof GroupStateUpdatedEvent updated && !mayRead(updated.getMemberName())) {
            return ItemEventFactory.createStateUpdatedEvent(updated.getItemName(), updated.getItemState(),
                    updated.getLastStateUpdate());
        }
        return event;
    }

    private @Nullable Event withoutUnreadableGroups(AbstractItemRegistryEvent event) {
        JsonElement payload = JsonParser.parseString(event.getPayload());
        boolean changed = false;
        // the event for a changed item has the new and the old item
        for (JsonElement item : payload instanceof JsonArray items ? items : List.of(payload)) {
            if (item instanceof JsonObject itemObject && itemObject.get("groupNames") instanceof JsonArray groupNames) {
                for (Iterator<JsonElement> it = groupNames.iterator(); it.hasNext();) {
                    if (!mayRead(it.next().getAsString())) {
                        it.remove();
                        changed = true;
                    }
                }
            }
        }
        if (!changed) {
            return event;
        }
        try {
            return new ItemEventFactory().createEvent(event.getType(), event.getTopic(), payload.toString(),
                    event.getSource());
        } catch (Exception e) {
            logger.debug("Not sending event '{}', as the names of its groups cannot be removed", event, e);
            return null;
        }
    }

    private boolean hasPermission(String itemName, ItemAction action) {
        return authorizationService.hasPermission(authentication, ResourceType.ITEM, itemName, action);
    }

    /**
     * Gets the roles of a user. They are missing if they are missing in a hand-edited users.json.
     */
    @SuppressWarnings({ "null", "unused" })
    private static Set<String> rolesOf(User user) {
        Set<String> roles = user.getRoles();
        return roles == null ? Set.of() : roles;
    }
}
