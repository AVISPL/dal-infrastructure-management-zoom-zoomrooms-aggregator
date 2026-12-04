/* Copyright (c) 2026 AVI-SPL Inc. All Rights Reserved. */
package com.avispl.symphony.dal.monitoring.zoom.state;

/**
 * InCallOverride
 * <p>
 * A room's inCall as a meeting webhook reported it. It wins over the metrics' room status until metrics observed
 * {@link #SETTLE_MS} after the event arrive: Zoom's metrics lag behind its events.
 *
 * @param inCall the room's inCall
 * @param at epoch millis of the event
 * @author Mykola.Matsishin / Symphony Dev Team<br>
 * Created on 2026-12-04
 * @since 1.2.10
 */
public record InCallOverride(boolean inCall, long at) {

    /** Time Zoom's metrics are given to reflect a meeting start or end. */
    public static final long SETTLE_MS = 60_000L;

    /**
     * Whether it still holds over metrics observed at {@code metricsAt}; {@code null} means no metrics, so it holds.
     */
    public boolean holdsOver(Long metricsAt) {
        return metricsAt == null || metricsAt - at < SETTLE_MS;
    }
}
