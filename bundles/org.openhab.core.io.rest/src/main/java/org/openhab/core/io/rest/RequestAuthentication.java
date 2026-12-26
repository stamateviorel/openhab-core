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

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.auth.Authentication;
import org.openhab.core.auth.Role;
import org.openhab.core.auth.User;

import jakarta.ws.rs.core.SecurityContext;

/**
 * Gets the {@link Authentication} of a request to check permissions with.
 * <p>
 * It is read from the user principal, because the {@link SecurityContext} injected into a resource is a wrapper of the
 * JAX-RS implementation, which hides the type of the original one.
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public final class RequestAuthentication {

    private RequestAuthentication() {
    }

    /**
     * Gets the authentication of a request.
     *
     * @param securityContext the security context of the request
     * @return the authentication, which has no roles and thus no permissions if the caller is unknown
     */
    public static Authentication of(SecurityContext securityContext) {
        if (securityContext.getUserPrincipal() instanceof User user) {
            return new Authentication(user.getName(), user.getRoles().toArray(String[]::new));
        }
        return securityContext.isUserInRole(Role.GUEST) ? new Authentication("", Role.GUEST) : new Authentication("");
    }
}
