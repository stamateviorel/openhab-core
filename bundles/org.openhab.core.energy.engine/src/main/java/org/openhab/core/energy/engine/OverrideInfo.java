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
package org.openhab.core.energy.engine;

import java.time.Instant;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.energy.ControlAction;

/**
 * An override in force: what a rule told the engine to do to one participant instead of what it would have decided.
 *
 * @param participantId the participant the override addresses
 * @param action what the engine is to do
 * @param expiresAt when the override lapses by itself
 * @param reason why the rule asked for it, may be empty
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public record OverrideInfo(String participantId, ControlAction action, Instant expiresAt, String reason) {
}
