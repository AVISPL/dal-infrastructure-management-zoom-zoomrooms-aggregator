/* Copyright (c) 2026 AVI-SPL Inc. All Rights Reserved. */
package com.avispl.symphony.dal.monitoring.zoom.api;

import com.avispl.symphony.dal.monitoring.zoom.state.MetricsLimit;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;

/**
 * ZoomApi
 * <p>
 * The Zoom REST API v2 as the cloud adapter uses it. Paths are relative to {@code /v2/}. A refused login is a
 * {@link javax.security.auth.login.FailedLoginException}, an unreachable API a
 * {@link com.avispl.symphony.api.dal.error.ResourceNotReachableException}, any other HTTP failure a
 * {@link com.avispl.symphony.api.dal.error.CommandFailureException}.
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
     * Every page of a paginated GET ({@code next_page_token}), the items of {@code itemsField} of each page in order.
     */
    ArrayNode getAll(String path, String itemsField) throws Exception;

    /**
     * One PATCH with a JSON body.
     */
    void patch(String path, Object body) throws Exception;

    /**
     * The Dashboard API budget the last metrics response told, {@code null} if no metrics response came through this object.
     */
    MetricsLimit metricsLimit();
}
