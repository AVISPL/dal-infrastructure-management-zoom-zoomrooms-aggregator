/* Copyright (c) 2026 AVI-SPL Inc. All Rights Reserved. */
package com.avispl.symphony.dal.monitoring.zoom.poll;

import java.util.EnumMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

import com.avispl.symphony.dal.monitoring.zoom.api.ApiUsage.Category;

/**
 * RateLimiter
 * <p>
 * The pace of Zoom's rate-limit categories for one adapter call: a per-second category admits one request every {@code 1 / rate} seconds,
 * no bursts; the per-minute one (the metrics list) admits its minute's requests at once, then one every {@code 1 / rate} after that
 * minute. Full rates are Zoom's Pro plan, the lowest the adapter works on, with a 0.75 margin; a call may start slower, at the pace the
 * last poll ended with. Only the calling thread uses it: it is not thread-safe.
 *
 * @author Mykola.Matsishin / Symphony Dev Team<br>
 * Created on 2026-12-05
 * @since 0.1.0
 */
public class RateLimiter {

    /** Requests per second at full pace; the metrics list (RESOURCE_INTENSIVE) is limited per minute. The token has no pace. */
    private static final Map<Category, Double> FULL_RATES = Map.of(Category.LIGHT, 22.0, Category.MEDIUM, 15.0, Category.HEAVY, 7.0,
            Category.RESOURCE_INTENSIVE, 7.0 / 60);
    /** Requests a per-minute category admits at once at the start of a call. */
    private static final Map<Category, Integer> PER_MINUTE = Map.of(Category.RESOURCE_INTENSIVE, 7);
    private static final long SLOWEST_BACK_OFF_NANOS = TimeUnit.SECONDS.toNanos(1);

    private final LongSupplier clock;
    private final Sleeper sleeper;
    /** Nanoseconds between two requests of a paced category. */
    private final Map<Category, Long> spacing = new EnumMap<>(Category.class);
    /** Multiplier of a paced category's full rate, halved by each back-off; unlike the spacing, never held at one request per second. */
    private final Map<Category, Double> pace = new EnumMap<>(Category.class);
    /** When the next request of a category may go, on {@link #clock}. */
    private final Map<Category, Long> nextFree = new EnumMap<>(Category.class);
    /** What is left of a per-minute category's first minute. */
    private final Map<Category, Integer> firstMinuteLeft = new EnumMap<>(PER_MINUTE);
    /** On {@link #clock}, the time after which no slot starts; only meaningful with {@link #hasDeadline}. */
    private long deadline;
    private boolean hasDeadline;

    public RateLimiter() {
        this(Map.of());
    }

    /**
     * @param startingPace per category, the multiplier of its full rate to start at; a category left out starts at full pace
     */
    public RateLimiter(Map<Category, Double> startingPace) {
        this(startingPace, System::nanoTime, TimeUnit.NANOSECONDS::sleep);
    }

    /**
     * @param clock nanoseconds, as {@link System#nanoTime()}
     * @param sleeper how the calling thread waits
     */
    public RateLimiter(LongSupplier clock, Sleeper sleeper) {
        this(Map.of(), clock, sleeper);
    }

    /**
     * @param startingPace per category, the multiplier of its full rate to start at; never slower than one request per second
     */
    public RateLimiter(Map<Category, Double> startingPace, LongSupplier clock, Sleeper sleeper) {
        this.clock = clock;
        this.sleeper = sleeper;
        FULL_RATES.forEach((category, rate) -> {
            double multiplier = startingPace.getOrDefault(category, 1.0);
            long full = Math.round(TimeUnit.SECONDS.toNanos(1) / rate);
            pace.put(category, multiplier);
            spacing.put(category, Math.max(full, Math.min(Math.round(full / multiplier), SLOWEST_BACK_OFF_NANOS)));
        });
    }

    /**
     * From now on, refuses every slot that would start more than {@code nanosFromNow} later.
     */
    public void deadline(long nanosFromNow) {
        deadline = clock.getAsLong() + nanosFromNow;
        hasDeadline = true;
    }

    /**
     * Waits until a task making {@code requests} (per category) may start, and reserves a slot for each of them. A task touching several
     * categories starts at the latest of their slots.
     *
     * @return {@code false}, without waiting or reserving anything, when the slot would start after the {@link #deadline}
     */
    public boolean acquire(Map<Category, Integer> requests) throws InterruptedException {
        long now = clock.getAsLong();
        long latest = now;
        for (Map.Entry<Category, Integer> request : requests.entrySet()) {
            Long free = nextFree.get(request.getKey());
            if (!inFirstMinute(request.getKey(), request.getValue()) && free != null && free - latest > 0) {
                latest = free;
            }
        }
        long start = latest;
        if (hasDeadline && start - deadline > 0) {
            return false;
        }
        requests.forEach((category, count) -> {
            Long step = spacing.get(category);
            if (step == null) {
                return;
            }
            if (inFirstMinute(category, count)) {
                if (!nextFree.containsKey(category)) {
                    // the request after the first minute's goes a minute after the first
                    nextFree.put(category, start + firstMinuteLeft.get(category) * step);
                }
                firstMinuteLeft.merge(category, -count, Integer::sum);
            } else {
                nextFree.put(category, start + count * step);
            }
        });
        if (start - now > 0) {
            sleeper.sleep(start - now);
        }
        return true;
    }

    private boolean inFirstMinute(Category category, int count) {
        Integer left = firstMinuteLeft.get(category);
        return left != null && left >= count;
    }

    /**
     * After a per-second 429: halves the pace of {@code category} for the rest of the call, never below one request per second.
     */
    public void backOff(Category category) {
        spacing.computeIfPresent(category, (key, step) -> Math.max(step, Math.min(2 * step, SLOWEST_BACK_OFF_NANOS)));
        pace.computeIfPresent(category, (key, multiplier) -> multiplier / 2);
    }

    /**
     * The multiplier of {@code category}'s full rate the call has come to: where it started, halved by each back-off. 1.0 for a category
     * without a pace.
     */
    public double pace(Category category) {
        return pace.getOrDefault(category, 1.0);
    }

    /**
     * How the calling thread waits; replaced in tests.
     */
    public interface Sleeper {
        void sleep(long nanos) throws InterruptedException;
    }
}
