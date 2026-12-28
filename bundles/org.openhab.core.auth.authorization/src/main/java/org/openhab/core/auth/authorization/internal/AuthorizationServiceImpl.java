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
package org.openhab.core.auth.authorization.internal;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.stream.Stream;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.auth.Action;
import org.openhab.core.auth.Authentication;
import org.openhab.core.auth.AuthorizationService;
import org.openhab.core.auth.Permission;
import org.openhab.core.auth.PermissionEvaluator;
import org.openhab.core.auth.ResourceType;
import org.openhab.core.auth.Role;
import org.openhab.core.auth.RoleDefinition;
import org.openhab.core.auth.RoleRegistry;
import org.openhab.core.config.core.ConfigParser;
import org.osgi.framework.Constants;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Modified;
import org.osgi.service.component.annotations.Reference;
import org.osgi.service.component.annotations.ReferenceCardinality;
import org.osgi.service.component.annotations.ReferencePolicy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Default implementation of {@link AuthorizationService}.
 * <p>
 * When RBAC is disabled (default), all permission checks allow access.
 * When enabled, the permissions of all roles of the caller are collected and handed to the
 * {@link PermissionEvaluator} for the resource type. Whatever is not granted is denied.
 * <p>
 * Decisions are deliberately not cached: they depend on the roles of the caller, the role definitions, and the
 * resources with their groups and tags, and a decision that outlives a change of any of these keeps access open that
 * was taken away.
 *
 * @author Gabor Bicskei - Initial contribution
 */
@NonNullByDefault
@Component(service = AuthorizationService.class, immediate = true, configurationPid = "org.openhab.authorization", property = Constants.SERVICE_PID
        + "=org.openhab.authorization")
public class AuthorizationServiceImpl implements AuthorizationService {

    private static final String CONFIG_ENABLED = "enabled";

    private final Logger logger = LoggerFactory.getLogger(AuthorizationServiceImpl.class);

    private final RoleRegistry roleRegistry;
    private final Map<ResourceType, PermissionEvaluator> evaluators = new ConcurrentHashMap<>();

    private volatile boolean enabled = false;

    @Activate
    public AuthorizationServiceImpl(@Reference RoleRegistry roleRegistry) {
        this.roleRegistry = roleRegistry;
    }

    @Activate
    protected void activate(Map<String, Object> config) {
        modified(config);
    }

    @Modified
    protected void modified(@Nullable Map<String, Object> properties) {
        if (properties != null) {
            boolean enable = ConfigParser.valueAsOrElse(properties.get(CONFIG_ENABLED), Boolean.class, false);
            if (enable != enabled) {
                logger.info("Role-based access control is now {}", enable ? "enabled" : "disabled");
            }
            enabled = enable;
        }
    }

    @Reference(cardinality = ReferenceCardinality.MULTIPLE, policy = ReferencePolicy.DYNAMIC)
    protected void addPermissionEvaluator(PermissionEvaluator evaluator) {
        evaluators.put(evaluator.getResourceType(), evaluator);
    }

    protected void removePermissionEvaluator(PermissionEvaluator evaluator) {
        // keep a replacement that was added before the old evaluator is removed
        evaluators.remove(evaluator.getResourceType(), evaluator);
    }

    @Override
    public boolean isEnabled() {
        return enabled;
    }

    @Override
    public boolean hasAnyPermission(Authentication auth) {
        return isUnrestricted(auth) || permissionsOf(auth).findAny().isPresent();
    }

    @Override
    public boolean hasPermission(Authentication auth, ResourceType type, String resourceId, Action action) {
        return isUnrestricted(auth) || evaluate(auth, permissionsOf(auth, type), type, resourceId, action);
    }

    @Override
    public <T> Collection<T> filterAuthorized(Authentication auth, Collection<T> resources, ResourceType type,
            Action action, Function<T, String> idExtractor) {
        if (isUnrestricted(auth)) {
            return resources;
        }
        List<Permission> permissions = permissionsOf(auth, type);
        return resources.stream().filter(r -> evaluate(auth, permissions, type, idExtractor.apply(r), action)).toList();
    }

    private boolean isUnrestricted(Authentication auth) {
        return !enabled || auth.getRoles().contains(Role.ADMIN);
    }

    private Stream<Permission> permissionsOf(Authentication auth) {
        return auth.getRoles().stream().flatMap(roleName -> {
            RoleDefinition role = roleRegistry.get(roleName);
            return role == null ? Stream.empty() : role.getPermissions().stream();
        });
    }

    private List<Permission> permissionsOf(Authentication auth, ResourceType type) {
        return permissionsOf(auth).filter(permission -> permission.resourceType() == type).toList();
    }

    private boolean evaluate(Authentication auth, List<Permission> permissions, ResourceType type, String resourceId,
            Action action) {
        PermissionEvaluator evaluator = evaluators.get(type);
        if (evaluator != null && !permissions.isEmpty() && evaluator.evaluate(permissions, resourceId, action)) {
            return true;
        }
        logger.trace("Access denied for roles {}: no permission grants {} on {} '{}'", auth.getRoles(), action.name(),
                type, resourceId);
        return false;
    }
}
