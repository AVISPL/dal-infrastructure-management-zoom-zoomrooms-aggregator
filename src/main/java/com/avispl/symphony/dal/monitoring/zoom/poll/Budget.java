/* Copyright (c) 2026 AVI-SPL Inc. All Rights Reserved. */
package com.avispl.symphony.dal.monitoring.zoom.poll;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.function.IntPredicate;
import java.util.function.ToDoubleFunction;
import java.util.stream.IntStream;

import com.avispl.symphony.dal.monitoring.zoom.ConnectionSettings;
import com.avispl.symphony.dal.monitoring.zoom.api.ApiUsage;
import com.avispl.symphony.dal.monitoring.zoom.api.ApiUsage.Category;
import com.avispl.symphony.dal.monitoring.zoom.state.BatchUsage;
import com.avispl.symphony.dal.monitoring.zoom.state.BudgetBook;
import com.avispl.symphony.dal.monitoring.zoom.state.BudgetBook.Bucket;
import com.avispl.symphony.dal.monitoring.zoom.state.BudgetBook.BucketState;
import com.avispl.symphony.dal.monitoring.zoom.state.BudgetBook.Mode;
import com.avispl.symphony.dal.monitoring.zoom.state.DashboardSnapshot;
import com.avispl.symphony.dal.monitoring.zoom.state.MetricsLimit;

/**
 * Budget
 * <p>
 * The arithmetic of the {@link BudgetBook}: from the last book and what one poll saw, the next book. Pure functions, every input passed
 * in, no clock of their own.
 * <p>
 * A paced bucket keeps the pace the limiter ended with after a per-second 429 ({@code BACKOFF}), else gains a tenth of its full pace per
 * cycle; it is {@code ECONOMY} while a tick at level 0 needs more than its pace allows in a tick. The Dashboard's daily bucket is
 * {@code EXHAUSTED} after a daily 429 or at a remainder of 0, {@code ECONOMY} while its forecast to the reset (00:00 UTC) does not fit in
 * what the reserve and the other applications leave, and from the reset until the level is back at 0. The level rises at once to the
 * lowest at which every forecast fits (4 while the Dashboard is exhausted) and falls one step per cycle. Falling and recovering take an
 * account-level call that counted the account's rooms, at least {@link #STEP_SHARE} of a cycle after the last step: early ticks a webhook
 * asks for come in between.
 *
 * @author Mykola.Matsishin / Symphony Dev Team<br>
 * Created on 2026-12-05
 * @since 0.1.0
 */
public final class Budget {

    /** Zoom Pro's daily Dashboard limit: the lowest, until a response shows more. */
    static final int STARTING_DAILY_LIMIT = 30_000;

    private static final double MARGIN = 0.75;
    private static final double DAILY_RESERVE = 0.1;
    private static final double RECOVERY = 0.1;
    /** The share of a cycle after which the next step may come: a scheduled poll ends up to a few seconds early, its length varies. */
    static final double STEP_SHARE = 0.9;
    private static final long METRICS_MINUTE_BLOCK_MILLIS = 60_000;
    private static final long DAY_MILLIS = Duration.ofDays(1).toMillis();
    /** The level from which the room group cooldowns are × 4. */
    private static final int SLOW_ROOMS_LEVEL = 3;
    private static final long SLOW_ROOMS_FACTOR = 4;
    /** Zoom Pro's requests per second of the paced buckets, before the margin. */
    private static final Map<Bucket, Double> RATES = Map.of(Bucket.LIGHT, 30.0, Bucket.MEDIUM, 20.0, Bucket.HEAVY, 10.0);
    private static final Map<Bucket, Category> PACED = Map.of(Bucket.LIGHT, Category.LIGHT, Bucket.MEDIUM, Category.MEDIUM, Bucket.HEAVY,
            Category.HEAVY);

    private Budget() {
    }

    /**
     * What one poll saw.
     *
     * @param pace the limiter's final multiplier per category
     * @param told the Dashboard budget the client was told, {@code null} without a Dashboard response
     * @param counted whether the poll got as far as counting its rooms; one that did not forecasts nothing
     * @param rooms the scoped rooms
     * @param roomsInMeeting the scoped rooms in a meeting; counted only while live meeting details are on
     * @param metricsPages pages of the metrics list, 0 when the metrics are off
     */
    public record Seen(ToDoubleFunction<Category> pace, ApiUsage usage, MetricsLimit told, boolean counted, int rooms, int roomsInMeeting,
            int metricsPages) {
    }

    /**
     * The pace per category the book's paced buckets are at, for the next poll's limiter.
     */
    public static Map<Category, Double> paces(BudgetBook book) {
        Map<Category, Double> paces = new EnumMap<>(Category.class);
        PACED.forEach((bucket, category) -> paces.put(category, book.bucket(bucket).pace()));
        return paces;
    }

    /**
     * The metrics cooldown at {@code level}: the setting up to level 1, at least 5 minutes at 2, at least 15 from 3. Level 4 requests no
     * metrics at all; that is the caller's to check.
     */
    public static long metricsCooldown(ConnectionSettings settings, int level) {
        long setting = settings.getLong("metricsRetrievalTimeout");
        if (level >= SLOW_ROOMS_LEVEL) {
            return Math.max(setting, Duration.ofMinutes(15).toMillis());
        }
        return level == 2 ? Math.max(setting, Duration.ofMinutes(5).toMillis()) : setting;
    }

    /**
     * A room group's cooldown at {@code level}: × 4 from level 3.
     */
    public static long roomCooldown(long setting, int level) {
        return level >= SLOW_ROOMS_LEVEL ? SLOW_ROOMS_FACTOR * setting : setting;
    }

    /**
     * The account-level call's own usage with that of the last tick's batches added: requests and 429s summed per category (its own
     * headers kept), the lowest Dashboard remainder told, a batch's only when seen since the last daily reset.
     */
    public static ApiUsage fold(ApiUsage own, List<BatchUsage> batches, long now) {
        Map<Category, ApiUsage.CategoryUsage> categories = new EnumMap<>(Category.class);
        categories.putAll(own.categories());
        Integer lowest = own.lowestDashboardRemaining();
        long lastReset = Instant.ofEpochMilli(now).atZone(ZoneOffset.UTC).toLocalDate().atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli();
        for (BatchUsage batch : batches) {
            for (Category category : Category.values()) {
                int requests = batch.requests().getOrDefault(category, 0);
                int limited = batch.rateLimited().getOrDefault(category, 0);
                if (requests > 0 || limited > 0) {
                    ApiUsage.CategoryUsage before = categories.get(category);
                    categories.put(category, before == null ? new ApiUsage.CategoryUsage(requests, limited, null)
                            : new ApiUsage.CategoryUsage(before.requests() + requests, before.rateLimited() + limited, before.headers()));
                }
            }
            if (batch.dashboardRemaining() != null && batch.seenAt() >= lastReset && (lowest == null || batch.dashboardRemaining() < lowest)) {
                lowest = batch.dashboardRemaining();
            }
        }
        return new ApiUsage(categories, own.networkMillis(), lowest);
    }

    /**
     * The pace a category ends the tick at: the account-level call's own when it backed off, else half the book's when a batch did; one
     * per-second 429 anywhere in the tick backs the bucket off once.
     */
    public static double pace(double own, double book, boolean batchBackedOff) {
        if (own < book) {
            return own;
        }
        return batchBackedOff ? book / 2 : own;
    }

    /**
     * Rooms the next tick's batches can poll within the paced buckets: per bucket, its budget for a tick at the book's pace less what the
     * account-level call spent in it, over a room's cost there with every collected group due (user: 1 light; devices: 1 medium;
     * settings: 2 medium); the lowest of them. With no group collected, {@code scopeSize}: a room costs nothing.
     *
     * @param own what the account-level call sent
     */
    public static int capacity(BudgetBook book, ApiUsage own, Duration tick, ConnectionSettings settings, int scopeSize) {
        Map<Bucket, Integer> cost = new EnumMap<>(Bucket.class);
        cost.put(Bucket.LIGHT, settings.collectsUserDetails() ? 1 : 0);
        cost.put(Bucket.MEDIUM, (settings.collectsRoomDevices() ? 1 : 0) + (settings.collectsRoomSettings() ? 2 : 0));
        int capacity = scopeSize;
        boolean costed = false;
        for (Map.Entry<Bucket, Integer> room : cost.entrySet()) {
            if (room.getValue() > 0) {
                double budget = RATES.get(room.getKey()) * MARGIN * book.bucket(room.getKey()).pace() * tick.toMillis() / 1000
                        - own.requests(PACED.get(room.getKey()));
                int rooms = (int) Math.floor(Math.max(0, budget) / room.getValue());
                capacity = costed ? Math.min(capacity, rooms) : rooms;
                costed = true;
            }
        }
        return capacity;
    }

    /**
     * The book after a poll that started from {@code previous} and saw {@code seen}.
     *
     * @param tick the account's cycle: one poll per tick
     */
    public static BudgetBook next(BudgetBook previous, Seen seen, long now, Duration tick, ConnectionSettings settings) {
        Forecast forecast = new Forecast(settings, tick.toMillis(), seen);
        boolean step = seen.counted() && now - previous.steppedAt() >= STEP_SHARE * tick.toMillis();
        Map<Bucket, BucketState> buckets = new EnumMap<>(Bucket.class);
        PACED.forEach((bucket, category) -> buckets.put(bucket, paced(bucket, previous.bucket(bucket).pace(),
                seen.pace().applyAsDouble(category), step, forecast)));

        ApiUsage usage = seen.usage();
        BucketState before = previous.bucket(Bucket.DASHBOARD_DAY);
        int limit = Math.max(before.limit() == null ? STARTING_DAILY_LIMIT : before.limit(), dailyLimitShown(usage));
        Integer told = usage.lowestDashboardRemaining() != null ? usage.lowestDashboardRemaining()
                : seen.told() == null ? null : seen.told().remaining();
        int own = usage.requests(Category.HEAVY) + usage.requests(Category.RESOURCE_INTENSIVE);
        long nextReset = Instant.ofEpochMilli(now).atZone(ZoneOffset.UTC).toLocalDate().plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant()
                .toEpochMilli();
        boolean reset = before.observedAt() != null && before.observedAt() < nextReset - DAY_MILLIS;
        Integer remaining;
        Long observedAt;
        if (told != null) {
            remaining = told;
            observedAt = now;
        } else if (reset) {
            remaining = limit;
            observedAt = nextReset - DAY_MILLIS;
        } else {
            remaining = before.remaining() == null ? null : Math.max(0, before.remaining() - own);
            observedAt = before.observedAt();
        }
        Double others = previous.othersPerMinute();
        if (own > 0 && told != null && before.remaining() != null && before.observedAt() != null) {
            others = DashboardSnapshot.after(new DashboardSnapshot(before.remaining(), before.observedAt(), others), told, now, own)
                    .othersPerMinute();
        }

        long toldBlock = seen.told() == null ? 0 : seen.told().blockedUntil();
        boolean blockedByCall = toldBlock > now || told != null && told <= 0;
        boolean exhausted = blockedByCall || remaining != null && remaining <= 0
                || before.mode() == Mode.EXHAUSTED && before.blockedUntil() > now;
        long blockedUntil = 0;
        if (exhausted) {
            long known = Math.max(toldBlock, before.blockedUntil());
            blockedUntil = known > now ? known : nextReset;
        }
        double minutesToReset = (nextReset - now) / 60_000.0;
        boolean unknown = remaining == null;
        double othersRate = others == null ? 0 : others;
        // a remainder seen earlier is aged by what the other applications spent since
        double minutesSinceSeen = observedAt == null ? 0 : Math.max(0, now - observedAt) / 60_000.0;
        double free = unknown ? 0 : remaining - DAILY_RESERVE * limit - othersRate * (minutesSinceSeen + minutesToReset);
        IntPredicate dayFits = level -> {
            double ownToReset = (nextReset - now) / forecast.tickMillis() * forecast.dashboardPerTick(level);
            return unknown || ownToReset == 0 || ownToReset <= free;
        };
        IntPredicate allFit = level -> dayFits.test(level)
                && PACED.keySet().stream().allMatch(bucket -> forecast.fits(bucket, buckets.get(bucket), level));
        int target = exhausted ? BudgetBook.TOP_LEVEL
                : IntStream.rangeClosed(0, BudgetBook.TOP_LEVEL).filter(allFit).findFirst().orElse(BudgetBook.TOP_LEVEL);
        int level = Math.max(target, step ? previous.level() - 1 : previous.level());

        Mode dayMode;
        if (exhausted) {
            dayMode = Mode.EXHAUSTED;
        } else if (reset || !dayFits.test(0) || (before.mode() == Mode.ECONOMY || before.mode() == Mode.EXHAUSTED) && level > 0) {
            dayMode = Mode.ECONOMY;
        } else {
            dayMode = Mode.NORMAL;
        }
        buckets.put(Bucket.DASHBOARD_DAY, new BucketState(dayMode, 1.0, remaining, observedAt, limit, blockedUntil));
        buckets.put(Bucket.RI_MINUTE, metricsMinute(previous.bucket(Bucket.RI_MINUTE), usage, blockedByCall, now));
        return new BudgetBook(level, others, step ? now : previous.steppedAt(), buckets, previous.epoch(), previous.metricsPages());
    }

    private static BucketState paced(Bucket bucket, double before, double after, boolean step, Forecast forecast) {
        boolean backedOff = after < before;
        double slowest = 1 / (RATES.get(bucket) * MARGIN);
        // rounded, so five tenths add up to exactly the full pace
        double recovered = step ? Math.min(1.0, Math.round((before + RECOVERY) * 1e6) / 1e6) : before;
        double pace = Math.max(slowest, backedOff ? after : recovered);
        Mode mode;
        if (backedOff || pace < 1.0) {
            mode = Mode.BACKOFF;
        } else if (forecast.perTick(bucket, 0) > forecast.tickBudget(bucket, pace)) {
            mode = Mode.ECONOMY;
        } else {
            mode = Mode.NORMAL;
        }
        return new BucketState(mode, pace, null, null, null, 0);
    }

    /**
     * A metrics list 429 that is neither per-second nor daily: Zoom tells no time to ask again, so a minute, the length of the window.
     */
    private static BucketState metricsMinute(BucketState before, ApiUsage usage, boolean daily, long now) {
        ApiUsage.CategoryUsage list = usage.categories().get(Category.RESOURCE_INTENSIVE);
        boolean perSecond = list != null && list.headers() != null && "QPS".equalsIgnoreCase(list.headers().type());
        if (list != null && list.rateLimited() > 0 && !perSecond && !daily) {
            return new BucketState(Mode.EXHAUSTED, 1.0, null, null, null, now + METRICS_MINUTE_BLOCK_MILLIS);
        }
        if (before.mode() == Mode.EXHAUSTED && before.blockedUntil() > now) {
            return before;
        }
        return new BucketState(Mode.NORMAL, 1.0, null, null, null, 0);
    }

    /**
     * The largest X-RateLimit-Limit of the Dashboard responses, 0 when none showed one.
     */
    private static int dailyLimitShown(ApiUsage usage) {
        int shown = 0;
        for (Category category : new Category[] {Category.HEAVY, Category.RESOURCE_INTENSIVE}) {
            ApiUsage.CategoryUsage spent = usage.categories().get(category);
            if (spent != null && spent.headers() != null && spent.headers().limit() != null) {
                try {
                    shown = Math.max(shown, Integer.parseInt(spent.headers().limit().trim()));
                } catch (NumberFormatException e) {
                    // an unreadable header shows nothing
                }
            }
        }
        return shown;
    }

    /**
     * Requests per tick at a level, from the settings, the account's size and the tick. An interval counts only when its group is
     * collected; one shorter than a tick counts as a tick, since a poll requests a response once at most.
     */
    private record Forecast(ConnectionSettings settings, double tickMillis, Seen seen) {

        double perTick(Bucket bucket, int level) {
            return switch (bucket) {
                case LIGHT -> settings.collectsUserDetails() ? seen.rooms() * share("roomUserDetailsRetrievalTimeout", level) : 0;
                case MEDIUM -> Math.max(1, Math.ceil(seen.rooms() / (double) settings.getLong("roomRequestPageSize")))
                        + seen.rooms() * ((settings.collectsRoomDevices() ? share("roomDevicesRetrievalTimeout", level) : 0)
                        + (settings.collectsRoomSettings() ? 2 * share("roomSettingsRetrievalTimeout", level) : 0));
                case HEAVY -> level == 0 && settings.getBoolean("displayLiveMeetingDetails")
                        ? seen.roomsInMeeting() * share("liveMeetingDetailsRetrievalTimeout", level) : 0;
                default -> 0;
            };
        }

        double tickBudget(Bucket bucket, double pace) {
            return RATES.get(bucket) * MARGIN * pace * tickMillis / 1000;
        }

        boolean fits(Bucket bucket, BucketState state, int level) {
            return perTick(bucket, level) <= tickBudget(bucket, state.pace());
        }

        /**
         * Dashboard requests per tick: the metrics pages, and live meeting details at level 0.
         */
        double dashboardPerTick(int level) {
            double metrics = level >= BudgetBook.TOP_LEVEL || seen.metricsPages() == 0 ? 0
                    : seen.metricsPages() * tickMillis / Math.max(metricsCooldown(settings, level), tickMillis);
            return metrics + perTick(Bucket.HEAVY, level);
        }

        private double share(String cooldownSetting, int level) {
            return tickMillis / Math.max(roomCooldown(settings.getLong(cooldownSetting), level), tickMillis);
        }
    }
}
