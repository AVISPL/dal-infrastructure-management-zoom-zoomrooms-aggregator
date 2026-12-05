/* Copyright (c) 2026 AVI-SPL Inc. All Rights Reserved. */
package com.avispl.symphony.dal.monitoring.zoom.api;

import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;

/**
 * ApiUsage
 * <p>
 * What a {@link ZoomApi} object has sent to Zoom so far, per rate-limit category, and how long it spent in HTTP calls (summed over
 * threads, so it can exceed the wall time).
 *
 * @param categories the categories that sent at least one request
 * @param lowestDashboardRemaining the lowest X-RateLimit-Remaining of the Dashboard (HEAVY and RESOURCE_INTENSIVE) responses; {@code null}
 *         when none told it
 * @author Mykola.Matsishin / Symphony Dev Team<br>
 * Created on 2026-12-05
 * @since 0.1.0
 */
public record ApiUsage(Map<Category, CategoryUsage> categories, long networkMillis, Integer lowestDashboardRemaining) {

    public ApiUsage {
        // in the enum's order, so the poll's log line reads the same every time
        Map<Category, CategoryUsage> copy = new EnumMap<>(Category.class);
        copy.putAll(categories);
        categories = Collections.unmodifiableMap(copy);
    }

    /**
     * Requests sent in {@code category}.
     */
    public int requests(Category category) {
        CategoryUsage usage = categories.get(category);
        return usage == null ? 0 : usage.requests();
    }

    /**
     * Zoom's rate-limit categories as the adapter's requests fall into them.
     */
    public enum Category {
        LIGHT, MEDIUM, HEAVY, RESOURCE_INTENSIVE, TOKEN;

        /**
         * The category of a request path, relative ({@code users/…}) or absolute ({@code /v2/users/…}), with or without the query.
         */
        public static Category of(String path) {
            String bare = "/" + path.split("\\?", 2)[0];
            if (bare.endsWith("/oauth/token")) {
                return TOKEN;
            }
            if (bare.contains("/users/")) {
                return LIGHT;
            }
            if (bare.endsWith("/metrics/zoomrooms")) {
                return RESOURCE_INTENSIVE;
            }
            if (bare.contains("/metrics/zoomrooms/")) {
                return HEAVY;
            }
            return MEDIUM;
        }
    }

    /**
     * @param rateLimited HTTP 429 answers
     * @param headers per header, the last value a response of the category carried; {@code null} before the first response
     */
    public record CategoryUsage(int requests, int rateLimited, RateLimitHeaders headers) {
    }

    /**
     * Zoom's rate-limit headers as they came, {@code null} when absent.
     */
    public record RateLimitHeaders(String category, String type, String limit, String remaining, String retryAfter) {

        /**
         * These headers, each absent one taken from {@code older}.
         */
        RateLimitHeaders over(RateLimitHeaders older) {
            if (older == null) {
                return this;
            }
            return new RateLimitHeaders(or(category, older.category), or(type, older.type), or(limit, older.limit),
                    or(remaining, older.remaining), or(retryAfter, older.retryAfter));
        }

        private static String or(String value, String older) {
            return value == null ? older : value;
        }
    }
}
