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
package org.openhab.core.io.rest;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.auth.AuthorizationService;

/**
 * Marks a REST method that checks the permissions of the caller itself, for everything it returns or changes, with the
 * {@link AuthorizationService}.
 * <p>
 * While role-based access control is enabled, callers that have neither the user nor the administrator role only reach
 * methods with this annotation. A method without it stays closed to them, so forgetting the annotation can only deny
 * access. It has no effect on methods that do not allow the user role.
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
@NonNullByDefault
public @interface PermissionChecked {
}
