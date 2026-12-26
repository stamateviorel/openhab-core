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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import java.security.Principal;
import java.util.Set;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.junit.jupiter.api.Test;
import org.openhab.core.auth.Authentication;
import org.openhab.core.auth.GenericUser;
import org.openhab.core.auth.Role;

import jakarta.ws.rs.core.SecurityContext;

/**
 * Tests for {@link RequestAuthentication}. The contexts are plain mocks on purpose: resources do not get the context
 * that was set for the request, but a wrapper that only has the methods of {@link SecurityContext}.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class RequestAuthenticationTest {

    private static Authentication authenticate(@Nullable Principal principal, String... roles) {
        SecurityContext context = mock(SecurityContext.class);
        when(context.getUserPrincipal()).thenReturn(principal);
        when(context.isUserInRole(any())).thenAnswer(i -> Set.of(roles).contains(i.<String> getArgument(0)));
        return RequestAuthentication.of(context);
    }

    @Test
    public void userHasOwnRoles() {
        Authentication authentication = authenticate(new GenericUser("alice", Set.of("kid", "guard")));
        assertEquals("alice", authentication.getUsername());
        assertEquals(Set.of("kid", "guard"), authentication.getRoles());
    }

    @Test
    public void guestOnlyHasGuestRole() {
        assertEquals(Set.of(Role.GUEST), authenticate(null, Role.GUEST).getRoles());
    }

    @Test
    public void unknownCallersHaveNoRoles() {
        assertEquals(Set.of(), authenticate(null, Role.USER).getRoles());
        assertEquals(Set.of(), authenticate(() -> "someone", Role.ADMIN).getRoles());
    }
}
