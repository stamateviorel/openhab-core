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
package org.openhab.core.io.rest.energy.internal;

import java.util.List;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.auth.Role;
import org.openhab.core.energy.DeclarationProblem;
import org.openhab.core.energy.EnergyParticipantRegistry;
import org.openhab.core.io.rest.RESTConstants;
import org.openhab.core.io.rest.RESTResource;
import org.openhab.core.items.Item;
import org.openhab.core.items.ItemRegistry;
import org.openhab.core.types.State;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;
import org.osgi.service.jakartars.whiteboard.JakartarsWhiteboardConstants;
import org.osgi.service.jakartars.whiteboard.propertytypes.JSONRequired;
import org.osgi.service.jakartars.whiteboard.propertytypes.JakartarsApplicationSelect;
import org.osgi.service.jakartars.whiteboard.propertytypes.JakartarsName;
import org.osgi.service.jakartars.whiteboard.propertytypes.JakartarsResource;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.security.RolesAllowed;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

/**
 * This class acts as a REST resource for energy management. It only reads.
 *
 * @author Stamate Viorel - Initial contribution
 */
@Component
@JakartarsResource
@JakartarsName(EnergyResource.PATH_ENERGY)
@JakartarsApplicationSelect("(" + JakartarsWhiteboardConstants.JAKARTA_RS_NAME + "=" + RESTConstants.JAX_RS_NAME + ")")
@JSONRequired
@Path(EnergyResource.PATH_ENERGY)
@RolesAllowed({ Role.USER, Role.ADMIN })
@Tag(name = EnergyResource.PATH_ENERGY)
@NonNullByDefault
public class EnergyResource implements RESTResource {

    /** The URI path to this resource */
    public static final String PATH_ENERGY = "energy";

    private final EnergyParticipantRegistry registry;
    private final ItemRegistry itemRegistry;

    @Activate
    public EnergyResource( //
            final @Reference EnergyParticipantRegistry registry, //
            final @Reference ItemRegistry itemRegistry) {
        this.registry = registry;
        this.itemRegistry = itemRegistry;
    }

    @GET
    @Path("/participants")
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(operationId = "getEnergyParticipants", summary = "Get the declared energy participants.", responses = {
            @ApiResponse(responseCode = "200", description = "OK", content = @Content(schema = @Schema(implementation = EnergyParticipantsDTO.class))) })
    public Response getParticipants() {
        List<EnergyParticipantDTO> participants = registry.getParticipants().stream().map(EnergyParticipantDTO::of)
                .toList();
        List<BlockedParticipantDTO> blocked = registry.getProblems().stream().filter(DeclarationProblem::refused)
                .map(BlockedParticipantDTO::of).toList();
        return Response.ok(new EnergyParticipantsDTO(participants, blocked)).build();
    }

    @GET
    @Path("/flows")
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(operationId = "getEnergyFlows", summary = "Get the present power of the site and of every energy participant, in watts.", responses = {
            @ApiResponse(responseCode = "200", description = "OK", content = @Content(schema = @Schema(implementation = EnergyFlowsDTO.class))) })
    public Response getFlows() {
        boolean refused = registry.getProblems().stream().anyMatch(DeclarationProblem::refused);
        return Response.ok(new EnergyFlowCalculator(this::stateOf).compute(registry.getParticipants(), refused))
                .build();
    }

    private @Nullable State stateOf(String itemName) {
        Item item = itemRegistry.get(itemName);
        return item == null ? null : item.getState();
    }
}
