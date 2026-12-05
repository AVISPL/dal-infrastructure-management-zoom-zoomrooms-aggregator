/* Copyright (c) 2026 AVI-SPL Inc. All Rights Reserved. */
package com.avispl.symphony.dal.monitoring.zoom.state;

import java.util.Map;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;

/**
 * BudgetBook
 * <p>
 * What the adapter knows of Zoom's rate limits between ticks, one record in the account cache: per bucket its mode, pace, the daily
 * remainder and blocks, and the degradation level the next tick works at. Written only by the account-level call, once, at its end; the
 * batch calls read it.
 *
 * @param level the degradation level, 0 (everything the settings ask for) to {@link #TOP_LEVEL}
 * @param othersPerMinute Dashboard requests per minute by the account's other applications, smoothed; {@code null} while unknown
 * @param steppedAt epoch millis the level last fell and the paces last recovered, at most once a cycle; 0 = never
 * @param buckets a bucket left out is {@link Mode#NORMAL} at full pace with nothing known
 * @param epoch the tick of the account-level call that wrote it: its batches' usage is folded in by the next one; 0 = none yet
 * @param metricsPages pages the metrics list had the last time it came, 0 while never seen: the forecast's count while none are cached
 * @author Mykola.Matsishin / Symphony Dev Team<br>
 * Created on 2026-12-05
 * @since 0.1.0
 */
public record BudgetBook(int level, Double othersPerMinute, long steppedAt, Map<Bucket, BucketState> buckets, long epoch, int metricsPages) {

    /** The highest degradation level: no metrics at all. */
    public static final int TOP_LEVEL = 4;

    /** No book yet: level 0, every bucket {@link Mode#NORMAL} at full pace, the remainder unknown. */
    public static final BudgetBook NONE = new BudgetBook(0, null, 0, Map.of(), 0, 0);

    private static final BucketState UNKNOWN = new BucketState(Mode.NORMAL, 1.0, null, null, null, 0);
    private static final Log logger = LogFactory.getLog(BudgetBook.class);

    public BudgetBook {
        buckets = buckets == null ? Map.of() : Map.copyOf(buckets);
    }

    /**
     * The book in the account cache; {@link #NONE} when there is none or it cannot be read, whether the value or the cache fails.
     */
    public static BudgetBook read(ZoomAccountState state) {
        try {
            BudgetBook book = state.read(ZoomAccountState.BUDGET, BudgetBook.class);
            return book == null ? NONE : book;
        } catch (RuntimeException e) {
            // e.g. written by another version during a rollout, or a cache read that timed out; the poll rewrites it
            logger.warn("Zoom budget book unreadable, starting a new one: " + e.getMessage());
            return NONE;
        }
    }

    /**
     * This book as written by the account-level call of tick {@code epoch}, which saw {@code metricsPages} metrics pages.
     */
    public BudgetBook withTick(long epoch, int metricsPages) {
        return new BudgetBook(level, othersPerMinute, steppedAt, buckets, epoch, metricsPages);
    }

    public BucketState bucket(Bucket bucket) {
        return buckets.getOrDefault(bucket, UNKNOWN);
    }

    /**
     * Whether {@code bucket} is exhausted and still blocked at {@code now}.
     */
    public boolean blocks(Bucket bucket, long now) {
        BucketState state = bucket(bucket);
        return state.mode() == Mode.EXHAUSTED && state.blockedUntil() > now;
    }

    /**
     * Zoom's rate-limit buckets as the adapter spends them: three paced per second, the metrics list per minute and the Dashboard
     * (metrics list and live meeting details) per day.
     */
    public enum Bucket {
        LIGHT, MEDIUM, HEAVY, RI_MINUTE, DASHBOARD_DAY
    }

    /**
     * What a bucket lets the adapter do.
     */
    public enum Mode {
        /** Everything due goes. */
        NORMAL,
        /** The forecast does not fit: the level goes up until it does. */
        ECONOMY,
        /** A per-second 429 slowed the pace down; it recovers by a tenth of the full pace per poll without one. */
        BACKOFF,
        /** Nothing that spends the bucket goes until {@link BucketState#blockedUntil()}. */
        EXHAUSTED
    }

    /**
     * @param pace multiplier of the bucket's full pace, 1.0 = full
     * @param remaining {@code DASHBOARD_DAY} only: the daily remainder, {@code null} while unknown
     * @param observedAt {@code DASHBOARD_DAY} only: epoch millis the remainder was seen (or the reset that set it)
     * @param limit {@code DASHBOARD_DAY} only: the daily limit, raised only when Zoom shows more
     * @param blockedUntil epoch millis, 0 = not blocked
     */
    public record BucketState(Mode mode, double pace, Integer remaining, Long observedAt, Integer limit, long blockedUntil) {
    }
}
