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

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.auth.Authentication;
import org.openhab.core.auth.AuthorizationService;
import org.openhab.core.auth.ItemAction;
import org.openhab.core.auth.ResourceType;
import org.openhab.core.auth.SitemapAction;
import org.openhab.core.sitemap.Widget;

/**
 * Checks who may see a widget of a sitemap. The permission for a sitemap only covers its layout, so widgets also need
 * the permission for the item and the nested sitemap they show.
 * <p>
 * Items that are only used in the rules of a widget, for example for its color or visibility, are not checked. Whoever
 * writes the sitemap decides what these rules tell about them.
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public final class WidgetAuthorization {

    private WidgetAuthorization() {
    }

    /**
     * Checks whether the caller may see a widget. The widgets it is nested in count too, because a widget can also be
     * requested by its id, without opening the pages above it.
     */
    public static boolean isReadable(Widget widget, Authentication authentication, ItemUIRegistry itemUIRegistry,
            AuthorizationService authorizationService) {
        Object current = widget;
        while (current instanceof Widget w) {
            if ((w.getItem() instanceof String itemName && !authorizationService.hasPermission(authentication,
                    ResourceType.ITEM, itemName, ItemAction.READ))
                    || (itemUIRegistry.getNestedSitemapName(w) instanceof String sitemapName && !authorizationService
                            .hasPermission(authentication, ResourceType.SITEMAP, sitemapName, SitemapAction.READ))) {
                return false;
            }
            current = itemUIRegistry.getParent(w);
        }
        return true;
    }
}
