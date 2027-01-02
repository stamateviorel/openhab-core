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
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.auth.Permission;
import org.openhab.core.auth.Role;
import org.openhab.core.auth.RoleDefinition;
import org.openhab.core.auth.RoleRegistry;
import org.openhab.core.auth.User;
import org.openhab.core.auth.UserRegistry;
import org.openhab.core.io.rest.JSONResponse;
import org.openhab.core.io.rest.RESTConstants;
import org.openhab.core.io.rest.RESTResource;
import org.openhab.core.io.rest.Stream2JSONInputStream;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;
import org.osgi.service.jakartars.whiteboard.JakartarsWhiteboardConstants;
import org.osgi.service.jakartars.whiteboard.propertytypes.JSONRequired;
import org.osgi.service.jakartars.whiteboard.propertytypes.JakartarsApplicationSelect;
import org.osgi.service.jakartars.whiteboard.propertytypes.JakartarsName;
import org.osgi.service.jakartars.whiteboard.propertytypes.JakartarsResource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.security.RolesAllowed;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.Response.Status;

/**
 * This resource lets administrators manage roles and their permissions.
 *
 * @author Stamate Viorel - Initial contribution
 */
@Component(service = { RESTResource.class, RoleResource.class })
@JakartarsResource
@JakartarsName(RoleResource.PATH_ROLES)
@JakartarsApplicationSelect("(" + JakartarsWhiteboardConstants.JAKARTA_RS_NAME + "=" + RESTConstants.JAX_RS_NAME + ")")
@JSONRequired
@Path(RoleResource.PATH_ROLES)
@RolesAllowed({ Role.ADMIN })
@SecurityRequirement(name = "oauth2", scopes = { "admin" })
@Tag(name = TokenResource.PATH_AUTH)
@NonNullByDefault
public class RoleResource implements RESTResource {

    /** The URI path to this resource */
    public static final String PATH_ROLES = "auth/roles";

    private static final Pattern VALID_NAME = Pattern.compile("[A-Za-z0-9_-]{1,64}");

    private final Logger logger = LoggerFactory.getLogger(RoleResource.class);

    private final RoleRegistry roleRegistry;
    private final UserRegistry userRegistry;

    @Activate
    public RoleResource(final @Reference RoleRegistry roleRegistry, final @Reference UserRegistry userRegistry) {
        this.roleRegistry = roleRegistry;
        this.userRegistry = userRegistry;
    }

    /**
     * Returns all roles, the built-in ones and the custom ones, sorted by name.
     *
     * @return a {@link Response} containing a JSON array of {@link RoleDTO} objects
     */
    @GET
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(operationId = "getRoles", summary = "Get all roles.", responses = {
            @ApiResponse(responseCode = "200", description = "OK", content = @Content(array = @ArraySchema(schema = @Schema(implementation = RoleDTO.class)))) })
    public Response getRoles() {
        Stream<RoleDTO> roles = roleRegistry.getAll().stream().sorted(Comparator.comparing(RoleDefinition::getName))
                .map(this::toDTO);
        return Response.ok(new Stream2JSONInputStream(roles)).build();
    }

    /**
     * Returns a single role.
     *
     * @param name the name of the role
     * @return a {@link Response} containing the {@link RoleDTO}, or 404 if there is no such role
     */
    @GET
    @Path("/{name}")
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(operationId = "getRoleByName", summary = "Get a role.", responses = {
            @ApiResponse(responseCode = "200", description = "OK", content = @Content(schema = @Schema(implementation = RoleDTO.class))),
            @ApiResponse(responseCode = "404", description = "Role not found") })
    public Response getRole(@PathParam("name") String name) {
        RoleDefinition role = roleRegistry.get(name);
        return role == null ? notFound(name) : JSONResponse.createResponse(Status.OK, toDTO(role), null);
    }

    /**
     * Creates a custom role.
     *
     * @param data the name, the description and the permissions of the role
     * @return a {@link Response} containing the created {@link RoleDTO}, or an error response
     */
    @POST
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(operationId = "createRole", summary = "Create a role.", responses = {
            @ApiResponse(responseCode = "201", description = "Role created", content = @Content(schema = @Schema(implementation = RoleDTO.class))),
            @ApiResponse(responseCode = "400", description = "Invalid name or permissions"),
            @ApiResponse(responseCode = "409", description = "Role already exists") })
    public Response createRole(@Nullable RoleDTO data) {
        String name = data == null ? null : data.name;
        if (data == null || name == null || !VALID_NAME.matcher(name).matches()) {
            return badRequest("A name of at most 64 letters, digits, '_' and '-' is required.");
        }
        RoleDefinition role;
        try {
            role = toRole(name, data);
        } catch (IllegalArgumentException e) {
            return badRequest(Objects.requireNonNullElse(e.getMessage(), "Invalid permissions."));
        }
        try {
            roleRegistry.add(role);
        } catch (IllegalArgumentException e) {
            return JSONResponse.createErrorResponse(Status.CONFLICT, "A role with name '" + name + "' already exists.");
        }
        logger.info("Created role '{}'", name);
        return JSONResponse.createResponse(Status.CREATED, toDTO(role), null);
    }

    /**
     * Replaces the description and all permissions of a custom role. They apply at once to all users with this role.
     *
     * @param name the name of the role, which cannot be changed
     * @param data the new description and permissions
     * @return a {@link Response} containing the updated {@link RoleDTO}, or an error response
     */
    @PUT
    @Path("/{name}")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(operationId = "updateRole", summary = "Replace the description and the permissions of a role.", responses = {
            @ApiResponse(responseCode = "200", description = "OK", content = @Content(schema = @Schema(implementation = RoleDTO.class))),
            @ApiResponse(responseCode = "400", description = "Invalid permissions, or another name than in the path"),
            @ApiResponse(responseCode = "404", description = "Role not found"),
            @ApiResponse(responseCode = "405", description = "Role is not editable") })
    public Response updateRole(@PathParam("name") String name, @Nullable RoleDTO data) {
        if (data == null || (data.name != null && !name.equals(data.name))) {
            return badRequest("A role with the same name as in the path is required.");
        }
        RoleDefinition role;
        try {
            role = toRole(name, data);
        } catch (IllegalArgumentException e) {
            return badRequest(Objects.requireNonNullElse(e.getMessage(), "Invalid permissions."));
        }

        RoleDefinition existing = roleRegistry.get(name);
        if (existing == null) {
            return notFound(name);
        }
        if (!roleRegistry.isEditable(existing)) {
            return notEditable(name);
        }
        if (roleRegistry.update(role) == null) {
            // the role was deleted in the meantime
            return notFound(name);
        }
        logger.info("Updated role '{}'", name);
        return JSONResponse.createResponse(Status.OK, toDTO(role), null);
    }

    /**
     * Deletes a custom role. This is refused while users have the role, as they would otherwise silently get the
     * permissions of a later role with the same name.
     *
     * @param name the name of the role
     * @return a {@link Response} with status 200 on success, or an error response
     */
    @DELETE
    @Path("/{name}")
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(operationId = "deleteRole", summary = "Delete a role that no user has.", responses = {
            @ApiResponse(responseCode = "200", description = "OK"),
            @ApiResponse(responseCode = "404", description = "Role not found"),
            @ApiResponse(responseCode = "405", description = "Role is not editable"),
            @ApiResponse(responseCode = "409", description = "Role is assigned to users") })
    public Response deleteRole(@PathParam("name") String name) {
        RoleDefinition role = roleRegistry.get(name);
        if (role == null) {
            return notFound(name);
        }
        if (!roleRegistry.isEditable(role)) {
            return notEditable(name);
        }
        synchronized (UserResource.ROLE_ASSIGNMENT_LOCK) {
            List<String> users = userRegistry.getAll().stream()
                    .filter(user -> UserResource.rolesOf(user).contains(name)).map(User::getName).sorted().toList();
            if (!users.isEmpty()) {
                return JSONResponse.createErrorResponse(Status.CONFLICT,
                        "Role '" + name + "' is assigned to: " + String.join(", ", users));
            }
            if (roleRegistry.remove(name) == null) {
                // the role was deleted in the meantime
                return notFound(name);
            }
        }
        logger.info("Deleted role '{}'", name);
        return Response.ok().build();
    }

    private static RoleDefinition toRole(String name, RoleDTO data) {
        List<@Nullable PermissionDTO> permissionDTOs = data.permissions;
        if (permissionDTOs == null) {
            // not the same as an empty list, so that forgetting them does not silently take away all permissions
            throw new IllegalArgumentException("The permissions are required.");
        }
        Set<Permission> permissions = new HashSet<>();
        for (PermissionDTO permission : permissionDTOs) {
            if (permission == null) {
                throw new IllegalArgumentException("A permission is empty.");
            }
            permissions.add(permission.toPermission());
        }
        return new RoleDefinition(name, Objects.requireNonNullElse(data.description, ""), permissions, false);
    }

    private RoleDTO toDTO(RoleDefinition role) {
        return new RoleDTO(role, roleRegistry.isEditable(role));
    }

    private static Response badRequest(String message) {
        return JSONResponse.createErrorResponse(Status.BAD_REQUEST, message);
    }

    private static Response notFound(String name) {
        return JSONResponse.createErrorResponse(Status.NOT_FOUND, "Role not found: " + name);
    }

    private static Response notEditable(String name) {
        return JSONResponse.createErrorResponse(Status.METHOD_NOT_ALLOWED, "Role '" + name + "' is not editable.");
    }
}
