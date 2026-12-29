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

import org.eclipse.jdt.annotation.NonNullByDefault;

/**
 * A device that is only switched on and off, such as a boiler or a pump. There is nothing more to say about it yet.
 * Components will follow, so do not use the constructor or a record pattern.
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public record SimpleProfile() implements PowerProfile {

    @Override
    public Kind kind() {
        return Kind.SIMPLE;
    }
}
