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

import java.util.Comparator;
import java.util.List;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.auth.RoleDefinition;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * A DTO representing a {@link RoleDefinition}.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
@Schema(name = "Role")
public class RoleDTO {
    @Schema(description = "Required to create a role. Letters, digits, '_' and '-' only. Cannot be changed.", example = "kids")
    public @Nullable String name;
    public @Nullable String description;
    @Schema(requiredMode = Schema.RequiredMode.REQUIRED)
    public @Nullable List<@Nullable PermissionDTO> permissions;
    @Schema(accessMode = Schema.AccessMode.READ_ONLY)
    public boolean editable;

    public RoleDTO() {
    }

    public RoleDTO(RoleDefinition role, boolean editable) {
        this.name = role.getName();
        this.description = role.getDescription();
        this.permissions = role.getPermissions().stream()
                .sorted(Comparator
                        .comparing(p -> p.resourceType() + " " + p.selector().expression() + " " + p.action()))
                .<@Nullable PermissionDTO> map(PermissionDTO::new).toList();
        this.editable = editable;
    }
}
