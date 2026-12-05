/* Copyright (c) 2026 AVI-SPL Inc. All Rights Reserved. */
package com.avispl.symphony.dal.monitoring.zoom.poll;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.ToDoubleFunction;

import org.junit.jupiter.api.Test;

import com.avispl.symphony.dal.monitoring.zoom.ConnectionSettings;
import com.avispl.symphony.dal.monitoring.zoom.TestSettings;
import com.avispl.symphony.dal.monitoring.zoom.api.ApiUsage;
import com.avispl.symphony.dal.monitoring.zoom.api.ApiUsage.Category;
import com.avispl.symphony.dal.monitoring.zoom.state.BatchUsage;
import com.avispl.symphony.dal.monitoring.zoom.state.BudgetBook;
import com.avispl.symphony.dal.monitoring.zoom.state.BudgetBook.Bucket;
import com.avispl.symphony.dal.monitoring.zoom.state.BudgetBook.BucketState;
import com.avispl.symphony.dal.monitoring.zoom.state.BudgetBook.Mode;
import com.avispl.symphony.dal.monitoring.zoom.state.MetricsLimit;

/**
 * BudgetTest
 *
 * @author Mykola.Matsishin / Symphony Dev Team<br>
 * Created on 2026-12-05
 * @since 0.1.0
 */
class BudgetTest {

    private static final Duration TICK = Duration.ofMinutes(1);
    /** Twelve hours, 720 ticks, before the daily reset. */
    private static final long NOON = Instant.parse("2026-12-05T12:00:00Z").toEpochMilli();
    private static final long NEXT_MIDNIGHT = Instant.parse("2026-12-06T00:00:00Z").toEpochMilli();
    private static final ApiUsage NOTHING = new ApiUsage(Map.of(), 0, null);

    private ConnectionSettings settings = TestSettings.withCredentials();

    @Test
    void next_shouldTakeTheLimitersHalvedPaceAndBackOff_whenACategoryGotAPerSecond429() {
        BudgetBook next = Budget.next(BudgetBook.NONE, seen(halved(Category.MEDIUM), NOTHING, null), NOON, TICK, settings);

        assertEquals(new BucketState(Mode.BACKOFF, 0.5, null, null, null, 0), next.bucket(Bucket.MEDIUM));
        assertEquals(Mode.NORMAL, next.bucket(Bucket.LIGHT).mode());
        assertEquals(1.0, next.bucket(Bucket.LIGHT).pace());
    }

    @Test
    void next_shouldBringAHalvedPaceBackToFullAndNormal_afterFiveTicksWithoutA429() {
        BudgetBook book = Budget.next(BudgetBook.NONE, seen(halved(Category.MEDIUM), NOTHING, null), NOON, TICK, settings);
        List<Double> paces = new ArrayList<>();

        for (int tick = 1; tick <= 5; tick++) {
            book = Budget.next(book, seen(unchanged(book), NOTHING, null), NOON + tick * TICK.toMillis(), TICK, settings);
            paces.add(book.bucket(Bucket.MEDIUM).pace());
        }

        assertEquals(List.of(0.6, 0.7, 0.8, 0.9, 1.0), paces, "+0.1 of the full pace per tick");
        assertEquals(Mode.NORMAL, book.bucket(Bucket.MEDIUM).mode());
    }

    @Test
    void next_shouldNotSlowAPaceBelowOneRequestPerSecond() {
        BudgetBook slow = book(0, null, Bucket.MEDIUM, new BucketState(Mode.BACKOFF, 0.1, null, null, null, 0));

        BudgetBook next = Budget.next(slow, seen(category -> category == Category.MEDIUM ? 0.05 : 1.0, NOTHING, null), NOON, TICK, settings);

        assertEquals(1.0, next.bucket(Bucket.MEDIUM).pace() * 20 * 0.75, 1e-9, "MEDIUM: 20 per second with the 0.75 margin");
        assertEquals(Mode.BACKOFF, next.bucket(Bucket.MEDIUM).mode());
    }

    @Test
    void next_shouldEconomiseTheDashboardAtTheLowestLevelThatFits_whenOtherAppsEatTheRemainder() {
        settings = TestSettings.withCredentials("displayLiveMeetingDetails", "true");
        // 720 ticks to the reset: metrics every 5 min cost 144, a room's live details every minute 720 more at level 0 only
        BudgetBook previous = book(0, 5.0, Bucket.DASHBOARD_DAY, new BucketState(Mode.NORMAL, 1.0, 9_000, NOON - 60_000, null, 0));

        BudgetBook fits = Budget.next(previous, seen(full(), dashboardRemaining(9_000), null, 1, 1, 1), NOON, TICK, settings);
        BudgetBook short_ = Budget.next(previous, seen(full(), dashboardRemaining(7_100), null, 1, 1, 1), NOON, TICK, settings);

        assertEquals(Mode.NORMAL, fits.bucket(Bucket.DASHBOARD_DAY).mode(), "free 9000 - 3000 reserve - 5 x 720 = 2400 >= 864");
        assertEquals(0, fits.level());
        assertEquals(Mode.ECONOMY, short_.bucket(Bucket.DASHBOARD_DAY).mode(), "free 500 < 864");
        assertEquals(1, short_.level(), "144 without live details fits in 500");
        assertEquals(7_100, short_.bucket(Bucket.DASHBOARD_DAY).remaining());
        assertEquals(NOON, short_.bucket(Bucket.DASHBOARD_DAY).observedAt());
    }

    @Test
    void next_shouldExhaustTheDashboardAtLevelFourUntilTheNextMidnightAtOnce_whenADaily429Came() {
        BudgetBook previous = book(0, null, Bucket.DASHBOARD_DAY, new BucketState(Mode.NORMAL, 1.0, 100, NOON - 60_000, null, 0));
        ApiUsage daily = new ApiUsage(Map.of(Category.RESOURCE_INTENSIVE, new ApiUsage.CategoryUsage(1, 1,
                new ApiUsage.RateLimitHeaders("Heavy", "Daily-limit", "30000", "0", null))), 0, 0);

        BudgetBook next = Budget.next(previous, seen(full(), daily, new MetricsLimit(0, 0L)), NOON, TICK, settings);

        assertEquals(Mode.EXHAUSTED, next.bucket(Bucket.DASHBOARD_DAY).mode());
        assertEquals(NEXT_MIDNIGHT, next.bucket(Bucket.DASHBOARD_DAY).blockedUntil());
        assertEquals(4, next.level(), "from level 0 in one tick");
        assertEquals(Mode.NORMAL, next.bucket(Bucket.RI_MINUTE).mode(), "a daily 429 is not the per-minute limit");
    }

    @Test
    void next_shouldKeepTheClientsBlock_whenA429ToldWhenItEnds() {
        long until = NOON + 60_000 + ThreadLocalRandom.current().nextInt(3_600_000);

        BudgetBook next = Budget.next(BudgetBook.NONE, seen(full(), NOTHING, new MetricsLimit(9_000, until)), NOON, TICK, settings);

        assertEquals(Mode.EXHAUSTED, next.bucket(Bucket.DASHBOARD_DAY).mode());
        assertEquals(until, next.bucket(Bucket.DASHBOARD_DAY).blockedUntil());
    }

    @Test
    void next_shouldTurnTheDashboardEconomyAtTheReset_andLowerTheLevelOneStepPerTick() {
        long beforeMidnight = NEXT_MIDNIGHT - 3_600_000;
        BudgetBook book = book(4, null, Bucket.DASHBOARD_DAY, new BucketState(Mode.EXHAUSTED, 1.0, 0, beforeMidnight, null, NEXT_MIDNIGHT));
        List<Integer> levels = new ArrayList<>();
        List<Mode> modes = new ArrayList<>();

        for (int tick = 1; tick <= 4; tick++) {
            book = Budget.next(book, seen(full(), NOTHING, null), NEXT_MIDNIGHT + tick * TICK.toMillis(), TICK, settings);
            levels.add(book.level());
            modes.add(book.bucket(Bucket.DASHBOARD_DAY).mode());
        }

        assertEquals(List.of(3, 2, 1, 0), levels);
        assertEquals(List.of(Mode.ECONOMY, Mode.ECONOMY, Mode.ECONOMY, Mode.NORMAL), modes, "economy until the level is back at 0");
        assertEquals(30_000, book.bucket(Bucket.DASHBOARD_DAY).remaining(), "the whole day's limit");
        assertEquals(NEXT_MIDNIGHT, book.bucket(Bucket.DASHBOARD_DAY).observedAt(), "seen at the reset");
    }

    @Test
    void next_shouldEconomiseMediumAndGoToLevelThree_whenItsForecastExceedsItsTickBudget() {
        settings = TestSettings.withCredentials("displayRoomSettings", "true", "roomDevicesRetrievalTimeout", "60000",
                "roomSettingsRetrievalTimeout", "60000");

        // 1000 rooms: 4 list pages + 1000 x (1 devices + 2 settings) = 3004 per tick > 20 x 0.75 x 60 = 900; x 4 intervals: 754
        BudgetBook next = Budget.next(BudgetBook.NONE, seen(full(), NOTHING, null, 1_000, 0, 0), NOON, TICK, settings);

        assertEquals(Mode.ECONOMY, next.bucket(Bucket.MEDIUM).mode());
        assertEquals(3, next.level());
    }

    @Test
    void next_shouldRaiseTheDailyLimitOnlyWhenZoomShowsALargerOne() {
        BudgetBook raised = Budget.next(BudgetBook.NONE, seen(full(), withDailyLimit("60000"), null), NOON, TICK, settings);

        BudgetBook kept = Budget.next(raised, seen(full(), withDailyLimit("20000"), null), NOON + 60_000, TICK, settings);

        assertEquals(30_000, Budget.next(BudgetBook.NONE, seen(full(), NOTHING, null), NOON, TICK, settings)
                .bucket(Bucket.DASHBOARD_DAY).limit());
        assertEquals(60_000, raised.bucket(Bucket.DASHBOARD_DAY).limit());
        assertEquals(60_000, kept.bucket(Bucket.DASHBOARD_DAY).limit());
    }

    @Test
    void next_shouldExhaustTheMetricsMinuteForOneMinute_whenTheMetricsListGotA429ThatIsNeitherPerSecondNorDaily() {
        ApiUsage perMinute = new ApiUsage(Map.of(Category.RESOURCE_INTENSIVE, new ApiUsage.CategoryUsage(1, 1, null)), 0, null);

        BudgetBook next = Budget.next(BudgetBook.NONE, seen(full(), perMinute, null), NOON, TICK, settings);

        assertEquals(new BucketState(Mode.EXHAUSTED, 1.0, null, null, null, NOON + 60_000), next.bucket(Bucket.RI_MINUTE));
        assertEquals(Mode.NORMAL, next.bucket(Bucket.DASHBOARD_DAY).mode());
        assertEquals(0, next.level());
    }

    @Test
    void next_shouldTakeItsOwnDashboardRequestsOffTheRemainder_whenZoomToldNone() {
        int remaining = 10_000 + ThreadLocalRandom.current().nextInt(50_000);
        BudgetBook previous = book(0, null, Bucket.DASHBOARD_DAY, new BucketState(Mode.NORMAL, 1.0, remaining, NOON - 60_000, null, 0));
        ApiUsage threeLive = new ApiUsage(Map.of(Category.HEAVY, new ApiUsage.CategoryUsage(3, 0, null)), 0, null);

        BudgetBook next = Budget.next(previous, seen(full(), threeLive, new MetricsLimit(null, 0L)), NOON, TICK, settings);

        assertEquals(remaining - 3, next.bucket(Bucket.DASHBOARD_DAY).remaining());
        assertEquals(NOON - 60_000, next.bucket(Bucket.DASHBOARD_DAY).observedAt(), "nothing was seen");
    }

    @Test
    void next_shouldStepTheLevelDownAndThePaceUpOncePerCycle_whenSeveralPollsComeWithinOne() {
        BudgetBook book = new BudgetBook(3, null, NOON - TICK.toMillis(), Map.of(Bucket.MEDIUM,
                new BucketState(Mode.BACKOFF, 0.5, null, null, null, 0)), 0, 0);
        List<Integer> levels = new ArrayList<>();
        List<Double> paces = new ArrayList<>();

        // four polls within one cycle (e.g. webhook polls), then one a cycle after the first
        for (long at : new long[] {NOON, NOON + 10_000, NOON + 20_000, NOON + 30_000, NOON + TICK.toMillis()}) {
            book = Budget.next(book, seen(unchanged(book), NOTHING, null), at, TICK, settings);
            levels.add(book.level());
            paces.add(book.bucket(Bucket.MEDIUM).pace());
        }

        assertEquals(List.of(2, 2, 2, 2, 1), levels);
        assertEquals(List.of(0.6, 0.6, 0.6, 0.6, 0.7), paces);
    }

    @Test
    void next_shouldRiseAndBackOffAtOnce_withinTheCycleOfTheLastStep() {
        BudgetBook stepped = new BudgetBook(0, null, NOON, Map.of(), 0, 0);
        ApiUsage daily = new ApiUsage(Map.of(), 0, 0);

        BudgetBook next = Budget.next(stepped, seen(halved(Category.MEDIUM), daily, null), NOON + 5_000, TICK, settings);

        assertEquals(4, next.level());
        assertEquals(0.5, next.bucket(Bucket.MEDIUM).pace());
    }

    @Test
    void next_shouldKeepTheLevelAndThePace_whenPollsCouldNotCountTheRooms() {
        BudgetBook book = new BudgetBook(4, null, 0, Map.of(Bucket.MEDIUM, new BucketState(Mode.BACKOFF, 0.5, null, null, null, 0)), 0, 0);
        List<Integer> levels = new ArrayList<>();

        for (int tick = 1; tick <= 4; tick++) {
            book = Budget.next(book, failed(), NOON + tick * TICK.toMillis(), TICK, settings);
            levels.add(book.level());
        }

        assertEquals(List.of(4, 4, 4, 4), levels, "a refused login or an unreachable API forecasts nothing");
        assertEquals(0.5, book.bucket(Bucket.MEDIUM).pace());
    }

    @Test
    void next_shouldAgeAnOldRemainderByWhatOtherAppsSpentSinceItWasSeen() {
        // seen at noon; others 20 a minute: 17 420 - 3 000 reserve - 20 x 720 minutes from noon to the reset = 20 free, whenever asked,
        // less than one metrics page every 15 min to the reset (48 at noon, 36 at 15:00), so level 4 holds
        BudgetBook book = new BudgetBook(4, 20.0, 0, Map.of(Bucket.DASHBOARD_DAY,
                new BucketState(Mode.ECONOMY, 1.0, 17_420, NOON, 30_000, 0)), 0, 0);
        long threeHoursLater = NOON + Duration.ofHours(3).toMillis();

        BudgetBook later = Budget.next(book, seen(full(), NOTHING, null), threeHoursLater, TICK, settings);
        BudgetBook evenLater = Budget.next(later, seen(full(), NOTHING, null), threeHoursLater + Duration.ofHours(1).toMillis(), TICK, settings);

        assertEquals(4, later.level(), "unaged, 3 620 would be free at 15:00 and the level would fall");
        assertEquals(4, evenLater.level());
    }

    @Test
    void next_shouldBeLevelZeroAndNormal_whenNothingIsKnown() {
        BudgetBook next = Budget.next(BudgetBook.NONE, seen(full(), NOTHING, null), NOON, TICK, settings);

        assertEquals(0, next.level());
        for (Bucket bucket : Bucket.values()) {
            assertEquals(Mode.NORMAL, next.bucket(bucket).mode(), bucket.name());
        }
        assertNull(next.bucket(Bucket.DASHBOARD_DAY).remaining());
        assertNull(next.othersPerMinute());
    }

    private static Budget.Seen seen(ToDoubleFunction<Category> pace, ApiUsage usage, MetricsLimit told) {
        return seen(pace, usage, told, 4, 0, 1);
    }

    private static Budget.Seen seen(ToDoubleFunction<Category> pace, ApiUsage usage, MetricsLimit told, int rooms, int inMeeting, int pages) {
        return new Budget.Seen(pace, usage, told, true, rooms, inMeeting, pages);
    }

    /**
     * A poll that stopped before it could count the account's rooms.
     */
    private static Budget.Seen failed() {
        return new Budget.Seen(full(), NOTHING, null, false, 0, 0, 0);
    }

    private static ToDoubleFunction<Category> full() {
        return category -> 1.0;
    }

    private static ToDoubleFunction<Category> halved(Category halved) {
        return category -> category == halved ? 0.5 : 1.0;
    }

    /**
     * The limiter of a call without a 429: it ends at the pace it started with.
     */
    private static ToDoubleFunction<Category> unchanged(BudgetBook book) {
        Map<Category, Double> paces = Budget.paces(book);
        return category -> paces.getOrDefault(category, 1.0);
    }

    private static ApiUsage dashboardRemaining(int remaining) {
        return new ApiUsage(Map.of(), 0, remaining);
    }

    private static ApiUsage withDailyLimit(String limit) {
        return new ApiUsage(Map.of(Category.RESOURCE_INTENSIVE, new ApiUsage.CategoryUsage(1, 0,
                new ApiUsage.RateLimitHeaders("Heavy", null, limit, "29000", null))), 0, 29_000);
    }

    private static BudgetBook book(int level, Double othersPerMinute, Bucket bucket, BucketState state) {
        Map<Bucket, BucketState> buckets = new EnumMap<>(Bucket.class);
        buckets.put(bucket, state);
        return new BudgetBook(level, othersPerMinute, 0, buckets, 0, 0);
    }

    @Test
    void fold_shouldDropABatchsDashboardRemainder_whenTheBatchStartedBeforeTheLastMidnight() {
        int remaining = 1_000 + ThreadLocalRandom.current().nextInt(30_000);
        BatchUsage beforeMidnight = new BatchUsage(Map.of(Category.HEAVY, 1), Map.of(), Set.of(), remaining, NEXT_MIDNIGHT - 20_000, 0, Map.of());
        BatchUsage afterMidnight = new BatchUsage(Map.of(Category.HEAVY, 1), Map.of(), Set.of(), remaining, NEXT_MIDNIGHT + 1_000, 0, Map.of());

        ApiUsage dropped = Budget.fold(NOTHING, List.of(beforeMidnight), NEXT_MIDNIGHT + 10_000);
        ApiUsage kept = Budget.fold(NOTHING, List.of(afterMidnight), NEXT_MIDNIGHT + 10_000);

        assertNull(dropped.lowestDashboardRemaining(), "yesterday's remainder is not today's");
        assertEquals(1, dropped.requests(Category.HEAVY), "its requests still count");
        assertEquals(remaining, kept.lowestDashboardRemaining());
    }

    @Test
    void capacity_shouldBeZero_whenTheAccountLevelCallSpentTheWholeTicksBudget() {
        ApiUsage overspent = new ApiUsage(Map.of(Category.MEDIUM, new ApiUsage.CategoryUsage(2_000, 0, null)), 0, null);

        assertEquals(0, Budget.capacity(BudgetBook.NONE, overspent, TICK, settings, 4));
        assertEquals(0, Budget.capacity(BudgetBook.NONE, NOTHING, Duration.ofMillis(1), settings, 4), "less than one room's budget");
    }

    @Test
    void capacity_shouldBeTheScopeSize_whenNoRoomGroupIsCollected() {
        settings = TestSettings.withCredentials("excludePropertyGroups", "RoomUserDetails,RoomDevices");
        int scope = 1 + ThreadLocalRandom.current().nextInt(5_000);

        assertEquals(scope, Budget.capacity(BudgetBook.NONE, NOTHING, TICK, settings, scope));
    }
}
