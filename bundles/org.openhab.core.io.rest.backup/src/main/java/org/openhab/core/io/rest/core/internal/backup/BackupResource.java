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
package org.openhab.core.io.rest.core.internal.backup;

import java.io.IOException;
import java.nio.file.FileStore;
import java.nio.file.Files;
import java.util.Optional;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.auth.Role;
import org.openhab.core.io.rest.JSONResponse;
import org.openhab.core.io.rest.RESTConstants;
import org.openhab.core.io.rest.RESTResource;
import org.openhab.core.io.rest.core.internal.backup.BackupService.Job;
import org.openhab.core.io.rest.core.internal.backup.BackupsDTO.BackupDTO;
import org.openhab.core.io.rest.core.internal.backup.BackupsDTO.BackupJobDTO;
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
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.security.RolesAllowed;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.Response.Status;
import jakarta.ws.rs.core.StreamingOutput;

/**
 * This class acts as a REST resource for backups of the configuration and user data.
 *
 * @author Stamate Viorel - Initial contribution
 */
@Component
@JakartarsResource
@JakartarsName(BackupResource.PATH_BACKUPS)
@JakartarsApplicationSelect("(" + JakartarsWhiteboardConstants.JAKARTA_RS_NAME + "=" + RESTConstants.JAX_RS_NAME + ")")
@JSONRequired
@Path(BackupResource.PATH_BACKUPS)
@RolesAllowed({ Role.ADMIN })
@SecurityRequirement(name = "oauth2", scopes = { "admin" })
@Tag(name = BackupResource.PATH_BACKUPS)
@NonNullByDefault
public class BackupResource implements RESTResource {

    /** The URI path to this resource */
    public static final String PATH_BACKUPS = "backups";

    private static final String MEDIA_TYPE_ZIP = "application/zip";

    private final Logger logger = LoggerFactory.getLogger(BackupResource.class);

    private final BackupService backupService;

    @Activate
    public BackupResource(@Reference BackupService backupService) {
        this.backupService = backupService;
    }

    @GET
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(operationId = "getBackups", summary = "Gets the available backups and the state of the last backup job.", responses = {
            @ApiResponse(responseCode = "200", description = "OK", content = @Content(schema = @Schema(implementation = BackupsDTO.class))) })
    public Response getBackups() throws IOException {
        BackupsDTO dto = new BackupsDTO();
        // The job is read first, so that a backup reported as completed is always in the list.
        dto.job = map(backupService.getJob());
        java.nio.file.Path folder = backupService.getBackupsFolder();
        dto.nextAutomaticBackup = backupService.getNextAutomaticBackup();
        dto.folder = folder.toString();
        try {
            FileStore fileStore = Files.getFileStore(folder);
            dto.totalSpace = fileStore.getTotalSpace();
            dto.usableSpace = fileStore.getUsableSpace();
        } catch (IOException e) {
            logger.debug("Cannot determine the disk space of '{}': {}", folder, e.toString());
        }
        dto.backups = backupService.getBackups().stream().map(BackupResource::map).toList();
        return JSONResponse.createResponse(Status.OK, dto, null);
    }

    @POST
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(operationId = "createBackup", summary = "Starts creating a backup of the configuration and user data.", responses = {
            @ApiResponse(responseCode = "202", description = "Accepted, the backup is created in the background."),
            @ApiResponse(responseCode = "409", description = "A backup is already being created.") })
    public Response createBackup() {
        if (!backupService.start(false)) {
            return JSONResponse.createErrorResponse(Status.CONFLICT, "A backup is already being created");
        }
        return JSONResponse.createResponse(Status.ACCEPTED, null, null);
    }

    @GET
    @Path("/{name}")
    @Produces(MEDIA_TYPE_ZIP)
    @Operation(operationId = "downloadBackup", summary = "Downloads a backup.", responses = {
            @ApiResponse(responseCode = "200", description = "OK", content = @Content(mediaType = MEDIA_TYPE_ZIP, schema = @Schema(type = "string", format = "binary"))),
            @ApiResponse(responseCode = "404", description = "Backup not found") })
    public Response downloadBackup(@PathParam("name") @Parameter(description = "backup name") String name)
            throws IOException {
        Optional<java.nio.file.Path> file = backupService.getBackupFile(name);
        if (file.isEmpty()) {
            return backupNotFound(name);
        }
        StreamingOutput output = target -> Files.copy(file.get(), target);
        return Response.ok(output, MEDIA_TYPE_ZIP).header(HttpHeaders.CONTENT_LENGTH, Files.size(file.get()))
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + name + "\"")
                .header(HttpHeaders.CACHE_CONTROL, "no-store").build();
    }

    @DELETE
    @Path("/{name}")
    @Operation(operationId = "deleteBackup", summary = "Deletes a backup.", responses = {
            @ApiResponse(responseCode = "200", description = "OK"),
            @ApiResponse(responseCode = "404", description = "Backup not found") })
    public Response deleteBackup(@PathParam("name") @Parameter(description = "backup name") String name)
            throws IOException {
        Optional<java.nio.file.Path> file = backupService.getBackupFile(name);
        if (file.isEmpty() || !Files.deleteIfExists(file.get())) {
            return backupNotFound(name);
        }
        return Response.ok(null, MediaType.TEXT_PLAIN).build();
    }

    private static Response backupNotFound(String name) {
        return JSONResponse.createErrorResponse(Status.NOT_FOUND, "Backup '" + name + "' does not exist");
    }

    private static BackupDTO map(BackupService.Backup backup) {
        BackupDTO dto = new BackupDTO();
        dto.name = backup.name();
        dto.created = backup.created();
        dto.size = backup.size();
        dto.version = backup.version();
        dto.automatic = backup.automatic();
        return dto;
    }

    private static @Nullable BackupJobDTO map(@Nullable Job job) {
        if (job == null) {
            return null;
        }
        BackupJobDTO dto = new BackupJobDTO();
        dto.state = job.state();
        dto.name = job.name();
        dto.error = job.error();
        dto.skippedFiles = job.skippedFiles();
        return dto;
    }
}
