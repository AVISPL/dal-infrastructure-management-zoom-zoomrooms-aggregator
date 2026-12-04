/* Copyright (c) 2026 AVI-SPL Inc. All Rights Reserved. */
package com.avispl.symphony.dal.monitoring.zoom.state;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * CachedResponse
 * <p>
 * A Zoom response kept in the account cache: the raw body, when it came, and when it is due again. Mapping happens on read, so the cache
 * holds vendor data only and a mapping change applies to cached entries too.
 *
 * @param at epoch millis the response came
 * @param due epoch millis from which it is refreshed
 * @param body the response; {@code null} when Zoom has nothing (404, no devices)
 * @author Mykola.Matsishin / Symphony Dev Team<br>
 * Created on 2026-12-04
 * @since 1.2.10
 */
public record CachedResponse(long at, long due, JsonNode body) {

    /**
     * Whether it should be requested again at {@code now}.
     */
    public boolean isDue(long now) {
        return now >= due;
    }
}
