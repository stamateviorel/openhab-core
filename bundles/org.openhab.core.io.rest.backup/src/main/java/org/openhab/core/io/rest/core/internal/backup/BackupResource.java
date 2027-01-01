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
import java.io.InputStream;
import java.nio.file.FileStore;
import java.nio.file.Files;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.util.Base64;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.auth.Role;
import org.openhab.core.backup.BackupDestination;
import org.openhab.core.io.rest.JSONResponse;
import org.openhab.core.io.rest.RESTConstants;
import org.openhab.core.io.rest.RESTResource;
import org.openhab.core.io.rest.core.internal.backup.BackupService.Job;
import org.openhab.core.io.rest.core.internal.backup.BackupsDTO.BackupDTO;
import org.openhab.core.io.rest.core.internal.backup.BackupsDTO.BackupDestinationAuthorizationDTO;
import org.openhab.core.io.rest.core.internal.backup.BackupsDTO.BackupDestinationDTO;
import org.openhab.core.io.rest.core.internal.backup.BackupsDTO.BackupDownloadDTO;
import org.openhab.core.io.rest.core.internal.backup.BackupsDTO.BackupJobDTO;
import org.openhab.core.io.rest.core.internal.backup.BackupsDTO.BackupRestoreDTO;
import org.openhab.core.io.rest.core.internal.backup.RestorePreparation.Restore;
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
import io.swagger.v3.oas.annotations.parameters.RequestBody;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.security.PermitAll;
import jakarta.annotation.security.RolesAllowed;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.DefaultValue;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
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
    private static final Duration DOWNLOAD_TOKEN_LIFETIME = Duration.ofMinutes(1);

    private record Download(String name, Instant expires) {
    }

    private final Logger logger = LoggerFactory.getLogger(BackupResource.class);

    private final SecureRandom random = new SecureRandom();
    private final Map<String, Download> downloads = new ConcurrentHashMap<>();
    private final BackupService backupService;
    private final InstantSource clock;

    @Activate
    public BackupResource(@Reference BackupService backupService) {
        this(backupService, InstantSource.system());
    }

    BackupResource(BackupService backupService, InstantSource clock) {
        this.backupService = backupService;
        this.clock = clock;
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
        dto.nextAutomaticBackup = backupService.getNextAutomaticBackup(BackupService.LOCAL);
        dto.folder = folder.toString();
        try {
            FileStore fileStore = Files.getFileStore(folder);
            dto.totalSpace = fileStore.getTotalSpace();
            dto.usableSpace = fileStore.getUsableSpace();
        } catch (IOException e) {
            logger.debug("Cannot determine the disk space of '{}': {}", folder, e.toString());
        }
        dto.restoreSupported = backupService.getRestorePreparation().isSupported();
        dto.restartSupported = backupService.isRestartSupported();
        dto.restore = map(backupService.getRestorePreparation().getRestore());
        dto.destinations = backupService.getDestinations().getStatus().stream().map(this::map).toList();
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

    @PUT
    @Path("/{name}")
    @Consumes(MEDIA_TYPE_ZIP)
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(operationId = "uploadBackup", summary = "Adds a backup from a file.", requestBody = @RequestBody(required = true, content = @Content(mediaType = MEDIA_TYPE_ZIP, schema = @Schema(type = "string", format = "binary"))), responses = {
            @ApiResponse(responseCode = "201", description = "Created"),
            @ApiResponse(responseCode = "400", description = "The name or the file is not valid"),
            @ApiResponse(responseCode = "409", description = "A backup with that name already exists") })
    public Response uploadBackup(@PathParam("name") @Parameter(description = "backup name") String name,
            @Parameter(hidden = true) InputStream content) throws IOException {
        try {
            if (!backupService.upload(name, content)) {
                return JSONResponse.createErrorResponse(Status.CONFLICT, "Backup '" + name + "' already exists");
            }
        } catch (IllegalArgumentException e) {
            return JSONResponse.createErrorResponse(Status.BAD_REQUEST, e.getMessage());
        }
        return JSONResponse.createResponse(Status.CREATED, null, null);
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

    @POST
    @Path("/{name}/download")
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(operationId = "createBackupDownload", summary = "Creates a token that allows downloading a backup without authentication for one minute.", responses = {
            @ApiResponse(responseCode = "200", description = "OK", content = @Content(schema = @Schema(implementation = BackupDownloadDTO.class))),
            @ApiResponse(responseCode = "404", description = "Backup not found") })
    public Response createBackupDownload(@PathParam("name") @Parameter(description = "backup name") String name)
            throws IOException {
        if (backupService.getBackupFile(name).isEmpty()) {
            return backupNotFound(name);
        }
        Instant now = clock.instant();
        downloads.values().removeIf(download -> !now.isBefore(download.expires()));
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        BackupDownloadDTO dto = new BackupDownloadDTO();
        dto.token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        downloads.put(dto.token, new Download(name, now.plus(DOWNLOAD_TOKEN_LIFETIME)));
        return JSONResponse.createResponse(Status.OK, dto, null);
    }

    // A browser cannot send the access token when it downloads a link. The token is not limited to one request, because
    // some browsers and apps request the link a second time to save the file.
    @GET
    @Path("/downloads/{token}")
    @PermitAll
    @Produces(MEDIA_TYPE_ZIP)
    @Operation(operationId = "downloadBackupByToken", summary = "Downloads the backup that a download token was created for.", security = {}, responses = {
            @ApiResponse(responseCode = "200", description = "OK", content = @Content(mediaType = MEDIA_TYPE_ZIP, schema = @Schema(type = "string", format = "binary"))),
            @ApiResponse(responseCode = "404", description = "Token or backup not found") })
    public Response downloadBackupByToken(@PathParam("token") @Parameter(description = "download token") String token)
            throws IOException {
        Download download = downloads.get(token);
        if (download == null || !clock.instant().isBefore(download.expires())) {
            return JSONResponse.createErrorResponse(Status.NOT_FOUND,
                    "The download link does not exist or has expired");
        }
        return downloadBackup(download.name());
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

    @POST
    @Path("/{name}/restore")
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(operationId = "restoreBackup", summary = "Prepares restoring a backup, which replaces the configuration and user data at the next start, and restarts openHAB if that is possible.", responses = {
            @ApiResponse(responseCode = "202", description = "Accepted, the restore is prepared in the background."),
            @ApiResponse(responseCode = "404", description = "Backup not found"),
            @ApiResponse(responseCode = "409", description = "Another job is running or the installation does not support restoring backups.") })
    public Response restoreBackup(@PathParam("name") @Parameter(description = "backup name") String name,
            @QueryParam("backupCurrentState") @DefaultValue("true") @Parameter(description = "whether the current state is backed up before") boolean backupCurrentState)
            throws IOException {
        if (!backupService.getRestorePreparation().isSupported()) {
            return JSONResponse.createErrorResponse(Status.CONFLICT,
                    "This installation does not support restoring backups");
        }
        if (backupService.getBackupFile(name).isEmpty()) {
            return backupNotFound(name);
        }
        if (!backupService.startRestore(name, backupCurrentState)) {
            return JSONResponse.createErrorResponse(Status.CONFLICT, "A backup is already being created or restored");
        }
        return JSONResponse.createResponse(Status.ACCEPTED, null, null);
    }

    @POST
    @Path("/{name}/upload")
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(operationId = "copyBackupToDestination", summary = "Starts copying a backup to a destination.", responses = {
            @ApiResponse(responseCode = "202", description = "Accepted, the backup is copied in the background."),
            @ApiResponse(responseCode = "404", description = "Backup or destination not found"),
            @ApiResponse(responseCode = "409", description = "The destination is not ready or another upload to it is running.") })
    public Response copyBackup(@PathParam("name") @Parameter(description = "backup name") String name,
            @QueryParam("destination") @Parameter(description = "destination ID", required = true) @Nullable String id)
            throws IOException {
        Optional<java.nio.file.Path> file = backupService.getBackupFile(name);
        if (file.isEmpty()) {
            return backupNotFound(name);
        }
        BackupDestination destination = backupService.getDestinations().get(id == null ? "" : id).orElse(null);
        if (destination == null) {
            return destinationNotFound(id);
        }
        if (destination.getState() != BackupDestination.State.READY) {
            return JSONResponse.createErrorResponse(Status.CONFLICT, destination.getLabel() + " is not set up");
        }
        if (!backupService.getDestinations().upload(destination, file.get())) {
            return JSONResponse.createErrorResponse(Status.CONFLICT,
                    "A backup is already being copied to " + destination.getLabel());
        }
        return JSONResponse.createResponse(Status.ACCEPTED, null, null);
    }

    @POST
    @Path("/destinations/{id}/authorization")
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(operationId = "authorizeBackupDestination", summary = "Starts allowing the access to a destination, which the user has to confirm on the returned page.", responses = {
            @ApiResponse(responseCode = "200", description = "OK", content = @Content(schema = @Schema(implementation = BackupDestinationAuthorizationDTO.class))),
            @ApiResponse(responseCode = "404", description = "Destination not found"),
            @ApiResponse(responseCode = "409", description = "The destination is not configured or does not need an authorization."),
            @ApiResponse(responseCode = "502", description = "The provider of the destination refused the request.") })
    public Response authorizeDestination(@PathParam("id") @Parameter(description = "destination ID") String id) {
        BackupDestination destination = backupService.getDestinations().get(id).orElse(null);
        if (destination == null) {
            return destinationNotFound(id);
        }
        if (destination.getState() == BackupDestination.State.NOT_CONFIGURED) {
            return JSONResponse.createErrorResponse(Status.CONFLICT, destination.getLabel() + " is not configured");
        }
        try {
            BackupDestination.Authorization authorization = destination.authorize();
            BackupDestinationAuthorizationDTO dto = new BackupDestinationAuthorizationDTO();
            dto.url = authorization.url();
            dto.code = authorization.code();
            dto.expires = authorization.expires();
            return JSONResponse.createResponse(Status.OK, dto, null);
        } catch (UnsupportedOperationException e) {
            return JSONResponse.createErrorResponse(Status.CONFLICT,
                    destination.getLabel() + " does not need an authorization");
        } catch (IOException e) {
            return JSONResponse.createErrorResponse(Status.BAD_GATEWAY, e.getMessage());
        }
    }

    @DELETE
    @Path("/restore")
    @Operation(operationId = "cancelBackupRestore", summary = "Cancels a restore that waits for the next start.", responses = {
            @ApiResponse(responseCode = "200", description = "OK"),
            @ApiResponse(responseCode = "404", description = "No restore is waiting") })
    public Response cancelRestore() throws IOException {
        if (!backupService.cancelRestore()) {
            return JSONResponse.createErrorResponse(Status.NOT_FOUND, "No restore is waiting for the next start");
        }
        return Response.ok(null, MediaType.TEXT_PLAIN).build();
    }

    private static Response backupNotFound(String name) {
        return JSONResponse.createErrorResponse(Status.NOT_FOUND, "Backup '" + name + "' does not exist");
    }

    private static Response destinationNotFound(@Nullable String id) {
        return JSONResponse.createErrorResponse(Status.NOT_FOUND, "Destination '" + id + "' does not exist");
    }

    private BackupDestinationDTO map(BackupDestinations.Status status) {
        BackupDestinationDTO dto = new BackupDestinationDTO();
        dto.id = status.destination().getId();
        dto.label = status.destination().getLabel();
        dto.configurationPID = status.destination().getConfigurationPID();
        dto.state = status.destination().getState();
        dto.uploading = status.uploading();
        dto.lastBackup = status.lastBackup();
        dto.lastUpload = status.lastUpload();
        dto.error = status.error();
        dto.nextAutomaticBackup = backupService.getNextAutomaticBackup(status.destination().getId());
        return dto;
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

    private static @Nullable BackupRestoreDTO map(@Nullable Restore restore) {
        if (restore == null) {
            return null;
        }
        BackupRestoreDTO dto = new BackupRestoreDTO();
        dto.state = restore.state();
        dto.name = restore.name();
        dto.error = restore.error();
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
