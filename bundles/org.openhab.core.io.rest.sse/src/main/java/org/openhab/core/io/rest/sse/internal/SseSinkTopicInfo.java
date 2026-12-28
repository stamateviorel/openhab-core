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
package org.openhab.core.io.rest.sse.internal;

import java.util.List;
import java.util.function.Predicate;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.auth.Authentication;
import org.openhab.core.auth.AuthorizationService;
import org.openhab.core.events.Event;
import org.openhab.core.io.rest.EventStreamAccess;
import org.openhab.core.io.rest.sse.internal.util.SseUtil;

/**
 * The specific information we need to hold for a SSE sink which subscribes to event topics.
 *
 * @author Markus Rathgeb - Initial contribution
 */
@NonNullByDefault
public class SseSinkTopicInfo {

    private final List<String> topicFilters;
    private final Authentication authentication;
    private final boolean admin;

    public SseSinkTopicInfo(String topicFilter, Authentication authentication, boolean admin) {
        this.topicFilters = SseUtil.splitTopicFilter(topicFilter);
        this.authentication = authentication;
        this.admin = admin;
    }

    public Authentication getAuthentication() {
        return authentication;
    }

    public static Predicate<SseSinkTopicInfo> matchesTopic(final String topic) {
        return info -> info.topicFilters.stream().anyMatch(filter -> SseUtil.matchesTopicFilter(filter, topic));
    }

    public static Predicate<SseSinkTopicInfo> mayReceive(final Event event,
            final AuthorizationService authorizationService) {
        return info -> EventStreamAccess.mayReceive(event, info.authentication, info.admin, authorizationService);
    }
}
