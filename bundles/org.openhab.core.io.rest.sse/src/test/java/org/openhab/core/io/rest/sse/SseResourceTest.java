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
package org.openhab.core.io.rest.sse;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.io.IOException;
import java.lang.reflect.Field;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.ArgumentMatcher;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.openhab.core.auth.Authentication;
import org.openhab.core.auth.AuthorizationService;
import org.openhab.core.auth.GenericUser;
import org.openhab.core.auth.Role;
import org.openhab.core.auth.User;
import org.openhab.core.auth.UserRegistry;
import org.openhab.core.events.AbstractEvent;
import org.openhab.core.events.Event;
import org.openhab.core.io.rest.sse.internal.SseItemStatesEventBuilder;
import org.openhab.core.io.rest.sse.internal.dto.EventDTO;
import org.openhab.core.items.events.ItemEventFactory;
import org.openhab.core.items.events.ItemStateChangedEvent;
import org.openhab.core.items.events.ItemStateEvent;
import org.openhab.core.library.items.SwitchItem;
import org.openhab.core.library.types.DecimalType;
import org.openhab.core.library.types.OnOffType;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.SecurityContext;
import jakarta.ws.rs.sse.OutboundSseEvent;
import jakarta.ws.rs.sse.Sse;
import jakarta.ws.rs.sse.SseEventSink;

/**
 * Tests which events {@link SseResource} sends to clients of {@code /rest/events}.
 *
 * @author Dan Cunningham - Initial contribution
 * @author Kai Kreuzer - Add test for topic filters with many wildcards
 * @author Holger Friedrich - Add tests for the response not being committed by the resource
 */
@NonNullByDefault
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
public class SseResourceTest {

    private static final long TIMEOUT_MILLIS = 10000;
    private static final String THING_ADDED_EVENT = "ThingAddedEvent";
    private static final String MESSAGE_ADDED_EVENT = "ConversationMessageAddedEvent";

    private @Mock @NonNullByDefault({}) AuthorizationService authorizationServiceMock;
    private @Mock @NonNullByDefault({}) UserRegistry userRegistryMock;
    private @Mock @NonNullByDefault({}) SseItemStatesEventBuilder itemStatesEventBuilder;
    private @Mock @NonNullByDefault({}) Sse sse;
    private @Mock @NonNullByDefault({}) HttpServletRequest request;
    private @Mock @NonNullByDefault({}) HttpServletResponse response;
    private @Mock @NonNullByDefault({}) SecurityContext securityContext;
    private @Mock @NonNullByDefault({}) SseEventSink sink;
    private @Mock @NonNullByDefault({}) SseEventSink otherSink;

    private @NonNullByDefault({}) SseResource sseResource;

    @BeforeEach
    public void setup() throws ReflectiveOperationException {
        when(sse.newEventBuilder()).thenAnswer(invocation -> newEventBuilder());
        when(sink.send(any())).thenReturn(CompletableFuture.completedFuture(null));

        sseResource = new SseResource(itemStatesEventBuilder, authorizationServiceMock, userRegistryMock);
        // Jersey sets this field, and the resource has no other way to set it.
        Field sseField = SseResource.class.getDeclaredField("sse");
        sseField.setAccessible(true);
        sseField.set(sseResource, sse);
    }

    @AfterEach
    public void tearDown() {
        sseResource.deactivate();
    }

    @Test
    public void listenSendsCommentInsteadOfCommittingResponse() throws IOException {
        listen(false);

        // Committing the response from the resource method would drop headers added later by response filters (CORS).
        verify(response, never()).flushBuffer();
        verify(sink).send(argThat(event -> event.getComment() != null));
    }

    @Test
    public void getStateEventsDoesNotCommitResponse() throws IOException {
        sseResource.getStateEvents(sink, request, response, securityContext);

        verify(response, never()).flushBuffer();
        verify(sink, timeout(TIMEOUT_MILLIS)).send(any());
    }

    @Test
    public void userDoesNotReceiveThingConfiguration() {
        listen(false);

        sseResource.broadcast(event(THING_ADDED_EVENT, "openhab/things/test:thing:1/added",
                "{\"configuration\":{\"password\":\"secret\"}}"));
        sseResource.broadcast(ItemEventFactory.createStateEvent("item", DecimalType.ZERO, null));

        // Events are sent one after the other, so the Thing event was handled once the state event is sent.
        verify(sink, timeout(TIMEOUT_MILLIS)).send(argThat(hasType(ItemStateEvent.TYPE)));
        verify(sink, never()).send(argThat(hasType(THING_ADDED_EVENT)));
    }

    @Test
    public void userDoesNotReceiveUnknownEventTypes() {
        listen(false);

        sseResource.broadcast(event("SomeFutureEvent", "openhab/future/1/added", "{}"));
        sseResource.broadcast(ItemEventFactory.createStateEvent("item", DecimalType.ZERO, null));

        verify(sink, timeout(TIMEOUT_MILLIS)).send(argThat(hasType(ItemStateEvent.TYPE)));
        verify(sink, never()).send(argThat(hasType("SomeFutureEvent")));
    }

    @Test
    public void userReceivesOnlyEventsOfOwnConversation() {
        listen(false, "alice");

        sseResource.broadcast(event(MESSAGE_ADDED_EVENT, "openhab/conversations/bob-chat/messageadded",
                "{\"conversationId\":\"bob-chat\",\"owner\":\"user:bob\",\"text\":\"secret\"}"));
        sseResource.broadcast(event(MESSAGE_ADDED_EVENT, "openhab/conversations/alice-chat/messageadded",
                "{\"conversationId\":\"alice-chat\",\"owner\":\"user:alice\",\"text\":\"hello\"}"));

        verify(sink, timeout(TIMEOUT_MILLIS)).send(argThat(hasTopic("openhab/conversations/alice-chat/messageadded")));
        verify(sink, never()).send(argThat(hasTopic("openhab/conversations/bob-chat/messageadded")));
    }

    @Test
    public void clientWithoutCredentialsReceivesOnlyEventsOfConversationsWithoutCredentials() {
        listen(false, null);

        sseResource.broadcast(event(MESSAGE_ADDED_EVENT, "openhab/conversations/alice-chat/messageadded",
                "{\"conversationId\":\"alice-chat\",\"owner\":\"user:alice\",\"text\":\"secret\"}"));
        sseResource.broadcast(event(MESSAGE_ADDED_EVENT, "openhab/conversations/visitor-chat/messageadded",
                "{\"conversationId\":\"visitor-chat\",\"owner\":\"anonymous\",\"text\":\"hello\"}"));

        verify(sink, timeout(TIMEOUT_MILLIS))
                .send(argThat(hasTopic("openhab/conversations/visitor-chat/messageadded")));
        verify(sink, never()).send(argThat(hasTopic("openhab/conversations/alice-chat/messageadded")));
    }

    @Test
    public void adminReceivesThingConfiguration() {
        listen(true);

        sseResource.broadcast(event(THING_ADDED_EVENT, "openhab/things/test:thing:1/added",
                "{\"configuration\":{\"password\":\"secret\"}}"));

        verify(sink, timeout(TIMEOUT_MILLIS)).send(argThat(hasType(THING_ADDED_EVENT)));
    }

    @Test
    public void topicFilterWithManyWildcardsDoesNotHoldUpOtherClients() {
        when(otherSink.send(any())).thenReturn(CompletableFuture.completedFuture(null));
        // a regular expression converted from this filter would take practically forever to fail on any topic
        sseResource.listen(sink, request, response, securityContext, "*".repeat(28) + "-");
        sseResource.listen(otherSink, request, response, securityContext, "openhab/items/*/statechanged");

        sseResource.broadcast(ItemEventFactory.createStateEvent("Kitchen_Light", DecimalType.ZERO, null));
        sseResource.broadcast(ItemEventFactory.createStateChangedEvent("Kitchen_Light", DecimalType.ZERO,
                new DecimalType(1), null, null));

        // Events are sent one after the other, so the first event was handled once the second one is sent.
        verify(otherSink, timeout(TIMEOUT_MILLIS)).send(argThat(hasType(ItemStateChangedEvent.TYPE)));
        verify(sink, never()).send(argThat(hasType(ItemStateEvent.TYPE)));
        verify(sink, never()).send(argThat(hasType(ItemStateChangedEvent.TYPE)));
    }

    private void listen(boolean admin) {
        listen(admin, null);
    }

    private void listen(boolean admin, @Nullable String userName) {
        when(securityContext.isUserInRole(Role.ADMIN)).thenReturn(admin);
        when(securityContext.getUserPrincipal()).thenReturn(userName != null ? new GenericUser(userName) : null);
        sseResource.listen(sink, request, response, securityContext, "openhab/*");
    }

    private static Event event(String type, String topic, String payload) {
        return new AbstractEvent(topic, payload, null) {
            @Override
            public String getType() {
                return type;
            }
        };
    }

    private static ArgumentMatcher<OutboundSseEvent> hasType(String type) {
        return event -> event.getData() instanceof EventDTO eventDTO && type.equals(eventDTO.type);
    }

    private static ArgumentMatcher<OutboundSseEvent> hasTopic(String topic) {
        return event -> event.getData() instanceof EventDTO eventDTO && topic.equals(eventDTO.topic);
    }

    /**
     * Returns a builder whose events only carry their data and comment. It is called from the threads of the resource,
     * so it uses default answers instead of stubbing.
     */
    private static OutboundSseEvent.Builder newEventBuilder() {
        AtomicReference<@Nullable Object> data = new AtomicReference<>();
        AtomicReference<@Nullable Object> comment = new AtomicReference<>();
        OutboundSseEvent event = mock(OutboundSseEvent.class, invocation -> switch (invocation.getMethod().getName()) {
            case "getData" -> data.get();
            case "getComment" -> comment.get();
            default -> RETURNS_DEFAULTS.answer(invocation);
        });
        return mock(OutboundSseEvent.Builder.class, invocation -> {
            String method = invocation.getMethod().getName();
            Object[] arguments = invocation.getArguments();
            if ("data".equals(method)) {
                data.set(arguments[arguments.length - 1]);
            } else if ("comment".equals(method)) {
                comment.set(arguments[0]);
            }
            return "build".equals(method) ? event : invocation.getMock();
        });
    }

    // --- Role-based access control ---

    // The resource reads these in its own thread. They are changed instead of the mocks, as Mockito does not support
    // stubbing a mock while another thread uses it.
    private final Set<String> readableItems = ConcurrentHashMap.newKeySet();
    private final AtomicReference<@Nullable User> currentUser = new AtomicReference<>();

    private void connectWithRoles(String... roles) {
        when(securityContext.getUserPrincipal()).thenReturn(new GenericUser("alice", Set.of(roles)));
        setCurrentRoles(roles);
        when(userRegistryMock.get("alice")).thenAnswer(i -> currentUser.get());
        readableItems.add("Lamp");
        when(authorizationServiceMock.isEnabled()).thenReturn(true);
        when(authorizationServiceMock.hasPermission(any(), any(), any(), any()))
                .thenAnswer(i -> i.<Authentication> getArgument(0).getRoles().contains("kid")
                        && readableItems.contains(i.getArgument(2)));
    }

    private void setCurrentRoles(String... roles) {
        currentUser.set(new GenericUser("alice", Set.of(roles)));
    }

    @Test
    public void onlyEventsOfReadableItemsAreSent() {
        connectWithRoles("kid");
        sseResource.listen(sink, request, response, securityContext, "*");
        clearInvocations(sink); // the comment that opens the stream

        sseResource.broadcast(ItemEventFactory.createCommandEvent("Alarm", OnOffType.OFF, null));
        sseResource.broadcast(ItemEventFactory.createAddedEvent(new SwitchItem("Alarm")));
        sseResource.broadcast(event("PlayURLEvent", "openhab/webaudio/playurl", "{}"));
        sseResource.broadcast(ItemEventFactory.createStateEvent("Lamp", OnOffType.ON, null));

        verify(sink, timeout(TIMEOUT_MILLIS)).send(argThat(hasType(ItemStateEvent.TYPE)));
        verify(sink, times(1)).send(any());
    }

    private int track(boolean onlyPermitted, String... itemNames) {
        ArgumentCaptor<OutboundSseEvent> ready = ArgumentCaptor.forClass(OutboundSseEvent.class);
        sseResource.getStateEvents(sink, request, response, securityContext);
        verify(sink).send(ready.capture());
        String connectionId = (String) ready.getValue().getData();
        return ((Response) sseResource.updateTrackedItems(connectionId, onlyPermitted, Set.of(itemNames))).getStatus();
    }

    @Test
    public void trackingUnreadableItemsIsRejected() {
        connectWithRoles("kid");
        assertEquals(403, track(false, "Lamp", "Alarm"));
        verify(itemStatesEventBuilder, never()).buildEvent(any(), any());
    }

    @Test
    public void trackingLeavesOutUnreadableItemsOnRequest() {
        connectWithRoles("kid");
        assertEquals(200, track(true, "Lamp", "Alarm"));
        verify(itemStatesEventBuilder).buildEvent(any(), eq(Set.of("Lamp")));
    }

    @Test
    public void itemThatBecomesReadableLaterStaysTracked() {
        OutboundSseEvent stateEvent = mock(OutboundSseEvent.class);
        when(itemStatesEventBuilder.buildEvent(any(), eq(Set.of("Alarm")))).thenReturn(stateEvent);
        connectWithRoles("kid");
        track(true, "Lamp", "Alarm");
        clearInvocations(itemStatesEventBuilder);

        sseResource
                .broadcast(ItemEventFactory.createStateChangedEvent("Alarm", OnOffType.ON, OnOffType.OFF, null, null));
        sseResource
                .broadcast(ItemEventFactory.createStateChangedEvent("Lamp", OnOffType.ON, OnOffType.OFF, null, null));
        verify(itemStatesEventBuilder, timeout(TIMEOUT_MILLIS).times(1)).buildEvent(any(), eq(Set.of("Lamp")));
        verify(sink, never()).send(stateEvent);

        readableItems.add("Alarm");
        sseResource
                .broadcast(ItemEventFactory.createStateChangedEvent("Alarm", OnOffType.OFF, OnOffType.ON, null, null));
        verify(sink, timeout(TIMEOUT_MILLIS)).send(stateEvent);
    }

    @Test
    public void eachClientReceivesWhatItMaySee() {
        when(otherSink.send(any())).thenReturn(CompletableFuture.completedFuture(null));
        connectWithRoles("kid");
        sseResource.listen(sink, request, response, securityContext, "openhab/items/*");
        when(securityContext.isUserInRole(Role.ADMIN)).thenReturn(true);
        sseResource.listen(otherSink, request, response, securityContext, "openhab/items/*");
        clearInvocations(sink, otherSink); // the comment that opens the stream

        sseResource.broadcast(ItemEventFactory.createGroupStateChangedEvent("Lamp", "Alarm", OnOffType.ON,
                OnOffType.OFF, null, null));

        verify(sink, timeout(TIMEOUT_MILLIS)).send(argThat(hasTopic("openhab/items/Lamp/statechanged")));
        verify(otherSink, timeout(TIMEOUT_MILLIS)).send(argThat(hasTopic("openhab/items/Lamp/Alarm/statechanged")));
        verify(sink, times(1)).send(any());
        verify(otherSink, times(1)).send(any());
    }

    @Test
    public void connectionsAreClosedWhenTheirRoleIsTakenAway() {
        connectWithRoles("kid");
        sseResource.listen(sink, request, response, securityContext, "*");
        when(otherSink.send(any())).thenReturn(CompletableFuture.completedFuture(null));
        sseResource.getStateEvents(otherSink, request, response, securityContext);
        Event event = ItemEventFactory.createStateEvent("Lamp", OnOffType.ON, null);

        setCurrentRoles("kid", "other");
        sseResource.broadcast(event);
        verify(sink, timeout(TIMEOUT_MILLIS)).send(argThat(hasType(ItemStateEvent.TYPE)));
        verify(sink, never()).close();

        setCurrentRoles("other");
        sseResource.broadcast(event);
        verify(sink, timeout(TIMEOUT_MILLIS)).close();
        verify(otherSink, timeout(TIMEOUT_MILLIS)).close();
        verify(sink, times(1)).send(argThat(hasType(ItemStateEvent.TYPE)));
    }

    @Test
    public void outdatedConnectionCannotTrackItems() {
        connectWithRoles("kid");
        sseResource.getStateEvents(sink, request, response, securityContext);
        ArgumentCaptor<OutboundSseEvent> ready = ArgumentCaptor.forClass(OutboundSseEvent.class);
        verify(sink).send(ready.capture());

        when(authorizationServiceMock.isEnabled()).thenReturn(false);
        Response result = (Response) sseResource.updateTrackedItems((String) ready.getValue().getData(), true,
                Set.of("Lamp"));
        assertEquals(404, result.getStatus());
        verify(sink).close();
    }
}
