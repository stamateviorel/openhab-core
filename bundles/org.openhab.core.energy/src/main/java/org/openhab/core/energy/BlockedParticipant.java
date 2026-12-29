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
package org.openhab.core.energy;

import java.util.List;

import org.eclipse.jdt.annotation.NonNullByDefault;

/**
 * A participant that is left out because a source has a declaration for it that it cannot read.
 *
 * @param id the participant id
 * @param itemName the name of the Item that carries the declaration, or the id again when the source cannot tell; the
 *            Item metadata goes first when several sources block the participant
 * @param sourceIds the ids of the sources that block it
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public record BlockedParticipant(String id, String itemName, List<String> sourceIds) {

    /** Copies the list it is given. */
    public BlockedParticipant {
        sourceIds = List.copyOf(sourceIds);
    }
}
