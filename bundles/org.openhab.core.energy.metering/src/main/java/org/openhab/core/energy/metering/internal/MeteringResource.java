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
package org.openhab.core.energy.metering.internal;

import java.time.DateTimeException;
import java.time.Instant;
import java.time.ZonedDateTime;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.auth.Role;
import org.openhab.core.energy.metering.MeterUsageService;
import org.openhab.core.energy.metering.MeteringUnavailableException;
import org.openhab.core.energy.metering.dto.MeterHistoryDTO;
import org.openhab.core.energy.metering.dto.MeterOverviewDTO;
import org.openhab.core.io.rest.JSONResponse;
import org.openhab.core.io.rest.RESTConstants;
import org.openhab.core.io.rest.RESTResource;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;
import org.osgi.service.jakartars.whiteboard.JakartarsWhiteboardConstants;
import org.osgi.service.jakartars.whiteboard.propertytypes.JSONRequired;
import org.osgi.service.jakartars.whiteboard.propertytypes.JakartarsApplicationSelect;
import org.osgi.service.jakartars.whiteboard.propertytypes.JakartarsName;
import org.osgi.service.jakartars.whiteboard.propertytypes.JakartarsResource;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.security.RolesAllowed;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.Response.Status;

/**
 * This class acts as a REST resource for the meters of gas, water and other commodities.
 *
 * @author Stamate Viorel - Initial contribution
 */
@Component
@JakartarsResource
@JakartarsName(MeteringResource.PATH_METERING)
@JakartarsApplicationSelect("(" + JakartarsWhiteboardConstants.JAKARTA_RS_NAME + "=" + RESTConstants.JAX_RS_NAME + ")")
@JSONRequired
@Path(MeteringResource.PATH_METERING)
@RolesAllowed({ Role.USER, Role.ADMIN })
@Tag(name = MeteringResource.PATH_METERING)
@NonNullByDefault
public class MeteringResource implements RESTResource {

    /** The URI path to this resource */
    public static final String PATH_METERING = "metering";

    private final MeterUsageService usageService;

    /** Creates the resource as OSGi activates it. */
    @Activate
    public MeteringResource(final @Reference MeterUsageService usageService) {
        this.usageService = usageService;
    }

    @GET
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(operationId = "getMeteringOverview", summary = "Get every meter with its use and cost today, this month and this year.", responses = {
            @ApiResponse(responseCode = "200", description = "OK", content = @Content(schema = @Schema(implementation = MeterOverviewDTO.class))),
            @ApiResponse(responseCode = "503", description = "There is no queryable persistence service") })
    public Response getOverview(
            @QueryParam("serviceId") @Parameter(description = "the persistence service to read, by default the default one") @Nullable String serviceId) {
        try {
            return Response.ok(usageService.getOverview(serviceId)).build();
        } catch (MeteringUnavailableException e) {
            return JSONResponse.createErrorResponse(Status.SERVICE_UNAVAILABLE, String.valueOf(e.getMessage()));
        }
    }

    @GET
    @Path("/history")
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(operationId = "getMeteringHistory", summary = "Get the use and the cost of every meter per hour, day or month.", responses = {
            @ApiResponse(responseCode = "200", description = "OK", content = @Content(schema = @Schema(implementation = MeterHistoryDTO.class))),
            @ApiResponse(responseCode = "400", description = "A parameter is missing or invalid, or the range is too long"),
            @ApiResponse(responseCode = "503", description = "There is no queryable persistence service") })
    public Response getHistory(
            @QueryParam("from") @Parameter(description = "start of the range, ISO-8601 with an offset") @Nullable String from,
            @QueryParam("to") @Parameter(description = "end of the range, ISO-8601 with an offset") @Nullable String to,
            @QueryParam("interval") @Parameter(description = "hour, day or month; by default hour up to 2 days, day up to 62 days, else month") @Nullable String interval,
            @QueryParam("serviceId") @Parameter(description = "the persistence service to read, by default the default one") @Nullable String serviceId) {
        Instant start = parseInstant(from);
        Instant end = parseInstant(to);
        if (start == null || end == null) {
            return JSONResponse.createErrorResponse(Status.BAD_REQUEST,
                    "'from' and 'to' are required and must be ISO-8601 date-times with an offset");
        }
        try {
            return Response.ok(usageService.getHistory(start, end, interval, serviceId)).build();
        } catch (MeteringUnavailableException e) {
            return JSONResponse.createErrorResponse(Status.SERVICE_UNAVAILABLE, String.valueOf(e.getMessage()));
        } catch (IllegalArgumentException | DateTimeException e) {
            return JSONResponse.createErrorResponse(Status.BAD_REQUEST, String.valueOf(e.getMessage()));
        }
    }

    private static @Nullable Instant parseInstant(@Nullable String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        try {
            return ZonedDateTime.parse(text.trim()).toInstant();
        } catch (DateTimeException e) {
            return null;
        }
    }
}
