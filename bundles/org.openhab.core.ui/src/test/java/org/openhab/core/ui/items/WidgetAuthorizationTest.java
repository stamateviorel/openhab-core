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
package org.openhab.core.ui.items;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openhab.core.auth.Authentication;
import org.openhab.core.auth.AuthorizationService;
import org.openhab.core.auth.ItemAction;
import org.openhab.core.auth.ResourceType;
import org.openhab.core.auth.SitemapAction;
import org.openhab.core.sitemap.Frame;
import org.openhab.core.sitemap.Image;
import org.openhab.core.sitemap.Text;

/**
 * Tests for {@link WidgetAuthorization}.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class WidgetAuthorizationTest {

    private final ItemUIRegistry itemUIRegistry = mock(ItemUIRegistry.class);
    private final AuthorizationService authorizationService = mock(AuthorizationService.class);
    private final Text page = mock(Text.class);
    private final Frame frame = mock(Frame.class);
    private final Image image = mock(Image.class);

    @BeforeEach
    public void setUp() {
        when(authorizationService.hasPermission(any(), any(), anyString(), any())).thenReturn(true);
        when(itemUIRegistry.getParent(image)).thenReturn(frame);
        when(itemUIRegistry.getParent(frame)).thenReturn(page);
    }

    @Test
    public void widgetWithoutItemIsReadable() {
        assertTrue(isReadable());
    }

    @Test
    public void itemsOfTheWidgetAndItsParentsCount() {
        when(authorizationService.hasPermission(any(), eq(ResourceType.ITEM), eq("Secret"), eq(ItemAction.READ)))
                .thenReturn(false);
        when(page.getItem()).thenReturn("Secret");
        assertFalse(isReadable());

        when(page.getItem()).thenReturn("Lamp");
        assertTrue(isReadable());

        when(image.getItem()).thenReturn("Secret");
        assertFalse(isReadable());
    }

    @Test
    public void nestedSitemapNeedsItsOwnPermission() {
        when(itemUIRegistry.getNestedSitemapName(page)).thenReturn("parents");
        assertTrue(isReadable());

        when(authorizationService.hasPermission(any(), eq(ResourceType.SITEMAP), eq("parents"), eq(SitemapAction.READ)))
                .thenReturn(false);
        assertFalse(isReadable());
    }

    private boolean isReadable() {
        return WidgetAuthorization.isReadable(image, new Authentication("alice", "kid"), itemUIRegistry,
                authorizationService);
    }
}
