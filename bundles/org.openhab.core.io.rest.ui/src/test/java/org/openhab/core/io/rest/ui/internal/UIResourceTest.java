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
package org.openhab.core.io.rest.ui.internal;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.Principal;
import java.util.Collection;
import java.util.List;
import java.util.function.Function;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.openhab.core.auth.AuthorizationService;
import org.openhab.core.auth.PageAction;
import org.openhab.core.auth.ResourceType;
import org.openhab.core.auth.Role;
import org.openhab.core.ui.components.RootUIComponent;
import org.openhab.core.ui.components.UIComponentRegistry;
import org.openhab.core.ui.components.UIComponentRegistryFactory;
import org.openhab.core.ui.tiles.TileProvider;

import jakarta.ws.rs.core.CacheControl;
import jakarta.ws.rs.core.Request;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.SecurityContext;

/**
 * Tests for {@link UIResource}.
 *
 * @author Dan Cunningham - Initial contribution
 */
@NonNullByDefault
public class UIResourceTest {

    private final UIComponentRegistryFactory factory = mock(UIComponentRegistryFactory.class);
    private final UIComponentRegistry registry = mock(UIComponentRegistry.class);
    private final SecurityContext anonymous = mock(SecurityContext.class);
    private final SecurityContext user = mock(SecurityContext.class);
    private final SecurityContext admin = mock(SecurityContext.class);
    private final AuthorizationService authorizationService = mock(AuthorizationService.class);
    private UIResource resource = new UIResource(factory, mock(TileProvider.class), authorizationService);

    @BeforeEach
    public void setUp() {
        when(factory.getRegistry(anyString())).thenReturn(registry);
        when(registry.get(anyString())).thenReturn(new RootUIComponent("cameras", "Sitemap"));
        when(user.getUserPrincipal()).thenReturn(mock(Principal.class));
        when(admin.getUserPrincipal()).thenReturn(mock(Principal.class));
        when(admin.isUserInRole(Role.ADMIN)).thenReturn(true);
        when(registry.getAll())
                .thenReturn(List.of(new RootUIComponent("cameras", "Page"), new RootUIComponent("kids", "Page")));
        when(authorizationService.hasPermission(any(), any(), anyString(), any())).thenReturn(true);
        when(authorizationService.filterAuthorized(any(), any(), any(), any(), any()))
                .thenAnswer(i -> i.getArgument(1));
        resource = new UIResource(factory, mock(TileProvider.class), authorizationService);
    }

    @ParameterizedTest
    @ValueSource(strings = { "system:sitemap", "system_sitemap", "SYSTEM:SITEMAP", "\u017Fystem:sitemap",
            "sy\uFB06em:sitemap" })
    public void sitemapComponentsAreOnlyForAdministrators(String namespace) {
        assertEquals(401, resource.getComponentByUID(anonymous, namespace, "cameras").getStatus());
        assertEquals(403, resource.getComponentByUID(user, namespace, "cameras").getStatus());
        assertEquals(403, resource.getAllComponents(mock(Request.class), user, namespace, null).getStatus());
        assertEquals(401, resource.getAllComponents(mock(Request.class), anonymous, namespace, null).getStatus());
        verify(factory, never()).getRegistry(anyString());

        assertEquals(200, resource.getComponentByUID(admin, namespace, "cameras").getStatus());
        assertEquals(200, resource.getAllComponents(mock(Request.class), admin, namespace, null).getStatus());
    }

    @ParameterizedTest
    @ValueSource(strings = { "ui:page", "ui:widget", "habpanel:panelconfig" })
    public void otherComponentsStayOpenToUsers(String namespace) {
        assertEquals(200, resource.getComponentByUID(user, namespace, "cameras").getStatus());
        assertEquals(200, resource.getAllComponents(mock(Request.class), anonymous, namespace, null).getStatus());
    }

    @Test
    public void customRolesOnlyGetTheirPages() throws Exception {
        enablePermissionsForPage("kids");

        assertEquals(200, resource.getComponentByUID(user, "ui:page", "kids").getStatus());
        assertEquals(404, resource.getComponentByUID(user, "ui:page", "cameras").getStatus());
        for (Boolean summary : new Boolean[] { true, false }) {
            String pages = read(resource.getAllComponents(mock(Request.class), user, "ui:page", summary));
            assertTrue(pages.contains("kids"));
            assertFalse(pages.contains("cameras"));
        }
    }

    @Test
    public void listsAreNotCachedWithPermissions() {
        enablePermissionsForPage("kids");
        Request request = mock(Request.class);

        Response response = resource.getAllComponents(request, user, "ui:page", null);

        assertNull(response.getLastModified());
        assertTrue(((CacheControl) response.getMetadata().getFirst("Cache-Control")).isNoStore());
        verifyNoInteractions(request);
    }

    @ParameterizedTest
    @ValueSource(strings = { "ui_page", "UI:page", "habpanel:panelconfig" })
    public void customRolesDoNotReachOtherNamespaces(String namespace) {
        enablePermissionsForPage("kids");

        assertEquals(403, resource.getComponentByUID(user, namespace, "cameras").getStatus());
        assertEquals(403, resource.getAllComponents(mock(Request.class), user, namespace, true).getStatus());
        assertEquals(401, resource.getComponentByUID(anonymous, namespace, "cameras").getStatus());
        verify(factory, never()).getRegistry(anyString());
        assertEquals(200, resource.getComponentByUID(user, "ui:widget", "cameras").getStatus());
    }

    @SuppressWarnings("unchecked")
    private void enablePermissionsForPage(String uid) {
        when(authorizationService.isEnabled()).thenReturn(true);
        when(authorizationService.hasPermission(any(), eq(ResourceType.PAGE), anyString(), eq(PageAction.READ)))
                .thenAnswer(i -> uid.equals(i.getArgument(2)));
        when(authorizationService.filterAuthorized(any(), any(), eq(ResourceType.PAGE), eq(PageAction.READ), any()))
                .thenAnswer(i -> i.<Collection<RootUIComponent>> getArgument(1).stream()
                        .filter(c -> uid.equals(i.<Function<RootUIComponent, String>> getArgument(4).apply(c)))
                        .toList());
    }

    private static String read(Response response) throws IOException {
        return new String(((InputStream) response.getEntity()).readAllBytes(), StandardCharsets.UTF_8);
    }
}
