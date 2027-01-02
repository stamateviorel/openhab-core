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
package org.openhab.core.io.rest.auth.internal;

import java.util.Arrays;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.auth.Actions;
import org.openhab.core.auth.Permission;
import org.openhab.core.auth.ResourceType;
import org.openhab.core.auth.SelectorParser;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * A DTO representing a {@link Permission}.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
@Schema(name = "Permission")
public class PermissionDTO {
    @Schema(requiredMode = Schema.RequiredMode.REQUIRED, allowableValues = { "ITEM", "PAGE", "SITEMAP" })
    public @Nullable String resourceType;
    @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "* for all, id:<name>, and for items also group:<name>, tag:<name> or location:<name>")
    public @Nullable String selector;
    @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "ITEM: READ, COMMAND or EDIT; PAGE: READ, EDIT or MANAGE; SITEMAP: READ", example = "READ")
    public @Nullable String action;

    public PermissionDTO() {
    }

    public PermissionDTO(Permission permission) {
        this.resourceType = permission.resourceType().name();
        this.selector = permission.selector().expression();
        this.action = permission.action().name();
    }

    /**
     * Converts this DTO to a permission.
     *
     * @return the permission
     * @throws IllegalArgumentException if a field is missing or invalid
     */
    public Permission toPermission() {
        String resourceType = this.resourceType;
        String selector = this.selector;
        String action = this.action;
        if (resourceType == null || selector == null || action == null) {
            throw new IllegalArgumentException("A permission needs a resourceType, a selector and an action");
        }
        ResourceType type = Arrays.stream(ResourceType.values()).filter(t -> t.name().equalsIgnoreCase(resourceType))
                .findFirst().orElseThrow(() -> new IllegalArgumentException("Unknown resource type '" + resourceType
                        + "'. Valid resource types: " + Arrays.toString(ResourceType.values())));
        return new Permission(type, SelectorParser.parse(selector), Actions.parse(type, action));
    }
}
