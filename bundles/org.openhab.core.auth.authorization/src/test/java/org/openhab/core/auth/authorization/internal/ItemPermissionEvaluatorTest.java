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

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openhab.core.auth.ItemAction;
import org.openhab.core.auth.Permission;
import org.openhab.core.auth.ResourceType;
import org.openhab.core.auth.SelectorParser;
import org.openhab.core.items.GenericItem;
import org.openhab.core.items.GroupItem;
import org.openhab.core.items.Item;
import org.openhab.core.items.ItemRegistry;
import org.openhab.core.library.items.SwitchItem;
import org.openhab.core.semantics.ManagedSemanticTagProvider;
import org.openhab.core.semantics.internal.SemanticTagRegistryImpl;
import org.openhab.core.semantics.model.DefaultSemanticTagProvider;
import org.openhab.core.service.ReadyService;

/**
 * Tests for {@link ItemPermissionEvaluator}.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class ItemPermissionEvaluatorTest {

    private final Map<String, Item> items = new HashMap<>();
    private final ItemRegistry itemRegistry = mock(ItemRegistry.class);
    private final ItemPermissionEvaluator evaluator = new ItemPermissionEvaluator(itemRegistry);

    @BeforeEach
    public void setup() {
        when(itemRegistry.get(anyString())).thenAnswer(i -> items.get(i.getArgument(0)));

        // gHouse > gKitchen > Light, Oven; gLights > Light
        GroupItem house = add(new GroupItem("gHouse"));
        GroupItem kitchen = add(new GroupItem("gKitchen"), house);
        GroupItem lights = add(new GroupItem("gLights"));
        add(new SwitchItem("Light"), kitchen, lights);
        add(new SwitchItem("Oven"), kitchen).addTag("Dangerous");
        add(new SwitchItem("Alarm"));
    }

    private <T extends GenericItem> T add(T item, GroupItem... groups) {
        for (GroupItem group : groups) {
            item.addGroupName(group.getName());
            group.addMember(item);
        }
        items.put(item.getName(), item);
        return item;
    }

    private boolean allowed(String itemName, ItemAction action, String... grants) {
        List<Permission> permissions = Arrays.stream(grants).map(grant -> grant.split(" "))
                .map(g -> new Permission(ResourceType.ITEM, SelectorParser.parse(g[0]), ItemAction.valueOf(g[1])))
                .toList();
        return evaluator.evaluate(permissions, itemName, action);
    }

    @Test
    public void nothingIsAllowedWithoutPermission() {
        assertFalse(allowed("Light", ItemAction.READ));
        assertFalse(allowed("Alarm", ItemAction.READ, "id:Light EDIT"));
    }

    @Test
    public void higherActionsIncludeLowerOnesButNotTheReverse() {
        assertTrue(allowed("Light", ItemAction.READ, "id:Light COMMAND"));
        assertTrue(allowed("Light", ItemAction.COMMAND, "id:Light EDIT"));
        assertFalse(allowed("Light", ItemAction.COMMAND, "id:Light READ"));
        assertFalse(allowed("Light", ItemAction.EDIT, "* COMMAND"));
    }

    @Test
    public void groupCoversItselfAndNestedMembersOnly() {
        assertTrue(allowed("gHouse", ItemAction.READ, "group:gHouse READ"));
        assertTrue(allowed("Light", ItemAction.READ, "group:gHouse READ"));
        assertFalse(allowed("gHouse", ItemAction.READ, "group:gKitchen READ"));
        assertFalse(allowed("Alarm", ItemAction.READ, "group:gHouse READ"));
    }

    @Test
    public void tagCoversTaggedItems() {
        assertTrue(allowed("Oven", ItemAction.READ, "tag:Dangerous READ"));
        assertFalse(allowed("Light", ItemAction.READ, "tag:Dangerous READ"));
    }

    @Test
    public void locationDoesNotCoverPlainGroups() {
        assertFalse(allowed("Light", ItemAction.READ, "location:gKitchen READ"));
    }

    @Test
    public void locationCoversItselfAndNestedMembersOnly() {
        ManagedSemanticTagProvider managedTags = mock(ManagedSemanticTagProvider.class);
        when(managedTags.getAll()).thenReturn(List.of());
        new SemanticTagRegistryImpl(new DefaultSemanticTagProvider(), managedTags, mock(ReadyService.class));
        ((GenericItem) items.get("gHouse")).addTag("House");

        assertTrue(allowed("gHouse", ItemAction.READ, "location:gHouse READ"));
        assertTrue(allowed("Light", ItemAction.READ, "location:gHouse READ"));
        assertFalse(allowed("Light", ItemAction.READ, "location:gKitchen READ"));
        assertFalse(allowed("Alarm", ItemAction.READ, "location:gHouse READ"));
    }

    @Test
    public void groupCannotBeCommandedToReachMembersWithoutPermission() {
        assertFalse(allowed("gKitchen", ItemAction.COMMAND, "id:gKitchen COMMAND", "id:Light COMMAND"));
        assertFalse(
                allowed("gHouse", ItemAction.COMMAND, "id:gHouse COMMAND", "id:gKitchen COMMAND", "id:Light COMMAND"));
        assertTrue(allowed("gKitchen", ItemAction.READ, "id:gKitchen COMMAND"));
    }

    @Test
    public void membersMayBeCoveredByDifferentPermissions() {
        assertTrue(allowed("gKitchen", ItemAction.COMMAND, "id:gKitchen COMMAND", "id:Light COMMAND",
                "tag:Dangerous COMMAND"));
        assertTrue(allowed("gHouse", ItemAction.COMMAND, "group:gHouse COMMAND"));
        assertTrue(allowed("gHouse", ItemAction.COMMAND, "* COMMAND"));
    }

    @Test
    public void circularGroupsTerminate() {
        GroupItem house = (GroupItem) items.get("gHouse");
        GroupItem kitchen = (GroupItem) items.get("gKitchen");
        house.addGroupName("gKitchen");
        kitchen.addMember(house);

        assertTrue(allowed("gHouse", ItemAction.COMMAND, "group:gKitchen COMMAND"));
        assertFalse(allowed("gHouse", ItemAction.COMMAND, "id:gHouse COMMAND"));
    }

    @Test
    public void unknownItemIsOnlyCoveredByNameOrWildcard() {
        assertTrue(allowed("Missing", ItemAction.READ, "* READ"));
        assertFalse(allowed("Missing", ItemAction.READ, "group:gHouse READ", "tag:Dangerous READ"));
    }

    @Test
    public void changedGroupMembershipAppliesImmediately() {
        assertTrue(allowed("Light", ItemAction.READ, "group:gLights READ"));
        ((GenericItem) items.get("Light")).removeGroupName("gLights");
        assertFalse(allowed("Light", ItemAction.READ, "group:gLights READ"));
    }
}
