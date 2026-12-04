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

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;

/**
 * How a participant is named to a user.
 *
 * @param label the label of the participant's Equipment, else of its Item, else the Item name
 * @param equipmentName the name of the semantic Equipment the participant's Item belongs to, or {@code null}
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
record ParticipantLabel(String label, @Nullable String equipmentName) {
}
