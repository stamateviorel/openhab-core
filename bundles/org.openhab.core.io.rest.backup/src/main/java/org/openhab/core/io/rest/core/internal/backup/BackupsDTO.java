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

import java.time.Instant;
import java.util.List;

import org.openhab.core.backup.BackupDestination;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * This is a data transfer object that is used to serialize the available backups and the state of the backup job.
 *
 * @author Stamate Viorel - Initial contribution
 */
@Schema(name = "Backups")
public class BackupsDTO {

    public String folder;
    public long totalSpace;
    public long usableSpace;
    public List<BackupDTO> backups;
    public BackupJobDTO job;
    public Instant nextAutomaticBackup;
    public boolean restoreSupported;
    public boolean restartSupported;
    public BackupRestoreDTO restore;
    public List<BackupDestinationDTO> destinations;

    @Schema(name = "Backup")
    public static class BackupDTO {
        public String name;
        public Instant created;
        public long size;
        public String version;
        public boolean automatic;
    }

    @Schema(name = "BackupDestination")
    public static class BackupDestinationDTO {
        public String id;
        public String label;
        public String configurationPID;
        public BackupDestination.State state;
        public String uploading;
        public String lastBackup;
        public Instant lastUpload;
        public String error;
        public Instant nextAutomaticBackup;
    }

    @Schema(name = "BackupDestinationAuthorization")
    public static class BackupDestinationAuthorizationDTO {
        public String url;
        public String code;
        public Instant expires;
    }

    @Schema(name = "BackupDownload")
    public static class BackupDownloadDTO {
        public String token;
    }

    @Schema(name = "BackupRestore")
    public static class BackupRestoreDTO {
        public RestorePreparation.State state;
        public String name;
        public String error;
    }

    @Schema(name = "BackupJob")
    public static class BackupJobDTO {
        public BackupService.State state;
        public String name;
        public String error;
        public List<String> skippedFiles;
    }
}
