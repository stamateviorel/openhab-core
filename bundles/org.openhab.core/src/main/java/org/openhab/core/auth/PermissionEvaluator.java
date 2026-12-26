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

import java.util.Collection;

import org.eclipse.jdt.annotation.NonNullByDefault;

/**
 * Evaluates whether a specific {@link Permission} grants access to a resource.
 * One evaluator is registered per {@link ResourceType}. The
 * {@link AuthorizationService} delegates to the appropriate evaluator when
 * checking permissions.
 *
 * @author Gabor Bicskei - Initial contribution
 */
@NonNullByDefault
public interface PermissionEvaluator {

    /**
     * Returns the resource type this evaluator handles.
     *
     * @return the resource type
     */
    ResourceType getResourceType();

    /**
     * Checks whether the given permissions, taken together, allow an action on a resource.
     * <p>
     * The evaluator receives all permissions of the caller for its resource type at once, because one action can need
     * several of them: a command to a group item reaches every member, and each member may be covered by another
     * permission.
     * <p>
     * By default, one permission that allows the action and selects the identifier is enough.
     *
     * @param permissions all permissions the caller has for this resource type
     * @param resourceId the identifier of the requested resource
     * @param action the requested action
     * @return {@code true} if the permissions allow the action. Evaluators must return {@code false} for anything they
     *         cannot resolve, such as resources that do not exist or selectors they do not know.
     */
    default boolean evaluate(Collection<Permission> permissions, String resourceId, Action action) {
        return permissions.stream().anyMatch(
                permission -> permission.action().implies(action) && permission.selector().matches(resourceId));
    }
}
