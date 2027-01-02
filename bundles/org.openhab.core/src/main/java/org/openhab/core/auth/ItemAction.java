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
 * Actions applicable to {@link ResourceType#ITEM} resources.
 * <p>
 * {@link #EDIT} does not open the REST API for changing items yet, which needs the administrator role. As it includes
 * the other actions, it allows to read and command the item.
 *
 * @author Gabor Bicskei - Initial contribution
 */
@NonNullByDefault
public enum ItemAction implements Action {
    READ,
    COMMAND,
    EDIT;

    @Override
    public ResourceType resourceType() {
        return ResourceType.ITEM;
    }

    /**
     * The actions are declared in ascending order, and each one includes those before it.
     */
    @Override
    public boolean implies(Action other) {
        return other instanceof ItemAction action && compareTo(action) >= 0;
    }
}
