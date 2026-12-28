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

import java.util.Set;
import java.util.function.BiConsumer;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.auth.Authentication;
import org.openhab.core.auth.User;
import org.openhab.core.common.registry.RegistryChangeListener;

/**
 * Tells long-lived connections about changed users, because they are only authenticated when they are opened.
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public class RoleRevocationListener implements RegistryChangeListener<User> {

    private final BiConsumer<String, Set<String>> callback;

    /**
     * @param callback receives the name and the current roles of each changed user, no roles if the user was removed
     */
    public RoleRevocationListener(BiConsumer<String, Set<String>> callback) {
        this.callback = callback;
    }

    /**
     * Checks whether a connection was opened by the given user with a role the user no longer has. This compares with
     * the current roles only, because users are also updated for other reasons, such as each sign-in.
     *
     * @param authentication the authentication the connection was opened with
     * @param userName the name of the changed user
     * @param currentRoles the current roles of the user
     * @return true if the connection must be closed
     */
    public static boolean isRevoked(Authentication authentication, String userName, Set<String> currentRoles) {
        return userName.equals(authentication.getUsername()) && !currentRoles.containsAll(authentication.getRoles());
    }

    @Override
    public void added(User user) {
        // a new user has no connections
    }

    @Override
    public void removed(User user) {
        callback.accept(user.getName(), Set.of());
    }

    @Override
    public void updated(User oldUser, User user) {
        callback.accept(user.getName(), user.getRoles());
    }
}
