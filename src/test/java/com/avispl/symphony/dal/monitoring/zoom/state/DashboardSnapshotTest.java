/* Copyright (c) 2026 AVI-SPL Inc. All Rights Reserved. */
package com.avispl.symphony.dal.monitoring.zoom.state;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.concurrent.ThreadLocalRandom;

import org.junit.jupiter.api.Test;

/**
 * DashboardSnapshotTest
 *
 * @author Mykola.Matsishin / Symphony Dev Team<br>
 * Created on 2026-12-05
 * @since 0.1.0
 */
class DashboardSnapshotTest {

    private static final long MINUTE = 60_000L;

    private final int remaining = 10_000 + ThreadLocalRandom.current().nextInt(50_000);
    private final long now = System.currentTimeMillis();

    @Test
    void after_shouldMeasureZero_whenOwnRequestsExplainMoreThanTheDrop() {
        DashboardSnapshot previous = new DashboardSnapshot(remaining, now - 10 * MINUTE, null);

        DashboardSnapshot next = DashboardSnapshot.after(previous, remaining - 5, now, 20);

        assertEquals(0.0, next.othersPerMinute());
    }

    @Test
    void after_shouldKeepTheEstimate_whenNoTimePassedSinceThePreviousSnapshot() {
        DashboardSnapshot previous = new DashboardSnapshot(remaining, now, 4.0);

        DashboardSnapshot next = DashboardSnapshot.after(previous, remaining - 100, now, 1);

        assertEquals(new DashboardSnapshot(remaining - 100, now, 4.0), next);
    }

    @Test
    void after_shouldKeepTheEarlierEstimateAndStartFromTheNewRemainder_whenTheQuotaWasReset() {
        DashboardSnapshot previous = new DashboardSnapshot(100, now - 10 * MINUTE, 4.0);

        DashboardSnapshot next = DashboardSnapshot.after(previous, remaining, now, 1);

        assertEquals(new DashboardSnapshot(remaining, now, 4.0), next);
    }
}
