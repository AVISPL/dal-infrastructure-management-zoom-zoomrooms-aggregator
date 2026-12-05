/* Copyright (c) 2026 AVI-SPL Inc. All Rights Reserved. */
package com.avispl.symphony.dal.monitoring.zoom.state;

/**
 * InCallOverride
 * <p>
 * A room's inCall as a meeting webhook reported it. It wins over the room status until a status (from the metrics or the rooms list)
 * observed {@link #SETTLE_MS} after the event arrives: Zoom's responses lag behind its events.
 *
 * @param inCall the room's inCall
 * @param at epoch millis of the event
 * @author Mykola.Matsishin / Symphony Dev Team<br>
 * Created on 2026-12-04
 * @since 0.1.0
 */
public record InCallOverride(boolean inCall, long at) {

    /** Time Zoom's responses are given to reflect a meeting start or end. */
    public static final long SETTLE_MS = 60_000L;

    /**
     * Whether it still holds over a room status observed at {@code statusAt}; {@code null} means no status to weigh, so it holds.
     */
    public boolean holdsOver(Long statusAt) {
        return statusAt == null || statusAt - at < SETTLE_MS;
    }
}
