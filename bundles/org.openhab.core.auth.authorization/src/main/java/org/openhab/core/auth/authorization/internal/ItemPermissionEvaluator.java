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

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.auth.Action;
import org.openhab.core.auth.AllSelector;
import org.openhab.core.auth.ByGroupSelector;
import org.openhab.core.auth.ByLocationSelector;
import org.openhab.core.auth.ByTagSelector;
import org.openhab.core.auth.ItemAction;
import org.openhab.core.auth.Permission;
import org.openhab.core.auth.PermissionEvaluator;
import org.openhab.core.auth.ResourceType;
import org.openhab.core.auth.Selector;
import org.openhab.core.items.GroupItem;
import org.openhab.core.items.Item;
import org.openhab.core.items.ItemRegistry;
import org.openhab.core.semantics.SemanticsPredicates;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;

/**
 * Evaluates permissions for items.
 * <p>
 * Group and location selectors cover the group itself and all its direct and indirect members. As a command to a group
 * is forwarded to its members, it needs the permission to command every one of them.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
@Component(service = PermissionEvaluator.class)
public class ItemPermissionEvaluator implements PermissionEvaluator {

    private final ItemRegistry itemRegistry;

    @Activate
    public ItemPermissionEvaluator(@Reference ItemRegistry itemRegistry) {
        this.itemRegistry = itemRegistry;
    }

    @Override
    public ResourceType getResourceType() {
        return ResourceType.ITEM;
    }

    @Override
    public boolean evaluate(Collection<Permission> permissions, String resourceId, Action action) {
        List<Selector> selectors = new ArrayList<>(permissions.size());
        for (Permission permission : permissions) {
            if (permission.action().implies(action)) {
                if (permission.selector() instanceof AllSelector) {
                    return true;
                }
                selectors.add(permission.selector());
            }
        }
        if (!isCovered(selectors, resourceId)) {
            return false;
        }
        return action != ItemAction.COMMAND || !(itemRegistry.get(resourceId) instanceof GroupItem group)
                || areMembersCovered(selectors, group);
    }

    private boolean areMembersCovered(List<Selector> selectors, GroupItem group) {
        Set<String> visited = new HashSet<>(Set.of(group.getName()));
        Deque<GroupItem> groups = new ArrayDeque<>(List.of(group));
        while (!groups.isEmpty()) {
            for (Item member : groups.pop().getMembers()) {
                if (visited.add(member.getName())) {
                    if (!isCovered(selectors, member.getName())) {
                        return false;
                    }
                    if (member instanceof GroupItem memberGroup) {
                        groups.push(memberGroup);
                    }
                }
            }
        }
        return true;
    }

    private boolean isCovered(List<Selector> selectors, String itemName) {
        Item item = itemRegistry.get(itemName);
        Set<String> groups = item == null ? Set.of() : getGroupsIncludingSelf(item);
        for (Selector selector : selectors) {
            boolean covered = switch (selector) {
                case ByTagSelector byTag -> item != null && item.hasTag(byTag.tag());
                case ByGroupSelector byGroup -> groups.contains(byGroup.group());
                case ByLocationSelector byLocation ->
                    groups.contains(byLocation.location()) && isLocation(byLocation.location());
                default -> false;
            };
            if (covered || selector.matches(itemName)) {
                return true;
            }
        }
        return false;
    }

    private boolean isLocation(String itemName) {
        Item item = itemRegistry.get(itemName);
        return item != null && SemanticsPredicates.isLocation().test(item);
    }

    private Set<String> getGroupsIncludingSelf(Item item) {
        Set<String> groups = new HashSet<>();
        if (item instanceof GroupItem) {
            groups.add(item.getName());
        }
        Deque<String> pending = new ArrayDeque<>(item.getGroupNames());
        while (!pending.isEmpty()) {
            String name = pending.pop();
            if (groups.add(name) && itemRegistry.get(name) instanceof Item parent) {
                pending.addAll(parent.getGroupNames());
            }
        }
        return groups;
    }
}
