/* Copyright (c) 2026 AVI-SPL Inc. All Rights Reserved. */
package com.avispl.symphony.dal.monitoring.zoom.state;

/**
 * DashboardSnapshot
 * <p>
 * A Dashboard API remainder, when it was seen, and the smoothed estimate of what the other applications of the Zoom account spend: the
 * daily quota is per account, shared by every app. The {@link BudgetBook} keeps all three between polls.
 *
 * @param remaining X-RateLimit-Remaining at the end of that poll
 * @param at epoch millis of the end of that poll
 * @param othersPerMinute Dashboard requests per minute by other applications, smoothed; {@code null} while there is no estimate
 * @author Mykola.Matsishin / Symphony Dev Team<br>
 * Created on 2026-12-05
 * @since 0.1.0
 */
public record DashboardSnapshot(int remaining, long at, Double othersPerMinute) {

    /** Weight of the newest measurement in the exponential moving average. */
    static final double ALPHA = 0.3;

    /**
     * The snapshot after a poll that made {@code own} Dashboard requests and saw {@code remaining} at {@code now}. Without a previous
     * snapshot, or when the remainder went up (the daily quota was reset at 00:00 UTC), there is no new measurement and the previous
     * estimate stays.
     */
    public static DashboardSnapshot after(DashboardSnapshot previous, int remaining, long now, int own) {
        if (previous == null) {
            return new DashboardSnapshot(remaining, now, null);
        }
        if (remaining > previous.remaining() || now <= previous.at()) {
            return new DashboardSnapshot(remaining, now, previous.othersPerMinute());
        }
        double others = Math.max(0, previous.remaining() - remaining - own) / ((now - previous.at()) / 60_000.0);
        Double smoothed = previous.othersPerMinute() == null ? others : ALPHA * others + (1 - ALPHA) * previous.othersPerMinute();
        return new DashboardSnapshot(remaining, now, smoothed);
    }
}
