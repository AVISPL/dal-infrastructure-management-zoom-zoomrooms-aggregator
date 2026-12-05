/* Copyright (c) 2026 AVI-SPL Inc. All Rights Reserved. */
package com.avispl.symphony.dal.monitoring.zoom.api;

import com.avispl.symphony.dal.monitoring.zoom.state.MetricsLimit;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;

/**
 * ZoomApi
 * <p>
 * The Zoom REST API v2 as the cloud adapter uses it. Paths are relative to {@code /v2/}. A refused login is a
 * {@link javax.security.auth.login.FailedLoginException}, an unreachable API a
 * {@link com.avispl.symphony.api.dal.error.ResourceNotReachableException}, a 429 a {@link RateLimitedException}, any other HTTP failure a
 * {@link com.avispl.symphony.api.dal.error.CommandFailureException}. Nothing is retried and a request never renews a token it holds: that
 * is the caller's to decide, on the calling thread.
 *
 * @author Mykola.Matsishin / Symphony Dev Team<br>
 * Created on 2026-12-04
 * @since 0.1.0
 */
public interface ZoomApi {

    /**
     * One GET; {@code null} when Zoom answers 404 (no such data, e.g. a room without a user).
     */
    JsonNode get(String path) throws Exception;

    /**
     * Every page of a paginated GET ({@code next_page_token}), each page one {@link #get}, the items of {@code itemsField} of each page in
     * order.
     */
    default ArrayNode getAll(String path, String itemsField) throws Exception {
        ArrayNode items = JsonNodeFactory.instance.arrayNode();
        String nextPageToken = null;
        do {
            JsonNode page = get(nextPageToken == null ? path : path + "&next_page_token=" + nextPageToken);
            if (page == null) {
                break;
            }
            page.path(itemsField).forEach(items::add);
            nextPageToken = page.path("next_page_token").asText(null);
        } while (nextPageToken != null && !nextPageToken.isEmpty());
        return items;
    }

    /**
     * One PATCH with a JSON body.
     */
    void patch(String path, Object body) throws Exception;

    /**
     * Makes sure a fresh token is held: the account cache's, or a new one when that is missing or not fresh. Call it on the calling thread
     * before requests run on the work pool.
     */
    void token() throws Exception;

    /**
     * Requests a new token, after Zoom refused the one held.
     */
    void renewToken() throws Exception;

    /**
     * The Dashboard API budget the last metrics response told, {@code null} if no metrics response came through this object.
     */
    MetricsLimit metricsLimit();

    /**
     * What this object has sent so far; it is safe to call while requests run.
     */
    ApiUsage usage();
}
