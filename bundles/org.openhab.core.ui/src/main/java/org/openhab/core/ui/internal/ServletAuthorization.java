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
package org.openhab.core.ui.internal;

import java.io.IOException;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.auth.Authentication;
import org.openhab.core.auth.AuthenticationException;
import org.openhab.core.auth.AuthorizationService;
import org.openhab.core.auth.ItemAction;
import org.openhab.core.auth.ResourceType;
import org.openhab.core.auth.Role;
import org.openhab.core.auth.SitemapAction;
import org.openhab.core.io.rest.RequestAuthentication;
import org.openhab.core.io.rest.auth.AuthFilter;
import org.openhab.core.sitemap.Widget;
import org.openhab.core.ui.items.ItemUIRegistry;
import org.openhab.core.ui.items.WidgetAuthorization;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.ws.rs.core.SecurityContext;

/**
 * Lets the servlets of this bundle check roles and permissions in the same way as the REST API, whose
 * {@link AuthFilter} does not run for them.
 *
 * @author Dan Cunningham - Initial contribution
 */
@NonNullByDefault
public class ServletAuthorization {

    private final Logger logger = LoggerFactory.getLogger(ServletAuthorization.class);

    private final AuthFilter authFilter;
    private final AuthorizationService authorizationService;

    /**
     * @param authFilter the filter of the REST API
     * @param authorizationService the service to check permissions with
     */
    public ServletAuthorization(AuthFilter authFilter, AuthorizationService authorizationService) {
        this.authFilter = authFilter;
        this.authorizationService = authorizationService;
    }

    /**
     * Gets who sent a request, from its credentials or the implicit user role. Besides the headers accepted by the
     * REST API, the token may be passed in the "accessToken" query parameter, as for WebSockets, because browsers load
     * these servlets in elements that cannot send headers.
     *
     * @param request the request to check
     * @return the authentication to check permissions with, or null if the request may not use these servlets at all
     */
    public @Nullable Authentication authenticate(HttpServletRequest request) {
        try {
            SecurityContext securityContext = authFilter.getSecurityContext(request, true);
            if (securityContext == null) {
                return null;
            }
            Authentication authentication = RequestAuthentication.of(securityContext);
            boolean allowed = securityContext.isUserInRole(Role.USER) || securityContext.isUserInRole(Role.ADMIN)
                    || (authorizationService.isEnabled() && authorizationService.hasAnyPermission(authentication));
            return allowed ? authentication : null;
        } catch (AuthenticationException | IOException | IllegalArgumentException e) {
            // Basic credentials that are not valid Base64 cause an IllegalArgumentException
            logger.debug("Refusing request from {} with invalid credentials: {}", request.getRemoteAddr(),
                    e.getMessage());
            return null;
        }
    }

    /**
     * Checks whether the caller may read an item.
     */
    public boolean mayReadItem(Authentication authentication, String itemName) {
        return authorizationService.hasPermission(authentication, ResourceType.ITEM, itemName, ItemAction.READ);
    }

    /**
     * Checks whether the caller may see a widget of a sitemap.
     */
    public boolean mayReadWidget(Authentication authentication, String sitemapName, Widget widget,
            ItemUIRegistry itemUIRegistry) {
        return authorizationService.hasPermission(authentication, ResourceType.SITEMAP, sitemapName, SitemapAction.READ)
                && WidgetAuthorization.isReadable(widget, authentication, itemUIRegistry, authorizationService);
    }
}
