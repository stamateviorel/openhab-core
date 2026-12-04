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
 * The participants of the site.
 *
 * @author Stamate Viorel - Initial contribution
 */
public class EnergyParticipantsDTO {

    /** The effective participants, one per id. */
    public List<EnergyParticipantDTO> participants = new ArrayList<>();

    /** The participants left out because their declaration cannot be read. */
    public List<BlockedParticipantDTO> blocked = new ArrayList<>();
}
