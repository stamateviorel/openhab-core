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

import java.util.ArrayList;
import java.util.List;

/**
 * A participant a source has a declaration for but cannot read, and which is therefore left out.
 *
 * @author Stamate Viorel - Initial contribution
 */
public class BlockedParticipantDTO {

    /** The participant id. */
    public String id = "";

    /** The Item whose metadata declaration is unreadable. Absent when no metadata source blocks the participant. */
    public String itemName;

    /** The ids of the sources blocking it. */
    public List<String> sourceIds = new ArrayList<>();

    /** Why the declaration could not be read, when the declaration plane reported a reason. */
    public String reason;
}
