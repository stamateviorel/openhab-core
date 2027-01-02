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
package org.openhab.core.io.rest.core.internal.item;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Stream;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.openhab.core.auth.AuthorizationService;
import org.openhab.core.auth.ItemAction;
import org.openhab.core.auth.ResourceType;
import org.openhab.core.auth.Role;
import org.openhab.core.events.EventPublisher;
import org.openhab.core.i18n.TimeZoneProvider;
import org.openhab.core.io.rest.DTOMapper;
import org.openhab.core.io.rest.LocaleService;
import org.openhab.core.io.rest.PermissionChecked;
import org.openhab.core.items.GroupItem;
import org.openhab.core.items.ItemBuilderFactory;
import org.openhab.core.items.ItemRegistry;
import org.openhab.core.items.ManagedItemProvider;
import org.openhab.core.items.ManagedMetadataProvider;
import org.openhab.core.items.Metadata;
import org.openhab.core.items.MetadataRegistry;
import org.openhab.core.library.items.ImageItem;
import org.openhab.core.library.items.StringItem;
import org.openhab.core.library.types.RawType;
import org.openhab.core.semantics.Equipment;
import org.openhab.core.semantics.SemanticTagRegistry;
import org.openhab.core.semantics.SemanticTags;
import org.openhab.core.semantics.SemanticsService;
import org.openhab.core.service.StateDescriptionService;
import org.openhab.core.types.StateDescriptionFragmentBuilder;

import jakarta.annotation.security.RolesAllowed;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.Request;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.SecurityContext;
import jakarta.ws.rs.core.StreamingOutput;
import jakarta.ws.rs.core.UriBuilder;
import jakarta.ws.rs.core.UriInfo;

/**
 * Tests for the binary item state and the transformation patterns of {@link ItemResource}.
 *
 * @author Dan Cunningham - Initial contribution
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@NonNullByDefault
public class ItemResourceTest {

    private static final String ITEM_NAME = "Camera";
    private static final byte[] DATA = "<script>alert(document.domain)</script>".getBytes(StandardCharsets.UTF_8);

    private static final String CHROME_NAVIGATION = "text/html,application/xhtml+xml,application/xml;q=0.9,"
            + "image/avif,image/webp,image/apng,*/*;q=0.8,application/signed-exchange;v=b3;q=0.7";
    private static final String FIREFOX_NAVIGATION = "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8";
    private static final String NAVIGATION_WITH_SVG = "text/html,application/xhtml+xml,application/xml;q=0.9,"
            + "image/svg+xml,*/*;q=0.8";
    private static final String CHROME_IMAGE = "image/avif,image/webp,image/apng,image/svg+xml,image/*,*/*;q=0.8";
    private static final String OCTET_STREAM = "application/octet-stream";

    private static final String PARCEL_ITEM_NAME = "Parcel";
    private static final String PARCELS_GROUP_NAME = "Parcels";
    private static final String EQUIPMENT_TAG = "Test_Equipment_Parcel_Box";
    private static final String INLINE_SCRIPT_PATTERN = "JS(|'pk-secret' + input):%s";
    // A pattern that ends with a line break still runs as a transformation.
    private static final String METADATA_PATTERN = "JS(|input * 'md-secret'.length):%.1f kg\n";

    private static final ItemResource.ValueContainer VALUE = new ItemResource.ValueContainer("x", null);

    private @Mock @NonNullByDefault({}) AuthorizationService authorizationServiceMock;
    private @Mock @NonNullByDefault({}) DTOMapper dtoMapperMock;
    private @Mock @NonNullByDefault({}) EventPublisher eventPublisherMock;
    private @Mock @NonNullByDefault({}) ItemBuilderFactory itemBuilderFactoryMock;
    private @Mock @NonNullByDefault({}) ItemRegistry itemRegistryMock;
    private @Mock @NonNullByDefault({}) LocaleService localeServiceMock;
    private @Mock @NonNullByDefault({}) ManagedItemProvider managedItemProviderMock;
    private @Mock @NonNullByDefault({}) MetadataRegistry metadataRegistryMock;
    private @Mock @NonNullByDefault({}) ManagedMetadataProvider managedMetadataProviderMock;
    private @Mock @NonNullByDefault({}) MetadataSelectorMatcher metadataSelectorMatcherMock;
    private @Mock @NonNullByDefault({}) SemanticTagRegistry semanticTagRegistryMock;
    private @Mock @NonNullByDefault({}) SemanticsService semanticsServiceMock;
    private @Mock @NonNullByDefault({}) TimeZoneProvider timeZoneProviderMock;
    private @Mock @NonNullByDefault({}) UriInfo uriInfoMock;
    private @Mock @NonNullByDefault({}) HttpHeaders httpHeadersMock;
    private @Mock @NonNullByDefault({}) Request requestMock;
    private @Mock @NonNullByDefault({}) SecurityContext securityContextMock;

    private @NonNullByDefault({}) ItemResource itemResource;

    @BeforeEach
    public void setup() {
        when(authorizationServiceMock.hasPermission(any(), any(), any(), any())).thenReturn(true);
        when(authorizationServiceMock.filterAuthorized(any(), any(), any(), any(), any())).thenAnswer(i -> {
            Function<Object, String> name = i.getArgument(4);
            return i.<Collection<Object>> getArgument(1).stream().filter(element -> authorizationServiceMock
                    .hasPermission(i.getArgument(0), i.getArgument(2), name.apply(element), i.getArgument(3))).toList();
        });
        itemResource = new ItemResource(dtoMapperMock, eventPublisherMock, itemBuilderFactoryMock, itemRegistryMock,
                localeServiceMock, managedItemProviderMock, metadataRegistryMock, managedMetadataProviderMock,
                metadataSelectorMatcherMock, semanticTagRegistryMock, semanticsServiceMock, timeZoneProviderMock,
                authorizationServiceMock);
    }

    private static Stream<Arguments> binaryStates() {
        return Stream.of( //
                Arguments.of("image/png", CHROME_IMAGE, "image/png"), //
                Arguments.of("image/jpeg", "image/jpeg", "image/jpeg"), //
                Arguments.of("image/png", OCTET_STREAM, OCTET_STREAM), //
                Arguments.of("image/png", CHROME_NAVIGATION, null), //
                Arguments.of("image/svg+xml", CHROME_IMAGE, "image/svg+xml"), //
                Arguments.of("image/svg+xml", NAVIGATION_WITH_SVG, "image/svg+xml"), //
                Arguments.of("text/html", CHROME_NAVIGATION, null), //
                Arguments.of("text/html", FIREFOX_NAVIGATION, null), //
                Arguments.of("application/xhtml+xml", FIREFOX_NAVIGATION, null), //
                Arguments.of("text/html", "text/html", null), //
                Arguments.of("text/html", CHROME_IMAGE, null), //
                Arguments.of("text/html", OCTET_STREAM, OCTET_STREAM), //
                Arguments.of("audio/mpeg", "audio/mpeg", null));
    }

    @ParameterizedTest
    @MethodSource("binaryStates")
    public void binaryStateIsOnlyServedWithItsOwnTypeIfItIsAnImage(String mimeType, String accept,
            @Nullable String expectedType) {
        ImageItem item = new ImageItem(ITEM_NAME);
        item.setState(new RawType(DATA, mimeType));
        when(itemRegistryMock.get(ITEM_NAME)).thenReturn(item);

        Response response = itemResource.getBinaryItemState(accept, ITEM_NAME, securityContextMock);

        if (expectedType == null) {
            assertEquals(415, response.getStatus());
            assertFalse(response.hasEntity());
        } else {
            assertEquals(200, response.getStatus());
            assertEquals(expectedType, response.getMediaType().toString());
            assertArrayEquals(DATA, (byte[]) response.getEntity());
            assertEquals("nosniff", response.getHeaderString("X-Content-Type-Options"));
            assertEquals("default-src 'none'; style-src 'unsafe-inline'; sandbox",
                    response.getHeaderString("Content-Security-Policy"));
        }
    }

    @Test
    public void transformationPatternIsOnlyForAdministrators() throws IOException {
        setUpItemWithInlineScript();

        String userItem = getItemByName(PARCEL_ITEM_NAME, false);
        assertThat(userItem, containsString("\"parents\""));
        assertThat(userItem, containsString("\"pattern\":\"%s\""));
        assertThat(userItem, containsString("\"pattern\":\"%.1f kg\""));
        assertThat(userItem, not(containsString("secret")));
        assertThat(getItemByName(PARCELS_GROUP_NAME, false),
                allOf(containsString("\"members\":[{"), not(containsString("secret"))));
        assertThat(getItems(false, false, false),
                allOf(containsString(PARCEL_ITEM_NAME), not(containsString("secret"))));
        assertThat(getItems(false, false, true), allOf(containsString("\"parents\""), not(containsString("secret"))));

        assertThat(getItemByName(PARCEL_ITEM_NAME, true),
                allOf(containsString("pk-secret"), containsString("md-secret")));
        assertThat(getItems(true, false, false), allOf(containsString("pk-secret"), containsString("md-secret")));

        // The static list is cached with one Last-Modified for every user, so nobody gets the scripts there.
        assertThat(getItems(false, true, false),
                allOf(containsString(PARCEL_ITEM_NAME), not(containsString("secret"))));
        assertThat(getItems(true, true, false), allOf(containsString(PARCEL_ITEM_NAME), not(containsString("secret"))));
    }

    @Test
    public void transformationPatternOfSemanticItemIsOnlyForAdministrators() throws IOException {
        StringItem item = setUpItemWithInlineScript();
        item.addTag(EQUIPMENT_TAG);
        doReturn(Equipment.class).when(semanticTagRegistryMock).getTagClassById("Equipment");
        SemanticTags.addTagSet(EQUIPMENT_TAG, Equipment.class);
        try {
            String userItem = getSemanticItem(false);
            assertThat(userItem, containsString(PARCEL_ITEM_NAME));
            assertThat(userItem, not(containsString("pk-secret")));
            assertThat(getSemanticItem(true), containsString("pk-secret"));
        } finally {
            SemanticTags.removeTagSet(EQUIPMENT_TAG, Equipment.class);
        }
    }

    private StringItem setUpItemWithInlineScript() {
        StateDescriptionService stateDescriptionServiceMock = mock(StateDescriptionService.class);
        when(stateDescriptionServiceMock.getStateDescription(any(), any())).thenReturn(StateDescriptionFragmentBuilder
                .create().withPattern(INLINE_SCRIPT_PATTERN).build().toStateDescription());
        GroupItem group = new GroupItem(PARCELS_GROUP_NAME);
        group.setStateDescriptionService(stateDescriptionServiceMock);
        StringItem item = new StringItem(PARCEL_ITEM_NAME);
        item.setStateDescriptionService(stateDescriptionServiceMock);
        item.addGroupName(PARCELS_GROUP_NAME);
        group.addMember(item);

        when(itemRegistryMock.get(PARCEL_ITEM_NAME)).thenReturn(item);
        when(itemRegistryMock.get(PARCELS_GROUP_NAME)).thenReturn(group);
        when(itemRegistryMock.getItems()).thenReturn(Set.of(item));
        when(localeServiceMock.getLocale(any())).thenReturn(Locale.ENGLISH);
        when(metadataSelectorMatcherMock.filterNamespaces(any(), any())).thenReturn(Set.of("stateDescription"));
        when(metadataRegistryMock.get(any())).thenAnswer(
                invocation -> new Metadata(invocation.getArgument(0), "", Map.of("pattern", METADATA_PATTERN)));
        when(dtoMapperMock.limitToFields(any(), any())).thenAnswer(invocation -> invocation.getArgument(0));
        when(uriInfoMock.getBaseUriBuilder()).thenAnswer(invocation -> UriBuilder.fromPath("/rest"));
        return item;
    }

    private String getItemByName(String itemName, boolean admin) throws IOException {
        when(securityContextMock.isUserInRole(Role.ADMIN)).thenReturn(admin);
        Response response = itemResource.getItemByName(uriInfoMock, httpHeadersMock, null, null, true, true, itemName,
                securityContextMock);
        assertEquals(200, response.getStatus());
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ((StreamingOutput) response.getEntity()).write(out);
        return out.toString(StandardCharsets.UTF_8);
    }

    private String getSemanticItem(boolean admin) throws IOException {
        when(securityContextMock.isUserInRole(Role.ADMIN)).thenReturn(admin);
        Response response = itemResource.getSemanticItem(uriInfoMock, httpHeadersMock, null, PARCEL_ITEM_NAME,
                "Equipment", securityContextMock);
        assertEquals(200, response.getStatus());
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ((StreamingOutput) response.getEntity()).write(out);
        return out.toString(StandardCharsets.UTF_8);
    }

    private String getItems(boolean admin, boolean staticDataOnly, boolean parents) throws IOException {
        when(securityContextMock.isUserInRole(Role.ADMIN)).thenReturn(admin);
        Response response = itemResource.getItems(uriInfoMock, httpHeadersMock, requestMock, null, null, null, null,
                false, parents, null, staticDataOnly, securityContextMock);
        assertEquals(200, response.getStatus());
        try (InputStream entity = (InputStream) response.getEntity()) {
            return new String(entity.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    // --- Role-based access control ---

    private static String textOf(Response response) {
        return response.hasEntity() ? response.getEntity().toString() : "";
    }

    private void permitOnly(ItemAction action, String... itemNames) {
        when(authorizationServiceMock.isEnabled()).thenReturn(true);
        when(authorizationServiceMock.hasPermission(any(), any(), any(), any()))
                .thenAnswer(i -> i.getArgument(1) == ResourceType.ITEM && action.implies(i.getArgument(3))
                        && Set.of(itemNames).contains(i.<String> getArgument(2)));
    }

    @Test
    public void unreadableItemLooksLikeMissingItem() {
        setUpItemWithInlineScript();
        permitOnly(ItemAction.COMMAND);

        List<Function<String, Response>> requests = List.of( //
                name -> itemResource.getPlainItemState(name, securityContextMock),
                name -> itemResource.getBinaryItemState(CHROME_IMAGE, name, securityContextMock),
                name -> itemResource.getItemNamespaces(name, null, securityContextMock),
                name -> itemResource.getItemByName(uriInfoMock, httpHeadersMock, null, null, true, true, name,
                        securityContextMock),
                name -> itemResource.postItemCommandPlain(null, name, "x", null, securityContextMock),
                name -> itemResource.postItemCommandJson(null, name, null, securityContextMock, VALUE),
                name -> itemResource.putItemStatePlain(null, null, name, "x", null, securityContextMock),
                name -> itemResource.putItemStateJson(null, null, null, name, securityContextMock, VALUE));
        for (Function<String, Response> request : requests) {
            Response hidden = request.apply(PARCEL_ITEM_NAME);
            Response missing = request.apply("Missing");
            assertEquals(404, hidden.getStatus());
            assertEquals(404, missing.getStatus());
            assertEquals(missing.getHeaders(), hidden.getHeaders());
            assertEquals(textOf(missing).replace("Missing", PARCEL_ITEM_NAME), textOf(hidden));
        }
        verify(eventPublisherMock, never()).post(any());
    }

    @Test
    public void readPermissionDoesNotAllowCommandsAndUpdates() {
        setUpItemWithInlineScript();
        permitOnly(ItemAction.READ, PARCEL_ITEM_NAME);

        assertEquals(200, itemResource.getPlainItemState(PARCEL_ITEM_NAME, securityContextMock).getStatus());
        assertEquals(403,
                itemResource.postItemCommandPlain(null, PARCEL_ITEM_NAME, "x", null, securityContextMock).getStatus());
        assertEquals(403,
                itemResource.postItemCommandJson(null, PARCEL_ITEM_NAME, null, securityContextMock, VALUE).getStatus());
        assertEquals(403, itemResource.putItemStateJson(null, null, null, PARCEL_ITEM_NAME, securityContextMock, VALUE)
                .getStatus());
        assertEquals(403, itemResource.putItemStatePlain(null, null, PARCEL_ITEM_NAME, "x", null, securityContextMock)
                .getStatus());
        verify(eventPublisherMock, never()).post(any());
    }

    @Test
    public void commandPermissionAllowsCommandsAndUpdates() {
        setUpItemWithInlineScript();
        permitOnly(ItemAction.COMMAND, PARCEL_ITEM_NAME);

        assertEquals(200,
                itemResource.postItemCommandPlain(null, PARCEL_ITEM_NAME, "x", null, securityContextMock).getStatus());
        assertEquals(202, itemResource.putItemStatePlain(null, null, PARCEL_ITEM_NAME, "x", null, securityContextMock)
                .getStatus());
        verify(eventPublisherMock, times(2)).post(any());
    }

    @Test
    public void membersAndParentsWithoutPermissionAreLeftOut() throws IOException {
        setUpItemWithInlineScript();

        permitOnly(ItemAction.READ, PARCELS_GROUP_NAME);
        assertThat(getItemByName(PARCELS_GROUP_NAME, false), containsString("\"members\":[]"));
        assertThat(getItems(false, false, false), is("[]"));

        permitOnly(ItemAction.READ, PARCEL_ITEM_NAME);
        assertThat(getItemByName(PARCEL_ITEM_NAME, false), containsString("\"parents\":[]"));
    }

    @Test
    public void nestedMembersAreCheckedEach() throws IOException {
        StringItem item = setUpItemWithInlineScript();
        GroupItem house = new GroupItem("House");
        GroupItem garage = new GroupItem("Garage");
        house.addMember(Objects.requireNonNull((GroupItem) itemRegistryMock.get(PARCELS_GROUP_NAME)));
        house.addMember(garage);
        garage.addMember(new StringItem("Safe"));
        when(itemRegistryMock.get("House")).thenReturn(house);

        permitOnly(ItemAction.READ, "House", PARCELS_GROUP_NAME, item.getName(), "Safe");
        // the safe is only reachable through the garage, whose name must not be told
        assertThat(getItemByName("House", false), allOf(containsString(PARCELS_GROUP_NAME),
                containsString(PARCEL_ITEM_NAME), not(containsString("Garage")), not(containsString("Safe"))));
    }

    @Test
    public void namesOfUnreadableItemsAreLeftOut() throws IOException {
        setUpItemWithInlineScript();
        when(metadataSelectorMatcherMock.filterNamespaces(any(), any())).thenReturn(Set.of("semantics"));
        when(metadataRegistryMock.get(any())).thenAnswer(i -> new Metadata(i.getArgument(0), "Point",
                Map.of("isPointOf", PARCELS_GROUP_NAME, "relatesTo", "Property_Opening")));

        assertThat(getItemByName(PARCEL_ITEM_NAME, false), containsString("\"isPointOf\":\"Parcels\""));
        permitOnly(ItemAction.READ, PARCEL_ITEM_NAME);
        for (String json : List.of(getItemByName(PARCEL_ITEM_NAME, false), getItems(false, false, true),
                getItems(false, true, false))) {
            assertThat(json, allOf(containsString(PARCEL_ITEM_NAME), containsString("Property_Opening"),
                    not(containsString(PARCELS_GROUP_NAME))));
        }

        permitOnly(ItemAction.READ, PARCEL_ITEM_NAME, PARCELS_GROUP_NAME);
        assertThat(getItemByName(PARCEL_ITEM_NAME, false),
                allOf(containsString("\"groupNames\":[\"Parcels\"]"), containsString("\"isPointOf\":\"Parcels\"")));
    }

    @Test
    public void semanticItemIsTheNextReadableOne() throws IOException {
        StringItem item = setUpItemWithInlineScript();
        GroupItem hidden = new GroupItem("Hidden");
        GroupItem parcels = Objects.requireNonNull((GroupItem) itemRegistryMock.get(PARCELS_GROUP_NAME));
        item.removeGroupName(PARCELS_GROUP_NAME);
        item.addGroupNames("Hidden", PARCELS_GROUP_NAME);
        when(itemRegistryMock.get("Hidden")).thenReturn(hidden);
        hidden.addTag(EQUIPMENT_TAG);
        parcels.addTag(EQUIPMENT_TAG);
        doReturn(Equipment.class).when(semanticTagRegistryMock).getTagClassById("Equipment");
        SemanticTags.addTagSet(EQUIPMENT_TAG, Equipment.class);
        try {
            assertThat(getSemanticItem(false), containsString("Hidden"));

            permitOnly(ItemAction.READ, PARCEL_ITEM_NAME, PARCELS_GROUP_NAME);
            assertThat(getSemanticItem(false), containsString(PARCELS_GROUP_NAME));

            permitOnly(ItemAction.READ, PARCEL_ITEM_NAME);
            assertEquals(404, itemResource.getSemanticItem(uriInfoMock, httpHeadersMock, null, PARCEL_ITEM_NAME,
                    "Equipment", securityContextMock).getStatus());
        } finally {
            SemanticTags.removeTagSet(EQUIPMENT_TAG, Equipment.class);
        }
    }

    @Test
    public void staticListIsFilteredAndNotCached() throws IOException {
        setUpItemWithInlineScript();
        // a client may still have the full list from before permissions were enabled
        getItems(false, true, false);
        when(requestMock.evaluatePreconditions(any(Date.class))).thenReturn(Response.notModified());

        permitOnly(ItemAction.READ);
        assertThat(getItems(false, true, false), is("[]"));
    }

    @Test
    public void everyMethodForUsersIsAnnotated() {
        for (Method method : ItemResource.class.getMethods()) {
            RolesAllowed roles = method.getAnnotation(RolesAllowed.class);
            if (roles != null && List.of(roles.value()).contains(Role.USER)) {
                assertNotNull(method.getAnnotation(PermissionChecked.class), method.getName());
            }
        }
    }
}
