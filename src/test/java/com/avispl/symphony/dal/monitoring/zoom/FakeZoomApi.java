/* Copyright (c) 2026 AVI-SPL Inc. All Rights Reserved. */
package com.avispl.symphony.dal.monitoring.zoom;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

import com.avispl.symphony.dal.monitoring.zoom.api.ApiUsage;
import com.avispl.symphony.dal.monitoring.zoom.api.ZoomApi;
import com.avispl.symphony.dal.monitoring.zoom.state.MetricsLimit;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * FakeZoomApi
 * <p>
 * Zoom for tests: answers by the longest path prefix given to {@link #answer}, records every request, and fails a request nobody
 * answered. A token renewal is the request {@value #RENEWAL}, answered or failed like any other, and needs no answer to succeed; holding a
 * token asks nothing. Its usage counts the recorded requests by category, without 429s, headers or time, and tells the lowest Dashboard
 * remainder it was given; like the real client, one object is one adapter call.
 *
 * @author Mykola.Matsishin / Symphony Dev Team<br>
 * Created on 2026-12-04
 * @since 0.1.0
 */
public class FakeZoomApi implements ZoomApi {

    /** The request a token renewal records. */
    public static final String RENEWAL = "oauth/token";

    private static final ObjectMapper JSON = new ObjectMapper();

    private final Map<String, Object> answers = new ConcurrentHashMap<>();
    private final List<String> requests = new CopyOnWriteArrayList<>();
    private volatile MetricsLimit metricsLimit;
    private volatile Integer lowestDashboardRemaining;

    /**
     * Answers requests whose path starts with {@code prefix} with this JSON.
     */
    public FakeZoomApi answer(String prefix, String json) {
        try {
            answers.put(prefix, JSON.readTree(json));
        } catch (Exception e) {
            throw new IllegalArgumentException(json, e);
        }
        return this;
    }

    /**
     * Fails requests whose path starts with {@code prefix} with this exception.
     */
    public FakeZoomApi fail(String prefix, Exception failure) {
        answers.put(prefix, failure);
        return this;
    }

    /**
     * Sets what {@link #metricsLimit()} tells.
     */
    public void tellMetricsLimit(MetricsLimit metricsLimit) {
        this.metricsLimit = metricsLimit;
    }

    /**
     * Sets the lowest Dashboard remainder {@link #usage()} tells.
     */
    public void tellLowestDashboardRemaining(Integer remaining) {
        this.lowestDashboardRemaining = remaining;
    }

    /**
     * Every request so far, "PATCH " prefixed for patches.
     */
    public List<String> requests() {
        return requests;
    }

    /**
     * How many requests started with {@code prefix}.
     */
    public long count(String prefix) {
        return requests.stream().filter(request -> request.startsWith(prefix)).count();
    }

    @Override
    public JsonNode get(String path) throws Exception {
        requests.add(path);
        String match = null;
        for (String prefix : answers.keySet()) {
            if (path.startsWith(prefix) && (match == null || prefix.length() > match.length())) {
                match = prefix;
            }
        }
        if (match == null) {
            throw new IllegalStateException("unexpected request " + path);
        }
        Object answer = answers.get(match);
        if (answer instanceof Exception) {
            throw (Exception) answer;
        }
        return (JsonNode) answer;
    }

    @Override
    public void patch(String path, Object body) throws Exception {
        requests.add("PATCH " + path);
        Object answer = answers.get("PATCH " + path);
        if (answer instanceof Exception) {
            throw (Exception) answer;
        }
    }

    @Override
    public void token() {
        // a token is held from the start
    }

    @Override
    public void renewToken() throws Exception {
        requests.add(RENEWAL);
        if (answers.get(RENEWAL) instanceof Exception failure) {
            throw failure;
        }
    }

    @Override
    public MetricsLimit metricsLimit() {
        return metricsLimit;
    }

    @Override
    public ApiUsage usage() {
        Map<ApiUsage.Category, ApiUsage.CategoryUsage> categories = new EnumMap<>(ApiUsage.Category.class);
        for (String request : requests) {
            categories.merge(ApiUsage.Category.of(request.replace("PATCH ", "")), new ApiUsage.CategoryUsage(1, 0, null),
                    (counted, one) -> new ApiUsage.CategoryUsage(counted.requests() + 1, 0, null));
        }
        return new ApiUsage(categories, 0, lowestDashboardRemaining);
    }
}
