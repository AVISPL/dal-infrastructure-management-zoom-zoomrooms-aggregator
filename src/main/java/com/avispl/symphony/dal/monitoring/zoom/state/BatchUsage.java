/* Copyright (c) 2026 AVI-SPL Inc. All Rights Reserved. */
package com.avispl.symphony.dal.monitoring.zoom.state;

import java.util.Map;
import java.util.Set;

import com.avispl.symphony.dal.monitoring.zoom.api.ApiUsage.Category;

/**
 * BatchUsage
 * <p>
 * What one batch call of a tick spent and saw, under {@link ZoomAccountState#usage(long, int)}: written by that batch only, folded into the
 * {@link BudgetBook} by the next account-level call, which is the book's only writer.
 *
 * @param requests requests sent per category
 * @param rateLimited 429 answers per category
 * @param perSecond categories a per-second 429 slowed down
 * @param dashboardRemaining the lowest Dashboard remainder the batch was told, {@code null} when none
 * @param seenAt epoch millis the batch started: no remainder it was told is older, so one from before 00:00 UTC is never taken for the day after
 * @param blockedUntil epoch millis until which a Dashboard 429 blocks, 0 = none
 * @param errors room id to the room's error
 * @author Mykola.Matsishin / Symphony Dev Team<br>
 * Created on 2026-12-05
 * @since 0.1.0
 */
public record BatchUsage(Map<Category, Integer> requests, Map<Category, Integer> rateLimited, Set<Category> perSecond, Integer dashboardRemaining,
        long seenAt, long blockedUntil, Map<String, String> errors) {

    public BatchUsage {
        requests = requests == null ? Map.of() : Map.copyOf(requests);
        rateLimited = rateLimited == null ? Map.of() : Map.copyOf(rateLimited);
        perSecond = perSecond == null ? Set.of() : Set.copyOf(perSecond);
        errors = errors == null ? Map.of() : Map.copyOf(errors);
    }
}
