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

/**
 * An override a rule has put in force: the engine applies it instead of its own decision for the participant until it
 * lapses.
 *
 * @author Stamate Viorel - Initial contribution
 */
public class OverrideDTO {

    /** The participant the override addresses. */
    public String participantId = "";

    /** The action the rule asked for, as the engine logs it, for example {@code current=16 A}. */
    public String action = "";

    /** When the override lapses by itself, in ISO 8601. */
    public String expiresAt = "";

    /** Why the rule asked for it, may be empty. */
    public String reason = "";
}
