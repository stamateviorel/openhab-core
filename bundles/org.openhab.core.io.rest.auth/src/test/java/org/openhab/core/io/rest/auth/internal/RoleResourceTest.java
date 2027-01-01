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

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Set;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.openhab.core.auth.ByIdSelector;
import org.openhab.core.auth.GenericUser;
import org.openhab.core.auth.ItemAction;
import org.openhab.core.auth.Permission;
import org.openhab.core.auth.ResourceType;
import org.openhab.core.auth.RoleDefinition;
import org.openhab.core.auth.RoleRegistry;
import org.openhab.core.auth.UserRegistry;

import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.StreamingOutput;

/**
 * Tests for {@link RoleResource}.
 *
 * @author Stamate Viorel - Initial contribution
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@NonNullByDefault
public class RoleResourceTest {

    private static final Permission LAMP = new Permission(ResourceType.ITEM, new ByIdSelector("Lamp"),
            ItemAction.COMMAND);

    private @Mock @NonNullByDefault({}) RoleRegistry roleRegistry;
    private @Mock @NonNullByDefault({}) UserRegistry userRegistry;
    private @Captor @NonNullByDefault({}) ArgumentCaptor<RoleDefinition> role;

    private @NonNullByDefault({}) RoleResource resource;

    @BeforeEach
    public void setUp() {
        RoleDefinition kid = new RoleDefinition("kid", "Children", Set.of(LAMP), false);
        RoleDefinition admin = new RoleDefinition("administrator", "", Set.of(), true);
        when(roleRegistry.get("kid")).thenReturn(kid);
        when(roleRegistry.get("administrator")).thenReturn(admin);
        when(roleRegistry.isEditable(kid)).thenReturn(true);
        when(roleRegistry.isDefault(admin)).thenReturn(true);
        resource = new RoleResource(roleRegistry, userRegistry);
    }

    @Test
    public void roleIsReturnedWithItsPermissions() throws IOException {
        String json = json(resource.getRole("kid"));

        assertThat(json, containsString("\"selector\":\"id:Lamp\""));
        assertThat(json, containsString("\"editable\":true"));
        assertThat(json(resource.getRole("administrator")), containsString("\"editable\":false"));
        assertThat(resource.getRole("unknown").getStatus(), is(404));
    }

    @Test
    public void roleIsCreated() {
        assertThat(put("guest", permission("ITEM", "id:Lamp", "command")), is(201));

        verify(roleRegistry).add(role.capture());
        assertThat(role.getValue().getName(), is("guest"));
        assertThat(role.getValue().getPermissions(), is(Set.of(LAMP)));
        assertThat(role.getValue().isBuiltIn(), is(false));
    }

    @Test
    public void permissionsAreReplaced() {
        assertThat(put("kid", permission("PAGE", "*", "READ")), is(200));

        verify(roleRegistry).update(role.capture());
        assertThat(role.getValue().getPermissions(), hasSize(1));
        assertThat(role.getValue().getPermissions(), not(hasItem(LAMP)));
    }

    @Test
    public void builtInRolesCannotBeChangedOrDeleted() {
        assertThat(put("administrator"), is(405));
        assertThat(resource.deleteRole("administrator").getStatus(), is(405));
        verifyNothingWritten();
    }

    @Test
    public void invalidRolesAreRefused() {
        assertThat(put("a/b"), is(400));
        assertThat(put("kid", permission("ITEM", "id:", "READ")), is(400));
        assertThat(put("kid", permission("ITEM", "nonsense", "READ")), is(400));
        assertThat(put("kid", permission("ITEM", "*", "FLY")), is(400));
        assertThat(put("kid", permission("PAGE", "*", "COMMAND")), is(400));
        assertThat(put("kid", permission("PAGE", "group:gKids", "READ")), is(400));
        assertThat(put("kid", permission("THING", "*", "READ")), is(400));
        assertThat(put("kid", permission(null, "*", "READ")), is(400));
        assertThat(put("kid", (PermissionDTO) null), is(400));
        assertThat(resource.putRole("kid", null).getStatus(), is(400));
        assertThat(resource.putRole("kid", new RoleDTO()).getStatus(), is(400));

        RoleDTO otherName = new RoleDTO();
        otherName.name = "parent";
        otherName.permissions = List.of();
        assertThat(resource.putRole("kid", otherName).getStatus(), is(400));
        verifyNothingWritten();
    }

    @Test
    public void onlyUnusedRolesAreDeleted() {
        when(userRegistry.getAll()).thenReturn(List.of(new GenericUser("kim", Set.of("kid"))));
        assertThat(resource.deleteRole("kid").getStatus(), is(409));
        verifyNothingWritten();

        when(userRegistry.getAll()).thenReturn(List.of(new GenericUser("anna", Set.of("user"))));
        assertThat(resource.deleteRole("kid").getStatus(), is(200));
        verify(roleRegistry).remove("kid");

        assertThat(resource.deleteRole("unknown").getStatus(), is(404));
    }

    private static String json(Response response) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ((StreamingOutput) response.getEntity()).write(out);
        return out.toString(StandardCharsets.UTF_8);
    }

    private int put(String name, @Nullable PermissionDTO... permissions) {
        RoleDTO dto = new RoleDTO();
        dto.permissions = Arrays.asList(permissions);
        return resource.putRole(name, dto).getStatus();
    }

    private void verifyNothingWritten() {
        verify(roleRegistry, never()).add(any());
        verify(roleRegistry, never()).update(any());
        verify(roleRegistry, never()).remove(any());
    }

    private static PermissionDTO permission(@Nullable String resourceType, String selector, String action) {
        PermissionDTO dto = new PermissionDTO();
        dto.resourceType = resourceType;
        dto.selector = selector;
        dto.action = action;
        return dto;
    }
}
