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
package org.openhab.core.auth;

import org.eclipse.jdt.annotation.NonNullByDefault;

/**
 * Actions applicable to {@link ResourceType#PAGE} resources.
 * <p>
 * {@link #EDIT} and {@link #MANAGE} do not open the REST API for changing pages yet, which needs the administrator
 * role.
 * As they include {@link #READ}, they allow to read the page.
 *
 * @author Gabor Bicskei - Initial contribution
 */
@NonNullByDefault
public enum PageAction implements Action {
    READ,
    EDIT,
    MANAGE;

    @Override
    public ResourceType resourceType() {
        return ResourceType.PAGE;
    }

    /**
     * The actions are declared in ascending order, and each one includes those before it.
     */
    @Override
    public boolean implies(Action other) {
        return other instanceof PageAction action && compareTo(action) >= 0;
    }
}
