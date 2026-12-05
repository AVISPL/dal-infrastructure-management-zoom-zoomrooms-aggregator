/* Copyright (c) 2026 AVI-SPL Inc. All Rights Reserved. */
package com.avispl.symphony.dal.monitoring.zoom.poll;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

import org.junit.jupiter.api.Test;

import com.avispl.symphony.dal.monitoring.zoom.api.ApiUsage.Category;

/**
 * RateLimiterTest
 *
 * @author Mykola.Matsishin / Symphony Dev Team<br>
 * Created on 2026-12-05
 * @since 0.1.0
 */
class RateLimiterTest {

    private static final long MEDIUM_SPACING = 66_666_667L;
    private static final long LIGHT_SPACING = 45_454_545L;
    private static final long METRICS_SPACING = 8_571_428_571L;

    // any start: the limiter must not depend on where System.nanoTime() happens to be
    private long now = ThreadLocalRandom.current().nextLong(-1_000_000_000_000L, 1_000_000_000_000L);
    private final List<Long> waits = new ArrayList<>();
    private final RateLimiter limiter = new RateLimiter(() -> now, nanos -> {
        waits.add(nanos);
        now += nanos;
    });

    @Test
    void acquire_shouldSpaceRequestsUniformlyAtTheStartingPace() throws Exception {
        for (int i = 0; i < 3; i++) {
            limiter.acquire(Map.of(Category.MEDIUM, 1));
        }
        for (int i = 0; i < 2; i++) {
            limiter.acquire(Map.of(Category.LIGHT, 1));
        }
        limiter.acquire(Map.of(Category.HEAVY, 1));
        limiter.acquire(Map.of(Category.HEAVY, 1));

        assertEquals(List.of(MEDIUM_SPACING, MEDIUM_SPACING, LIGHT_SPACING, 142_857_143L), waits, "15/s, 22/s, 7/s; the first of each at once");
    }

    @Test
    void acquire_shouldAdmitSevenMetricsRequestsAtOnce_andTheNextOnesOneEverySeventhOfAMinuteAfterThatMinute() throws Exception {
        for (int i = 0; i < 7; i++) {
            limiter.acquire(Map.of(Category.RESOURCE_INTENSIVE, 1));
        }
        assertEquals(List.of(), waits, "a per-minute limit: the first seven of the call go at once");

        limiter.acquire(Map.of(Category.RESOURCE_INTENSIVE, 1));
        limiter.acquire(Map.of(Category.RESOURCE_INTENSIVE, 1));

        assertEquals(List.of(7 * METRICS_SPACING, METRICS_SPACING), waits, "the eighth a minute after the first");
    }

    @Test
    void acquire_shouldReserveASlotPerRequest_whenATaskMakesSeveral() throws Exception {
        limiter.acquire(Map.of(Category.MEDIUM, 3));
        limiter.acquire(Map.of(Category.MEDIUM, 1));

        assertEquals(List.of(3 * MEDIUM_SPACING), waits);
    }

    @Test
    void acquire_shouldWaitForTheSlowerCategory_whenATaskTouchesSeveral() throws Exception {
        limiter.acquire(Map.of(Category.LIGHT, 1, Category.MEDIUM, 1));
        limiter.acquire(Map.of(Category.LIGHT, 1, Category.MEDIUM, 1));
        limiter.acquire(Map.of(Category.LIGHT, 1));

        assertEquals(List.of(MEDIUM_SPACING, LIGHT_SPACING), waits, "the second task's light slot moved to its medium one");
    }

    @Test
    void acquire_shouldNotWait_whenTheTimeHasAlreadyPassed() throws Exception {
        limiter.acquire(Map.of(Category.MEDIUM, 1));
        now += MEDIUM_SPACING + 1;

        limiter.acquire(Map.of(Category.MEDIUM, 1));

        assertEquals(List.of(), waits);
    }

    @Test
    void acquire_shouldNeverWaitForTheToken() throws Exception {
        limiter.acquire(Map.of(Category.TOKEN, 1));
        limiter.acquire(Map.of(Category.TOKEN, 1));

        assertEquals(List.of(), waits);
    }

    @Test
    void backOff_shouldHalveThePaceOfTheCategoryOnly() throws Exception {
        limiter.acquire(Map.of(Category.MEDIUM, 1, Category.LIGHT, 1));

        limiter.backOff(Category.MEDIUM);
        limiter.acquire(Map.of(Category.MEDIUM, 1));
        limiter.acquire(Map.of(Category.MEDIUM, 1));
        limiter.acquire(Map.of(Category.LIGHT, 1));

        assertEquals(List.of(MEDIUM_SPACING, 2 * MEDIUM_SPACING), waits, "the slot already reserved stays; light is not slowed");
    }

    @Test
    void backOff_shouldNotGoBelowOneRequestPerSecond() throws Exception {
        for (int i = 0; i < 10; i++) {
            limiter.backOff(Category.MEDIUM);
            limiter.backOff(Category.RESOURCE_INTENSIVE);
        }

        limiter.acquire(Map.of(Category.MEDIUM, 1));
        limiter.acquire(Map.of(Category.MEDIUM, 1));
        for (int i = 0; i < 9; i++) {
            limiter.acquire(Map.of(Category.RESOURCE_INTENSIVE, 1));
        }

        assertEquals(List.of(1_000_000_000L, 7 * METRICS_SPACING, METRICS_SPACING), waits, "the metrics list was already slower than that");
    }

    @Test
    void acquire_shouldPaceAtTheStartingFraction_whenStartedSlower() throws Exception {
        RateLimiter slower = new RateLimiter(Map.of(Category.MEDIUM, 0.5), () -> now, nanos -> {
            waits.add(nanos);
            now += nanos;
        });

        slower.acquire(Map.of(Category.MEDIUM, 1));
        slower.acquire(Map.of(Category.MEDIUM, 1));
        slower.acquire(Map.of(Category.LIGHT, 1));
        slower.acquire(Map.of(Category.LIGHT, 1));

        assertEquals(List.of(2 * MEDIUM_SPACING, LIGHT_SPACING), waits, "half of 15/s; light at its full pace");
        assertEquals(0.5, slower.pace(Category.MEDIUM));
    }

    @Test
    void pace_shouldHalveWithEachBackOff_andStayFullWithout() {
        limiter.backOff(Category.MEDIUM);
        limiter.backOff(Category.MEDIUM);

        assertEquals(0.25, limiter.pace(Category.MEDIUM));
        assertEquals(1.0, limiter.pace(Category.LIGHT));
    }

    @Test
    void acquire_shouldRefuseWithoutWaitingOrReserving_whenTheSlotStartsAfterTheDeadline() throws Exception {
        limiter.deadline(MEDIUM_SPACING + 1);

        boolean first = limiter.acquire(Map.of(Category.MEDIUM, 1));
        boolean second = limiter.acquire(Map.of(Category.MEDIUM, 1));
        boolean third = limiter.acquire(Map.of(Category.MEDIUM, 1));
        boolean light = limiter.acquire(Map.of(Category.LIGHT, 1));

        assertTrue(first && second && light);
        assertFalse(third, "its slot starts two spacings in, after the deadline");
        assertEquals(List.of(MEDIUM_SPACING), waits, "no wait for the refused slot");
    }
}
