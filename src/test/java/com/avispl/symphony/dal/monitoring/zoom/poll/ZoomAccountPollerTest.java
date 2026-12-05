/* Copyright (c) 2026 AVI-SPL Inc. All Rights Reserved. */
package com.avispl.symphony.dal.monitoring.zoom.poll;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

import javax.security.auth.login.FailedLoginException;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.avispl.symphony.api.dal.cloud.PollResult;
import com.avispl.symphony.api.dal.cloud.PollScope;
import com.avispl.symphony.api.dal.dto.monitor.EndpointStatistics;
import com.avispl.symphony.api.dal.dto.monitor.ExtendedStatistics;
import com.avispl.symphony.api.dal.dto.monitor.aggregator.AggregatedDevice;
import com.avispl.symphony.api.dal.error.CommandFailureException;
import com.avispl.symphony.dal.monitoring.zoom.ConnectionSettings;
import com.avispl.symphony.dal.monitoring.zoom.FakeZoomApi;
import com.avispl.symphony.dal.monitoring.zoom.InMemoryMapCacheRepository;
import com.avispl.symphony.dal.monitoring.zoom.TestResources;
import com.avispl.symphony.dal.monitoring.zoom.TestSettings;
import com.avispl.symphony.dal.monitoring.zoom.api.ApiUsage;
import com.avispl.symphony.dal.monitoring.zoom.api.RateLimitedException;
import com.avispl.symphony.dal.monitoring.zoom.api.ZoomApi;
import com.avispl.symphony.dal.monitoring.zoom.mapping.PropertyNameConstants;
import com.avispl.symphony.dal.monitoring.zoom.state.BatchUsage;
import com.avispl.symphony.dal.monitoring.zoom.state.BudgetBook;
import com.avispl.symphony.dal.monitoring.zoom.state.BudgetBook.Bucket;
import com.avispl.symphony.dal.monitoring.zoom.state.BudgetBook.BucketState;
import com.avispl.symphony.dal.monitoring.zoom.state.BudgetBook.Mode;
import com.avispl.symphony.dal.monitoring.zoom.state.CachedResponse;
import com.avispl.symphony.dal.monitoring.zoom.state.InCallOverride;
import com.avispl.symphony.dal.monitoring.zoom.state.MetricsLimit;
import com.avispl.symphony.dal.monitoring.zoom.state.ZoomAccountState;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * ZoomAccountPollerTest
 *
 * @author Mykola.Matsishin / Symphony Dev Team<br>
 * Created on 2026-12-04
 * @since 0.1.0
 */
class ZoomAccountPollerTest {

    private static final Duration CYCLE = Duration.ofMinutes(1);
    private static final Duration REPORT = Duration.ofMinutes(5);
    private static final String OTHER_APPS = "DashboardMetricsRequestsByOtherApps(perMin)";
    /** A fixed time for the book: twelve hours before the daily reset. */
    private static final long NOON = Instant.parse("2026-12-05T12:00:00Z").toEpochMilli();

    /** Every key read from the cache, in order. */
    private final List<String> reads = new CopyOnWriteArrayList<>();
    private final InMemoryMapCacheRepository cache = new InMemoryMapCacheRepository() {
        @Override
        public String get(String key) {
            reads.add(key);
            return super.get(key);
        }

        @Override
        public List<String> get(Collection<String> keys) {
            reads.addAll(keys);
            return super.get(keys);
        }
    };
    private final TestResources resources = new TestResources();
    private ConnectionSettings settings = TestSettings.withCredentials();
    private final String roomA = UUID.randomUUID().toString();
    private final String roomB = UUID.randomUUID().toString();
    private final String userA = UUID.randomUUID().toString();
    private final String userB = UUID.randomUUID().toString();
    private FakeZoomApi zoom;
    /** The starting pace of each call's limiter, in call order. */
    private final List<Map<ApiUsage.Category, Double>> startingPaces = new ArrayList<>();
    /** The tick of the last account-level call; its batches share it. */
    private long epoch = ThreadLocalRandom.current().nextLong(1, 1L << 40);

    @BeforeEach
    void setUp() {
        zoom = zoom();
    }

    @AfterEach
    void tearDown() {
        resources.close();
    }

    /**
     * Zoom answering the rooms, the metrics, the user and room A's devices; a new one per poll, as the adapter makes one per call.
     */
    private FakeZoomApi zoom() {
        return new FakeZoomApi()
                .answer("rooms?", "{\"rooms\":[" + room(roomA, userA) + "," + room(roomB, userB) + "]}")
                .answer("metrics/zoomrooms?", "{\"zoom_rooms\":[{\"id\":\"" + roomA + "\",\"device_ip\":\"10.0.0.1\",\"status\":\"In Meeting\"}]}")
                .answer("users/", "{\"role_name\":\"Admin\",\"email\":\"room@example.com\"}")
                .answer("rooms/" + roomA + "/devices", "{\"devices\":[{\"id\":\"d1\",\"device_type\":\"Controller\",\"status\":\"Online\"}]}");
    }

    @Test
    void poll_shouldReportTheScopedRoomsWithTheirGroups_andListEveryRoom() {
        PollResult account = account(roomA);
        PollResult result = batch(roomA);

        assertTrue(account.getDevices().isEmpty(), "nothing cached yet: the batch fetches the room");
        assertEquals(1, result.getDevices().size());
        AggregatedDevice room = result.getDevices().get(0);
        assertEquals(roomA, room.getDeviceId());
        assertEquals("Admin", room.getProperties().get("RoomUserDetails#RoleName"));
        assertEquals("1", room.getProperties().get("RoomDevicesControllers#OnlineDevicesTotal"));
        assertTrue(((EndpointStatistics) room.getMonitoredStatistics().get(0)).isInCall());
        assertEquals(new HashSet<>(Arrays.asList(roomA, roomB)), account.getListed());
        assertTrue(result.getObservedAt().get(roomA).containsKey("RoomUserDetails#RoleName"));
        assertTrue(result.getErrors().isEmpty());
        assertTrue(account.getErrors().isEmpty());
        assertEquals(0, zoom.count("users/" + UUID.randomUUID()), "only the scoped room is asked about");
        assertEquals(1, zoom.count("users/"));
    }

    @Test
    void account_shouldRequestNothingPerRoom_andReturnACapacityFromTheBooksPace() {
        writeBook(0, Bucket.MEDIUM, new BucketState(Mode.BACKOFF, 0.5, null, null, null, 0));

        PollResult result = account(roomA, roomB);

        assertEquals(List.of("rooms?", "metrics/zoomrooms?"), zoom.requests().stream().map(request -> request.split("(?<=\\?)", 2)[0]).toList());
        // medium recovers to 0.6: 20/s x 0.75 x 0.6 x 60 s = 540, less the rooms list; a room costs one medium (devices), one light (user)
        assertEquals(539, result.getCapacity());
        assertEquals(1, book().metricsPages(), "the metrics list's real page count is kept");
        assertEquals(epoch, book().epoch());
    }

    @Test
    void account_shouldStepTheLevelDownOnce_whenTwoAccountLevelCallsComeWithinOneCycle() {
        writeBook(2, Bucket.LIGHT, new BucketState(Mode.NORMAL, 1.0, null, null, null, 0));

        account(roomA);
        PollResult early = account(roomA);

        assertEquals(1, book().level(), "an early tick a few seconds later is no second cycle");
        assertEquals("1", statistics(early).get("RateLimits#DegradationLevel"));
    }

    @Test
    void batch_shouldRequestOnlyItsRoomsDueGroups_readOnlyTheirKeys_andWriteOnlyItsUsageAndRoomKeys() {
        zoom.answer("rooms/" + roomB + "/devices", "{\"devices\":[]}");
        tick(roomA, roomB);
        account(roomA, roomB);
        dueNow(ZoomAccountState.room(roomA, ZoomAccountState.USER));
        dueNow(ZoomAccountState.room(roomB, ZoomAccountState.USER));
        zoom = zoom().answer("users/", "{\"role_name\":\"Member\",\"email\":\"room@example.com\"}");
        Map<String, String> before = new HashMap<>(cache.entries());
        reads.clear();

        PollResult result = batch(roomA);

        assertEquals(List.of("users/" + userA), zoom.requests());
        assertEquals(Set.of(ZoomAccountState.BUDGET, ZoomAccountState.ROOMS, ZoomAccountState.METRICS, ZoomAccountState.override(roomA),
                ZoomAccountState.room(roomA, ZoomAccountState.USER), ZoomAccountState.room(roomA, ZoomAccountState.DEVICES),
                ZoomAccountState.reported(roomA)), new HashSet<>(reads));
        Set<String> written = new HashSet<>();
        cache.entries().forEach((key, value) -> {
            if (!value.equals(before.get(key))) {
                written.add(key);
            }
        });
        assertEquals(Set.of(ZoomAccountState.usage(epoch, 0), ZoomAccountState.room(roomA, ZoomAccountState.USER),
                ZoomAccountState.reported(roomA)), written);
        long due = Math.min(cached(ZoomAccountState.room(roomA, ZoomAccountState.USER)).due(),
                cached(ZoomAccountState.room(roomA, ZoomAccountState.DEVICES)).due());
        assertEquals(Map.of(roomA, due), result.getDueAt());
        assertTrue(result.getUnreached().isEmpty());
        assertEquals(List.of(roomA), result.getDevices().stream().map(AggregatedDevice::getDeviceId).toList());
    }

    @Test
    void batch_shouldLeaveARoomCutByTheDeadlineUnreached_andGiveTheOtherItsDueTime() {
        zoom.answer("rooms/" + roomB + "/devices", "{\"devices\":[]}");
        tick(roomA, roomB);
        dueNow(ZoomAccountState.room(roomA, ZoomAccountState.USER));
        dueNow(ZoomAccountState.room(roomB, ZoomAccountState.USER));
        zoom = zoom().answer("users/", "{\"role_name\":\"Member\",\"email\":\"room@example.com\"}");
        PollScope scope = batchScope(roomA, roomB);
        ZoomAccountPoller poller = poller();
        // the limiter never waits: room B's slot starts a light spacing (45 ms) in, after the deadline 30 ms away
        poller.clock = () -> scope.getDeadline().toEpochMilli() - 30;

        PollResult result = poller.poll(scope);

        assertEquals(List.of("users/" + userA), zoom.requests());
        assertEquals(Set.of(roomB), result.getUnreached());
        assertEquals(Set.of(roomA), result.getDueAt().keySet());
        assertEquals(List.of(roomA), result.getDevices().stream().map(AggregatedDevice::getDeviceId).toList());
    }

    @Test
    void batch_shouldLeaveEveryUnitUnreachedAndAskNothing_whenNoRoomsListIsCached() {
        PollResult result = batch(roomA, "room-device-1");

        assertTrue(zoom.requests().isEmpty(), zoom.requests().toString());
        assertEquals(Set.of(roomA, "room-device-1"), result.getUnreached(), "nothing tells which units are rooms");
    }

    @Test
    void batch_shouldGiveAUnitThatIsNoRoomOfTheListADueTimeOneLongestCooldownAway() {
        account(roomA);
        long now = System.currentTimeMillis();
        ZoomAccountPoller poller = poller();
        poller.clock = () -> now;

        PollResult result = poller.poll(batchScope(roomA, "not-a-room"));

        assertEquals(now + Duration.ofHours(1).toMillis(), result.getDueAt().get("not-a-room"), "the user details' hour, the longest default");
        assertFalse(result.getUnreached().contains("not-a-room"));
    }

    @Test
    void account_shouldReturnARoomAsDueNow_whenItsLiveMeetingDetailsAreDue() {
        settings = TestSettings.withCredentials("displayLiveMeetingDetails", "true");
        zoom.answer("metrics/zoomrooms/" + roomA, "{\"live_meeting\":{\"host\":\"Room\"}}");
        zoom.tellMetricsLimit(new MetricsLimit(9_000, 0L));
        long before = System.currentTimeMillis();

        PollResult due = account(roomA, roomB);
        batch(roomA, roomB);
        PollResult fresh = account(roomA, roomB);

        assertEquals(Set.of(roomA), due.getDueAt().keySet(), "room B is in no meeting");
        assertTrue(due.getDueAt().get(roomA) >= before);
        assertTrue(fresh.getDueAt().isEmpty(), "the batch has just fetched them");
    }

    @Test
    void batch_shouldRecordWhenItStartedAsTheTimeItsDashboardRemainderWasSeen() {
        account(roomA);
        long start = System.currentTimeMillis();
        AtomicInteger reads = new AtomicInteger();
        ZoomAccountPoller poller = poller();
        poller.clock = () -> reads.getAndIncrement() == 0 ? start : start + 30_000;

        poller.poll(batchScope(roomA));

        assertEquals(start, state().read(ZoomAccountState.usage(epoch, 0), BatchUsage.class).seenAt());
    }

    @Test
    void account_shouldNeitherFoldNorMoveTheBookBack_whenANewerTickAlreadyWroteIt() {
        account(roomA);
        long newer = epoch + 10 * CYCLE.toMillis();
        state().write(ZoomAccountState.BUDGET, new BudgetBook(0, null, 0, Map.of(), newer, 1));
        state().write(ZoomAccountState.usage(newer, 0), new BatchUsage(Map.of(), Map.of(), Set.of(ApiUsage.Category.LIGHT), null, 0, 0, Map.of()));

        account(roomA);

        assertEquals(newer, book().epoch());
        assertEquals(1.0, book().bucket(Bucket.LIGHT).pace(), "the newer tick's batches are folded by the tick after it");
    }

    @Test
    void poll_shouldStillReturnItsResult_whenTheEndOfCallCacheWritesFail() {
        tick(roomA);
        dueNow(ZoomAccountState.room(roomA, ZoomAccountState.USER));
        InMemoryMapCacheRepository failing = new InMemoryMapCacheRepository() {
            @Override
            public void put(String key, String value, Duration lifetime) {
                if (key.equals(ZoomAccountState.BUDGET) || key.startsWith("usage:") || key.startsWith("reported")) {
                    throw new IllegalStateException("Redis gone");
                }
                super.put(key, value, lifetime);
            }
        };
        failing.entries().putAll(cache.entries());
        failing.entries().keySet().removeIf(key -> key.startsWith("reported"));
        ZoomAccountPoller poller = new ZoomAccountPoller(settings, zoom(), new ZoomAccountState(failing), resources.workPool());
        poller.limiters = pace -> new RateLimiter(pace, () -> 0L, nanos -> {
        });

        PollResult account = poller.poll(scope(roomA));
        PollResult batch = poller.poll(batchScope(roomA));

        assertEquals(1, account.getDevices().size());
        assertEquals(1, batch.getDevices().size());
        assertEquals(Set.of(roomA), batch.getDueAt().keySet());
    }

    @Test
    void account_shouldBackTheBookOffOnce_whenABatchOfTheLastTickGotAPerSecond429() {
        tick(roomA);
        dueNow(ZoomAccountState.room(roomA, ZoomAccountState.USER));
        zoom = zoom();
        zoom.fail("users/", new RateLimitedException(new CommandFailureException("zoom", "users", "limit", 429), ApiUsage.Category.LIGHT, true));
        batch(roomA);
        zoom = zoom();

        account(roomA);

        assertEquals(2, cachedUsage().requests().get(ApiUsage.Category.LIGHT), "asked once more after backing off");
        assertEquals(new BucketState(Mode.BACKOFF, 0.5, null, null, null, 0), book().bucket(Bucket.LIGHT), "two 429s, one halving");
        assertEquals(new BucketState(Mode.NORMAL, 1.0, null, null, null, 0), book().bucket(Bucket.MEDIUM));
    }

    @Test
    void poll_shouldAskZoomNothing_whenAnotherNodePolledWithinTheCooldowns() {
        PollResult first = tick(roomA);
        FakeZoomApi second = new FakeZoomApi();
        AtomicInteger submitted = new AtomicInteger();
        Executor counting = task -> {
            submitted.incrementAndGet();
            resources.workPool().execute(task);
        };

        PollResult again = poller(second, counting).poll(scope(roomA));
        poller(second, counting).poll(batchScope(roomA));

        assertTrue(second.requests().isEmpty(), second.requests().toString());
        assertEquals(0, submitted.get(), "no room task when nothing is due");
        assertEquals(first.getDevices().get(0).getProperties(), again.getDevices().get(0).getProperties());
    }

    @Test
    void poll_shouldAskZoomAgain_whenTheCachedResponsesExpired() {
        tick(roomA);
        cache.expireAll();

        tick(roomA);

        assertEquals(2, zoom.count("rooms?"));
        assertEquals(2, zoom.count("users/"));
    }

    @Test
    void poll_shouldKeepTheCachedGroupAndReportTheRoomError_whenTheGroupFailsAfterItWasCached() {
        tick(roomA);
        zoom.fail("users/", new CommandFailureException("zoom", "users", "boom", 500));
        dueNow(ZoomAccountState.room(roomA, ZoomAccountState.USER));

        PollResult result = tick(roomA);
        // the room's report is due
        cache.evict(ZoomAccountState.REPORTED);
        PollResult next = account(roomA);

        assertEquals("Admin", next.getDevices().get(0).getProperties().get("RoomUserDetails#RoleName"));
        assertTrue(result.getErrors().get(roomA).startsWith("user: "));
        assertEquals(2, zoom.count("users/"), "the failed group is due again on the next poll");
        assertTrue(next.getErrors().get(roomA).startsWith("user: "), "the next account-level call reports the batch's room error");
        assertTrue(statistics(next).get("Errors#" + roomA).startsWith("user: "));
    }

    @Test
    void poll_shouldLeaveTheRoomOut_whenOneOfItsGroupsWasNeverFetched() {
        zoom.fail("users/", new CommandFailureException("zoom", "users", "boom", 500));

        PollResult result = tick(roomA);

        assertTrue(result.getDevices().isEmpty());
        assertTrue(result.getErrors().containsKey(roomA));
    }

    @Test
    void poll_shouldStopWithALoginError_whenZoomRefusesTheLogin() {
        zoom.fail("rooms?", new FailedLoginException("Invalid client secret"));

        PollResult result = account(roomA);

        assertTrue(result.getDevices().isEmpty());
        assertNull(result.getCapacity(), "no rooms list, no plan");
        assertEquals("Invalid client secret", result.getErrors().get("LoginError"));
        Map<String, String> statistics = ((ExtendedStatistics) result.getAggregatorStatistics().get(0)).getStatistics();
        assertEquals("Invalid client secret", statistics.get("Errors#LoginError"));
    }

    @Test
    void poll_shouldStop_whenInterruptedWhileListingTheRooms() {
        zoom.fail("rooms?", new InterruptedException());

        PollResult result = account(roomA);

        assertTrue(Thread.interrupted(), "the interrupt is kept for the host");
        assertEquals("poll interrupted", result.getErrors().get(ZoomAccountPoller.POLL_ERROR_KEY));
        assertFalse(result.getErrors().containsKey("ZoomRoomsListRetrievalError"));
        assertEquals(0, zoom.count("metrics/zoomrooms?"), "an interrupted poll asks Zoom nothing more");
    }

    @Test
    void poll_shouldRequestEveryScopedRoomOnTheHostsWorkPool() {
        zoom.answer("rooms/" + roomB + "/devices", "{\"devices\":[]}");
        AtomicInteger submitted = new AtomicInteger();
        Executor counting = task -> {
            submitted.incrementAndGet();
            resources.workPool().execute(task);
        };

        account(roomA, roomB);
        PollResult result = poller(zoom, counting).poll(batchScope(roomA, roomB));

        assertEquals(2, submitted.get());
        assertEquals(2, result.getDevices().size());
    }

    @Test
    void poll_shouldStopWithALoginErrorAndCancelTheRoomsNotStarted_whenARoomsLoginIsRefused() {
        zoom.fail("rooms/" + roomB + "/devices", new FailedLoginException("Invalid client secret"));
        List<Runnable> held = new ArrayList<>();
        // room A waits in the pool's queue while room B runs and fails
        Executor holdingTheFirst = task -> {
            if (held.isEmpty()) {
                held.add(task);
            } else {
                task.run();
            }
        };

        account(roomA, roomB);
        PollResult result = poller(zoom, holdingTheFirst).poll(batchScope(roomA, roomB));
        held.forEach(Runnable::run);

        assertEquals("Invalid client secret", result.getErrors().get("LoginError"));
        assertEquals(1, zoom.count(FakeZoomApi.RENEWAL), "refused again after one renewal");
        assertEquals(0, zoom.count("users/" + userA), "room A never started");
        assertEquals(Set.of(roomA, roomB), result.getUnreached(), "the call stopped before either room finished");
    }

    @Test
    void poll_shouldSubmitNoFurtherRoom_whenTheTokenRenewalIsRefused() {
        zoom.fail("users/" + userA, new FailedLoginException("token expired"));
        zoom.fail(FakeZoomApi.RENEWAL, new FailedLoginException("Invalid client secret"));
        Executor direct = Runnable::run;
        account(roomA, roomB);

        PollResult result = poller(zoom, direct).poll(batchScope(roomA, roomB));

        assertEquals("Invalid client secret", result.getErrors().get("LoginError"));
        assertEquals(1, zoom.count("users/"), "room B is never submitted");
    }

    @Test
    void poll_shouldStopARoomAtItsNextRequest_whenThePollEndsWhileTheRoomRuns() throws Exception {
        zoom.fail("rooms/" + roomB + "/devices", new FailedLoginException("Invalid client secret"));
        CountDownLatch roomARequesting = new CountDownLatch(1);
        CountDownLatch pollEnded = new CountDownLatch(1);
        FakeZoomApi answering = zoom;
        FakeZoomApi blocking = new FakeZoomApi() {
            @Override
            public JsonNode get(String path) throws Exception {
                if (path.equals("users/" + userA)) {
                    roomARequesting.countDown();
                    pollEnded.await();
                } else if (path.startsWith("rooms/" + roomB + "/devices")) {
                    roomARequesting.await();
                }
                return answering.get(path);
            }
        };
        List<Thread> roomAThread = new ArrayList<>();
        Executor firstOnItsOwnThread = task -> {
            if (roomAThread.isEmpty()) {
                roomAThread.add(new Thread(task));
                roomAThread.get(0).start();
            } else {
                task.run();
            }
        };

        account(roomA, roomB);
        PollResult result = poller(blocking, firstOnItsOwnThread).poll(batchScope(roomA, roomB));
        pollEnded.countDown();
        roomAThread.get(0).join(10_000);

        assertEquals("Invalid client secret", result.getErrors().get("LoginError"));
        assertEquals(1, answering.count("users/" + userA), "the request in flight ends");
        assertEquals(0, answering.count("rooms/" + roomA + "/devices"), "room A stops before its next request");
    }

    @Test
    void poll_shouldReportAnInterruptedPoll_whenInterruptedWhileWaitingForAFreePoolSlot() {
        Executor full = task -> {
            Thread.currentThread().interrupt();
            throw new RejectedExecutionException("interrupted while waiting for a slot");
        };
        account(roomA);

        PollResult result = poller(zoom, full).poll(batchScope(roomA));

        assertTrue(Thread.interrupted(), "the interrupt is kept for the host");
        assertEquals("poll interrupted", result.getErrors().get(ZoomAccountPoller.POLL_ERROR_KEY));
    }

    @Test
    void poll_shouldUseTheCachedRoomsListWithoutAnError_whenTheRoomsListIsRateLimited() {
        tick(roomA);
        dueNow(ZoomAccountState.ROOMS);
        zoom = zoom();
        zoom.fail("rooms?", perSecond429());

        PollResult result = account(roomA);

        assertEquals(2, zoom.count("rooms?"), "asked once more on the calling thread");
        assertTrue(result.getErrors().isEmpty(), result.getErrors().toString());
        assertEquals(1, result.getDevices().size());
    }

    @Test
    void poll_shouldReportTheRoomsListError_whenTheRoomsListIsRateLimitedAndNothingIsCached() {
        zoom.fail("rooms?", perSecond429());

        PollResult result = account(roomA);

        assertTrue(result.getErrors().containsKey(PropertyNameConstants.ROOMS_LIST_RETRIEVAL_ERROR_KEY), result.getErrors().toString());
        assertTrue(result.getDevices().isEmpty());
    }

    @Test
    void poll_shouldUseTheCachedAccountSettingsWithoutAnError_whenTheyAreRateLimited() {
        settings = TestSettings.withCredentials("displayAccountSettings", "true");
        zoom.answer("rooms/account_settings", "{\"zoom_rooms\":{\"upcoming_meeting_alert\":true}}");
        account(roomA);
        dueNow(ZoomAccountState.account("meeting"));
        dueNow(ZoomAccountState.account("alert"));
        zoom = zoom();
        zoom.fail("rooms/account_settings", perSecond429());

        PollResult result = account(roomA);

        assertEquals(4, zoom.count("rooms/account_settings"), "meeting and alert, each asked once more");
        assertTrue(result.getErrors().isEmpty(), result.getErrors().toString());
        assertEquals("true", statistics(result).get("AccountMeetingSettings#UpcomingMeetingAlert"));
    }

    @Test
    void poll_shouldRequestExactlyTheDueGroup_whenOneGroupOfARoomIsDue() {
        tick(roomA);
        dueNow(ZoomAccountState.room(roomA, ZoomAccountState.DEVICES));
        zoom = zoom();

        tick(roomA);

        assertEquals(1, zoom.requests().size(), zoom.requests().toString());
        assertEquals(1, zoom.count("rooms/" + roomA + "/devices"));
    }

    @Test
    void poll_shouldReportTheRoomFromTheCacheWithoutAnError_whenItsDevicesAnswerAPerSecond429Twice() {
        tick(roomA);
        dueNow(ZoomAccountState.room(roomA, ZoomAccountState.DEVICES));
        zoom = zoom();
        zoom.fail("rooms/" + roomA + "/devices", perSecond429());

        PollResult batch = tick(roomA);
        // the room's report is due
        cache.evict(ZoomAccountState.REPORTED);
        PollResult result = account(roomA);

        assertEquals(2, zoom.count("rooms/" + roomA + "/devices"), "asked once more, then left to the next poll");
        assertTrue(batch.getErrors().isEmpty(), batch.getErrors().toString());
        assertEquals(Set.of(roomA), batch.getUnreached(), "still due");
        assertTrue(batch.getDueAt().isEmpty());
        assertTrue(result.getErrors().isEmpty(), result.getErrors().toString());
        assertEquals("1", result.getDevices().get(0).getProperties().get("RoomDevicesControllers#OnlineDevicesTotal"));
        assertTrue(cached(ZoomAccountState.room(roomA, ZoomAccountState.DEVICES)).isDue(System.currentTimeMillis()));
    }

    @Test
    void poll_shouldNotRequestTheMetrics_whileA429BlocksThem() {
        writeBook(0, Bucket.DASHBOARD_DAY, new BucketState(Mode.EXHAUSTED, 1.0, 0, System.currentTimeMillis(), 30_000,
                System.currentTimeMillis() + 3_600_000));

        account(roomA);

        assertEquals(0, zoom.count("metrics/zoomrooms?"));
    }

    @Test
    void poll_shouldNotRequestTheMetrics_whileTheMetricsMinuteIsExhausted() {
        writeBook(0, Bucket.RI_MINUTE, new BucketState(Mode.EXHAUSTED, 1.0, null, null, null, System.currentTimeMillis() + 60_000));

        account(roomA);

        assertEquals(0, zoom.count("metrics/zoomrooms?"));
    }

    @Test
    void poll_shouldRequestNoLiveMeetingDetails_atLevelOne() {
        settings = TestSettings.withCredentials("displayLiveMeetingDetails", "true");
        zoom.answer("metrics/zoomrooms/" + roomA, "{\"live_meeting\":{\"host\":\"Room\"}}");
        zoom.tellMetricsLimit(new MetricsLimit(9_000, 0L));
        account(roomA);
        // the batch works at the level the book is at
        writeBook(1, Bucket.LIGHT, new BucketState(Mode.NORMAL, 1.0, null, null, null, 0));

        PollResult result = batch(roomA);

        assertEquals(0, zoom.count("metrics/zoomrooms/" + roomA));
        assertEquals(1, result.getDevices().size());
    }

    @Test
    void poll_shouldCacheRoomResponsesWithFourTimesTheirCooldownAndTheMetricsWithFifteenMinutes_atLevelThree() {
        writeBook(3, Bucket.LIGHT, new BucketState(Mode.NORMAL, 1.0, null, null, null, 0));
        account(roomA);
        writeBook(3, Bucket.LIGHT, new BucketState(Mode.NORMAL, 1.0, null, null, null, 0));
        ZoomAccountPoller poller = poller();
        poller.random = () -> 0.5;

        poller.poll(batchScope(roomA));

        CachedResponse user = cached(ZoomAccountState.room(roomA, ZoomAccountState.USER));
        CachedResponse metrics = cached(ZoomAccountState.METRICS);
        assertEquals(4 * Duration.ofHours(1).toMillis() * 3 / 4, user.due() - user.at(), "a first fetch drawn at 0.75 of four hours");
        assertEquals(Duration.ofMinutes(15).toMillis(), metrics.due() - metrics.at());
    }

    @Test
    void poll_shouldRequestNoMetricsAndStillReportTheRoom_atLevelFour() {
        writeBook(4, Bucket.LIGHT, new BucketState(Mode.NORMAL, 1.0, null, null, null, 0));
        account(roomA);
        writeBook(4, Bucket.LIGHT, new BucketState(Mode.NORMAL, 1.0, null, null, null, 0));

        PollResult result = batch(roomA);

        assertEquals(0, zoom.count("metrics/zoomrooms?"));
        assertEquals(1, result.getDevices().size(), "complete without metrics");
    }

    @Test
    void poll_shouldStartTheNextPollsLimiterAtHalfPace_afterAPerSecond429() {
        zoom.fail("rooms?", perSecond429());
        account(roomA);
        zoom = zoom();

        account(roomA);

        assertEquals(1.0, startingPaces.get(0).get(ApiUsage.Category.MEDIUM));
        assertEquals(0.5, startingPaces.get(1).get(ApiUsage.Category.MEDIUM));
        assertEquals(1.0, startingPaces.get(1).get(ApiUsage.Category.LIGHT));
    }

    @Test
    void poll_shouldWriteTheBook_whenThePollStopsAfterTheRoomsListWasRateLimited() {
        settings = TestSettings.withCredentials("displayAccountSettings", "true");
        zoom.fail("rooms?", perSecond429());
        zoom.fail("rooms/account_settings", new FailedLoginException("Invalid client secret"));

        PollResult result = account(roomA);

        assertEquals("Invalid client secret", result.getErrors().get("LoginError"));
        assertEquals(new BucketState(Mode.BACKOFF, 0.5, null, null, null, 0), book().bucket(Bucket.MEDIUM));
        assertEquals(Duration.ofDays(1).plus(CYCLE), cache.lifetime(ZoomAccountState.BUDGET), "a day and a cycle");
    }

    @Test
    void poll_shouldKeepTheLevel_whenTheLoginIsRefusedBeforeTheRoomsAreCounted() {
        writeBook(4, Bucket.LIGHT, new BucketState(Mode.NORMAL, 1.0, null, null, null, 0));
        zoom.fail("rooms?", new FailedLoginException("Invalid client secret"));

        account(roomA);

        assertEquals(4, book().level(), "nothing counted, nothing to step down on");
    }

    @Test
    void poll_shouldCountTheMetricsPagesFromTheRoomsList_whenNoMetricsAreCached() {
        settings = TestSettings.withCredentials("roomMetricsPageSize", "1");
        // 3 070 - 3 000 reserve = 70 free; one page every 15 min to the reset costs 48, the rooms list's two pages 96
        writeBook(4, Bucket.DASHBOARD_DAY, new BucketState(Mode.ECONOMY, 1.0, 3_070, NOON, 30_000, 0));
        ZoomAccountPoller atNoon = poller();
        atNoon.clock = () -> NOON;

        atNoon.poll(scope(roomA));

        assertEquals(4, book().level(), "two pages do not fit at level 3");
    }

    @Test
    void poll_shouldForecastTheMetricsPagesLastSeen_whenNoMetricsAreCached() {
        settings = TestSettings.withCredentials("roomMetricsPageSize", "1");
        // 3 100 - 3 000 reserve = 100 free; the rooms list's two pages every 15 min to the reset cost 96, the three last seen 144
        writeBook(4, null, Bucket.DASHBOARD_DAY, new BucketState(Mode.ECONOMY, 1.0, 3_100, NOON, 30_000, 0), 3);
        ZoomAccountPoller atNoon = poller();
        atNoon.clock = () -> NOON;

        atNoon.poll(scope(roomA));

        assertEquals(4, book().level(), "the metrics list has more rooms than this filtered connection's rooms list");
        assertEquals(3, book().metricsPages(), "kept for the next call");
    }

    @Test
    void poll_shouldPollAsWithoutABook_whenTheBookCannotBeReadFromTheCache() {
        InMemoryMapCacheRepository failing = new InMemoryMapCacheRepository() {
            @Override
            public String get(String key) {
                if (ZoomAccountState.BUDGET.equals(key)) {
                    throw new IllegalStateException("read timed out");
                }
                return super.get(key);
            }
        };
        ZoomAccountPoller poller = new ZoomAccountPoller(settings, zoom, new ZoomAccountState(failing), resources.workPool());
        poller.limiters = pace -> new RateLimiter(pace, () -> 0L, nanos -> {
        });

        poller.poll(scope(roomA));
        PollResult result = poller.poll(batchScope(roomA));

        assertEquals(1, result.getDevices().size());
        assertTrue(result.getErrors().isEmpty(), result.getErrors().toString());
        assertTrue(failing.entries().containsKey(ZoomAccountState.BUDGET), "the next book is written");
    }

    @Test
    void poll_shouldReportTheNextBooksLevelAndModes_inTheAggregatorStatistics() {
        writeBook(2, Bucket.MEDIUM, new BucketState(Mode.BACKOFF, 0.5, null, null, null, 0));

        PollResult result = account(roomA);

        assertEquals("1", statistics(result).get("RateLimits#DegradationLevel"), "one step down a tick");
        assertEquals("BACKOFF", statistics(result).get("RateLimits#MediumMode"), "0.6 of the pace");
        assertEquals("NORMAL", statistics(result).get("RateLimits#LightMode"));
        assertEquals("NORMAL", statistics(result).get("RateLimits#HeavyMode"));
        assertEquals("NORMAL", statistics(result).get("RateLimits#MetricsPerMinuteMode"));
        assertEquals("NORMAL", statistics(result).get("RateLimits#DashboardDailyMode"));
        assertEquals(1, book().level());
    }

    @Test
    void poll_shouldKeepTheCachedMetricsWithoutAnError_whenZoomAnswers429() {
        tick(roomA);
        zoom.fail("metrics/zoomrooms?", new CommandFailureException("zoom", "metrics", "limit", 429));
        dueNow(ZoomAccountState.METRICS);

        PollResult result = account(roomA);

        assertEquals(2, zoom.count("metrics/zoomrooms?"));
        assertFalse(result.getErrors().containsKey("ZoomRoomsMetricsRetrievalError"));
        assertEquals(1, result.getDevices().size());
    }

    @Test
    void poll_shouldTakeTheRoomsInCallFromTheWebhook_whenAMeetingEventIsNewerThanTheMetrics() {
        zoom.answer("metrics/zoomrooms?", "{\"zoom_rooms\":[{\"id\":\"" + roomA + "\",\"device_ip\":\"10.0.0.1\",\"status\":\"Available\"}]}");
        state().write(ZoomAccountState.override(roomA), new InCallOverride(true, System.currentTimeMillis()));

        AggregatedDevice room = tick(roomA).getDevices().get(0);

        assertTrue(((EndpointStatistics) room.getMonitoredStatistics().get(0)).isInCall());
    }

    @Test
    void poll_shouldCountTheReportedDevicesAndTheCycle_inTheAggregatorStatistics() {
        zoom.answer("rooms/" + roomB + "/devices", "{\"devices\":[]}");
        tick(roomA, roomB);

        ExtendedStatistics statistics = (ExtendedStatistics) account(roomA, roomB).getAggregatorStatistics().get(0);

        assertEquals("2", statistics.getDynamicStatistics().get("MonitoredDevicesTotal"));
        assertEquals("1", statistics.getStatistics().get("MonitoringCycleInterval(min)"));
    }

    @Test
    void poll_shouldListRoomsOfTheConfiguredLocationsOnly() {
        settings = TestSettings.withCredentials("zoomRoomLocations", "HQ");
        zoom.answer("rooms/locations", "{\"locations\":[{\"id\":\"loc1\",\"name\":\"HQ\"},{\"id\":\"loc2\",\"name\":\"HQ2\"}]}");

        account(roomA);

        assertEquals(1, zoom.count("rooms?"));
        assertTrue(zoom.requests().stream().anyMatch(request -> request.startsWith("rooms?") && request.endsWith("&location_id=loc1")));
    }

    @Test
    void poll_shouldRequestTheSettingsAndTheLiveMeeting_whenTheyAreSwitchedOn() {
        settings = TestSettings.withCredentials("displayRoomSettings", "true", "displayAccountSettings", "true", "displayLiveMeetingDetails", "true");
        zoom.answer("rooms/account_settings", "{\"zoom_rooms\":{\"upcoming_meeting_alert\":true}}")
                .answer("rooms/" + roomA + "/settings", "{\"zoom_rooms\":{\"upcoming_meeting_alert\":true}}")
                .answer("metrics/zoomrooms/" + roomA, "{\"live_meeting\":{\"host\":\"Room\"}}");
        zoom.tellMetricsLimit(new MetricsLimit(9_000, 0L));

        PollResult account = account(roomA);
        PollResult result = batch(roomA);

        assertTrue(account.getErrors().isEmpty(), account.getErrors().toString());
        assertTrue(result.getErrors().isEmpty(), result.getErrors().toString());
        assertEquals(2, zoom.count("rooms/account_settings"), "meeting and alert");
        assertEquals(2, zoom.count("rooms/" + roomA + "/settings"), "meeting and alert");
        assertEquals(1, zoom.count("metrics/zoomrooms/" + roomA));
        assertEquals("true", result.getDevices().get(0).getProperties().get("RoomControlsMeetingSettings#UpcomingMeetingAlert"));
    }

    @Test
    void poll_shouldKeepEachResponseTwoCyclesPastItsDueTime_butAtLeastFiveCycles() {
        zoom.tellLowestDashboardRemaining(10_000 + ThreadLocalRandom.current().nextInt(50_000));
        zoom.tellMetricsLimit(new MetricsLimit(9_000, 0L));
        ZoomAccountPoller poller = poller();
        poller.random = () -> 0.5;

        poller.poll(scope(roomA));
        poller.poll(batchScope(roomA));

        Duration twoCycles = CYCLE.multipliedBy(2);
        assertEquals(Duration.ofMinutes(45).plus(twoCycles), cache.lifetime(ZoomAccountState.room(roomA, ZoomAccountState.USER)),
                "a first fetch drawn at 0.75 of one hour");
        assertEquals(Duration.ofSeconds(450).plus(twoCycles), cache.lifetime(ZoomAccountState.room(roomA, ZoomAccountState.DEVICES)));
        assertEquals(Duration.ofMinutes(5).plus(twoCycles), cache.lifetime(ZoomAccountState.METRICS));
        assertEquals(CYCLE.multipliedBy(5), cache.lifetime(ZoomAccountState.ROOMS), "a one-minute refresh is kept five cycles");
        assertEquals(CYCLE.multipliedBy(5), cache.lifetime(ZoomAccountState.ERRORS));
        assertEquals(Duration.ofDays(1).plus(CYCLE), cache.lifetime(ZoomAccountState.BUDGET));
        assertEquals(CYCLE.multipliedBy(5), cache.lifetime(ZoomAccountState.CYCLE_DURATION));
        assertEquals(twoCycles, cache.lifetime(ZoomAccountState.usage(epoch, 0)), "a batch's usage lives two cycles");
    }

    @Test
    void poll_shouldStillHoldARefreshedRoomGroup_whenItIsDueAtTheTopOfTheSpread() {
        tick(roomA);
        dueNow(ZoomAccountState.room(roomA, ZoomAccountState.USER));
        ZoomAccountPoller highest = poller();
        highest.random = () -> Math.nextDown(1.0);
        highest.poll(batchScope(roomA));
        CachedResponse refreshed = cached(ZoomAccountState.room(roomA, ZoomAccountState.USER));

        cache.pass(Duration.ofMillis(refreshed.due() - refreshed.at()));

        assertEquals(refreshed, cached(ZoomAccountState.room(roomA, ZoomAccountState.USER)), "due at about 1.1 hours, still cached then");
    }

    @Test
    void poll_shouldTakeItsOwnRequestOffTheDashboardRemainder_whenLiveMeetingDetailsTellNone() {
        settings = TestSettings.withCredentials("displayLiveMeetingDetails", "true");
        int remaining = 9_000 + ThreadLocalRandom.current().nextInt(50_000);
        zoom.tellMetricsLimit(new MetricsLimit(remaining, 0L));
        account(roomA);
        // a fresh client per call, as the adapter makes one per call: each counts its own requests
        zoom = zoom().answer("metrics/zoomrooms/" + roomA, "{\"live_meeting\":{\"host\":\"Room\"}}");
        batch(roomA);
        dueNow(ZoomAccountState.room(roomA, ZoomAccountState.LIVE));
        zoom = zoom();
        account(roomA);
        // e.g. a gateway 5xx without X-RateLimit-Remaining, on a tick whose metrics are not due
        zoom = zoomWithLiveDetails(new MetricsLimit(null, 0L), new CommandFailureException("zoom", "live", "bad gateway", 502));
        batch(roomA);
        assertEquals(1, zoom.requests().stream().filter(request -> request.startsWith("metrics/zoomrooms/")).count());
        zoom = zoom();

        account(roomA);

        assertEquals(remaining - 2, book().bucket(Bucket.DASHBOARD_DAY).remaining(), "the first remainder less the batches' two live requests");
    }

    @Test
    void poll_shouldNotAskForTheUserAndDevicesAgain_fiveCyclesAfterTheFirstPoll_butOnceTheyAreDue() {
        tick(roomA);
        cache.pass(CYCLE.multipliedBy(5));
        zoom = zoom();

        tick(roomA);

        assertEquals(1, zoom.count("rooms?"));
        assertEquals(0, zoom.count("users/"));
        assertEquals(0, zoom.count("rooms/" + roomA + "/devices"));

        dueNow(ZoomAccountState.room(roomA, ZoomAccountState.USER));
        dueNow(ZoomAccountState.room(roomA, ZoomAccountState.DEVICES));
        tick(roomA);

        assertEquals(1, zoom.count("users/"));
        assertEquals(1, zoom.count("rooms/" + roomA + "/devices"));
    }

    @Test
    void poll_shouldDueAFirstFetchedRoomGroupWithinHalfToAllOfItsRefresh_andTheRoomsListExactly() {
        ZoomAccountPoller lowest = poller();
        lowest.random = () -> 0.0;
        lowest.poll(scope(roomA));
        lowest.poll(batchScope(roomA));
        CachedResponse low = cached(ZoomAccountState.room(roomA, ZoomAccountState.USER));
        CachedResponse rooms = cached(ZoomAccountState.ROOMS);
        cache.expireAll();
        ZoomAccountPoller middle = poller();
        middle.random = () -> 0.5;

        middle.poll(scope(roomA));
        middle.poll(batchScope(roomA));

        CachedResponse mid = cached(ZoomAccountState.room(roomA, ZoomAccountState.USER));
        long refresh = Duration.ofHours(1).toMillis();
        assertEquals(refresh / 2, low.due() - low.at());
        assertEquals(refresh * 3 / 4, mid.due() - mid.at());
        assertEquals(Duration.ofMinutes(1).toMillis(), rooms.due() - rooms.at());
    }

    @Test
    void poll_shouldDueARefreshedRoomGroupWithinNinetyToHundredTenPercentOfItsRefresh() {
        tick(roomA);
        dueNow(ZoomAccountState.room(roomA, ZoomAccountState.USER));
        ZoomAccountPoller lowest = poller();
        lowest.random = () -> 0.0;
        lowest.poll(batchScope(roomA));
        CachedResponse low = cached(ZoomAccountState.room(roomA, ZoomAccountState.USER));
        dueNow(ZoomAccountState.room(roomA, ZoomAccountState.USER));
        ZoomAccountPoller middle = poller();
        middle.random = () -> 0.5;

        middle.poll(batchScope(roomA));

        CachedResponse mid = cached(ZoomAccountState.room(roomA, ZoomAccountState.USER));
        long refresh = Duration.ofHours(1).toMillis();
        assertEquals(refresh * 9 / 10, low.due() - low.at());
        assertEquals(refresh, mid.due() - mid.at());
    }

    @Test
    void poll_shouldDueTheAccountSettingsByTheRoomSettingsRefresh() {
        long refresh = 60_000L + ThreadLocalRandom.current().nextInt(3_600_000);
        settings = TestSettings.withCredentials("displayAccountSettings", "true", "roomSettingsRetrievalTimeout", String.valueOf(refresh));
        zoom.answer("rooms/account_settings", "{\"zoom_rooms\":{\"upcoming_meeting_alert\":true}}");

        account(roomA);

        CachedResponse meeting = cached(ZoomAccountState.account("meeting"));
        assertEquals(refresh, meeting.due() - meeting.at());
    }

    @Test
    void poll_shouldKeepTheBlockInTheAccountCache_whenLiveMeetingDetailsAnswer429() {
        settings = TestSettings.withCredentials("displayLiveMeetingDetails", "true");
        long blockedUntil = System.currentTimeMillis() + 60_000 + ThreadLocalRandom.current().nextInt(3_600_000);
        zoom = zoomWithLiveDetails(new MetricsLimit(9_000, blockedUntil), new CommandFailureException("zoom", "live", "limit", 429));
        zoom.tellMetricsLimit(new MetricsLimit(9_000, 0L));

        tick(roomA);
        account(roomA);

        assertEquals(blockedUntil, book().bucket(Bucket.DASHBOARD_DAY).blockedUntil());
        assertEquals(Mode.EXHAUSTED, book().bucket(Bucket.DASHBOARD_DAY).mode());
    }

    @Test
    void poll_shouldEstimateTheOtherAppsDashboardRequests_fromTheSecondPollWithADashboardRequest() {
        int remaining = 10_000 + ThreadLocalRandom.current().nextInt(50_000);
        zoom.tellLowestDashboardRemaining(remaining);
        PollResult first = account(roomA);
        dashboardSeenMinutesAgo(10);
        dueNow(ZoomAccountState.METRICS);
        zoom = zoom();
        zoom.tellLowestDashboardRemaining(remaining - 1 - 100);

        PollResult second = account(roomA);

        assertFalse(statistics(first).containsKey(OTHER_APPS), "one snapshot measures nothing");
        assertEquals("10.0", statistics(second).get(OTHER_APPS), "100 requests in 10 minutes, the poll's own metrics request left out");
    }

    @Test
    void poll_shouldSmoothTheEstimate_whenAnEarlierOneIsStored() {
        int remaining = 10_000 + ThreadLocalRandom.current().nextInt(50_000);
        zoom.tellLowestDashboardRemaining(remaining);
        account(roomA);
        writeBook(0, 10.0, Bucket.DASHBOARD_DAY, new BucketState(Mode.NORMAL, 1.0, remaining, System.currentTimeMillis() - 600_000, null, 0));
        dueNow(ZoomAccountState.METRICS);
        zoom = zoom();
        zoom.tellLowestDashboardRemaining(remaining - 1 - 200);

        PollResult result = account(roomA);

        assertEquals("13.0", statistics(result).get(OTHER_APPS), "0.3 x 20 per minute + 0.7 x 10");
    }

    @Test
    void poll_shouldReportNoEstimateAndNoError_whenTheRemainderWentUp() {
        zoom.tellLowestDashboardRemaining(100);
        account(roomA);
        dashboardSeenMinutesAgo(10);
        dueNow(ZoomAccountState.METRICS);
        zoom = zoom();
        int reset = 10_000 + ThreadLocalRandom.current().nextInt(50_000);
        zoom.tellLowestDashboardRemaining(reset);

        PollResult result = account(roomA);

        assertTrue(result.getErrors().isEmpty(), result.getErrors().toString());
        assertFalse(statistics(result).containsKey(OTHER_APPS));
        assertEquals(reset, book().bucket(Bucket.DASHBOARD_DAY).remaining(), "the new day's remainder");
    }

    @Test
    void poll_shouldReportTheStoredEstimateAndKeepTheSnapshot_whenThePollMadeNoDashboardRequest() {
        zoom.tellLowestDashboardRemaining(9_000);
        account(roomA);
        BucketState stored = new BucketState(Mode.NORMAL, 1.0, 9_000, NOON - 60_000, 30_000, 0);
        writeBook(0, 12.34, Bucket.DASHBOARD_DAY, stored);
        zoom = zoom();
        ZoomAccountPoller atNoon = poller();
        atNoon.clock = () -> NOON;

        PollResult result = atNoon.poll(scope(roomA));

        assertEquals(0, zoom.count("metrics/"));
        assertEquals("12.3", statistics(result).get(OTHER_APPS));
        assertEquals("9000", statistics(result).get("DashboardMetricsDailyRateLimitRemaining"));
        assertEquals(12.34, book().othersPerMinute());
        assertEquals(stored.remaining(), book().bucket(Bucket.DASHBOARD_DAY).remaining());
        assertEquals(stored.observedAt(), book().bucket(Bucket.DASHBOARD_DAY).observedAt());
    }

    @Test
    void poll_shouldEstimateFromTheLowestRemainder_whenTheLastDashboardResponseToldAHigherOne() {
        int remaining = 10_000 + ThreadLocalRandom.current().nextInt(50_000);
        zoom.tellLowestDashboardRemaining(remaining);
        account(roomA);
        dashboardSeenMinutesAgo(10);
        dueNow(ZoomAccountState.METRICS);
        zoom = zoom();
        zoom.tellLowestDashboardRemaining(remaining - 1 - 100);
        zoom.tellMetricsLimit(new MetricsLimit(remaining - 1 - 100 + 2, 0L));

        PollResult result = account(roomA);

        assertEquals("10.0", statistics(result).get(OTHER_APPS));
    }

    @Test
    void poll_shouldStartANewBookWithoutAnError_whenTheBookEntryIsUnreadable() {
        // e.g. written by a later version during a rollout: no reason to mark the connection failing
        cache.put(ZoomAccountState.BUDGET, "{\"level\":\"" + UUID.randomUUID() + "\"}", CYCLE);
        int remaining = 10_000 + ThreadLocalRandom.current().nextInt(50_000);
        zoom.tellLowestDashboardRemaining(remaining);

        PollResult result = account(roomA);

        assertTrue(result.getErrors().isEmpty(), result.getErrors().toString());
        assertFalse(statistics(result).containsKey(OTHER_APPS));
        assertEquals(remaining, book().bucket(Bucket.DASHBOARD_DAY).remaining());
    }

    @Test
    void account_shouldMapEveryCompleteRoom_thenNoneAndReadNoGroupOrOverrideKey_whenNothingChanged() {
        zoom.answer("rooms/" + roomB + "/devices", "{\"devices\":[]}");
        tick(roomA, roomB);

        PollResult first = account(roomA, roomB);
        reads.clear();
        PollResult second = account(roomA, roomB);

        assertEquals(Set.of(roomA, roomB), ids(first));
        assertTrue(second.getDevices().isEmpty(), ids(second).toString());
        assertTrue(reads.stream().noneMatch(key -> key.startsWith("room:") || key.startsWith("override:")), reads.toString());
        assertEquals(Set.of(roomA, roomB), second.getListed());
        assertEquals("2", monitoredDevices(second), "the devices the poll covers, reported this tick or not");
    }

    @Test
    void account_shouldMapOnlyTheRoomWhoseStatusChanged_whenTheRoomsListChanges() {
        zoom.answer("rooms/" + roomB + "/devices", "{\"devices\":[]}");
        tick(roomA, roomB);
        account(roomA, roomB);
        // both refreshed, the metrics last: room A's status still comes from them
        dueNow(ZoomAccountState.ROOMS);
        dueNow(ZoomAccountState.METRICS);
        zoom = zoom().answer("rooms?", "{\"rooms\":[" + room(roomA, userA) + "," + room(roomB, userB).replace("Available", "Offline") + "]}");

        PollResult result = account(roomA, roomB);

        assertEquals(Set.of(roomB), ids(result));
    }

    @Test
    void account_shouldReportAnUnchangedRoomAgainTwoToFourMinutesAfterItsFirstReport_andNeverLaterThanTheReportInterval() {
        tick(roomA);
        long start = System.currentTimeMillis();
        double draw = ThreadLocalRandom.current().nextDouble();
        List<Integer> reportedAt = new ArrayList<>();

        for (int minute = 0; minute <= 15; minute++) {
            ZoomAccountPoller poller = poller();
            long now = start + minute * CYCLE.toMillis();
            poller.clock = () -> now;
            poller.random = () -> draw;
            if (!poller.poll(scope(roomA)).getDevices().isEmpty()) {
                reportedAt.add(minute);
            }
        }

        assertEquals(0, reportedAt.get(0), reportedAt.toString());
        assertTrue(reportedAt.get(1) >= 2 && reportedAt.get(1) <= 4, "drawn " + draw + ": " + reportedAt);
        for (int i = 1; i < reportedAt.size(); i++) {
            assertTrue(reportedAt.get(i) - reportedAt.get(i - 1) <= 4, "never later than the report interval less a cycle: " + reportedAt);
        }
    }

    @Test
    void account_shouldReportEveryRoomEveryTick_whenTheReportIntervalIsOneCycle() {
        zoom.answer("rooms/" + roomB + "/devices", "{\"devices\":[]}");
        tick(roomA, roomB);
        long start = System.currentTimeMillis();

        for (int minute = 0; minute < 3; minute++) {
            ZoomAccountPoller poller = poller();
            long now = start + minute * CYCLE.toMillis();
            poller.clock = () -> now;
            epoch += CYCLE.toMillis();

            PollResult result = poller.poll(new PollScope(Set.of(roomA, roomB), CYCLE, CYCLE, epoch));

            assertEquals(Set.of(roomA, roomB), ids(result), "minute " + minute);
        }
    }

    @Test
    void account_shouldListEveryRoomAndTheRoomDevicesOfItsLastReport_whenItMapsNoRoom() {
        settings = TestSettings.withCredentials("includeRoomDevices", "true");
        zoom.answer("rooms/" + roomB + "/devices", "{\"devices\":[]}");
        tick(roomA, roomB);

        PollResult mapped = account(roomA, roomB, "d1");
        PollResult unchanged = account(roomA, roomB, "d1");

        assertEquals(Set.of(roomA, roomB, "d1"), ids(mapped));
        assertTrue(unchanged.getDevices().isEmpty(), ids(unchanged).toString());
        assertEquals(Set.of(roomA, roomB, "d1"), unchanged.getListed());
        assertEquals(mapped.getListed(), unchanged.getListed());
        assertEquals("3", monitoredDevices(unchanged));
    }

    @Test
    void account_shouldMapEveryRoom_whenTheLevelCrossesFourEitherWay() {
        zoom.answer("rooms/" + roomB + "/devices", "{\"devices\":[]}");
        tick(roomA, roomB);
        account(roomA, roomB);

        writeBook(4, Bucket.LIGHT, new BucketState(Mode.NORMAL, 1.0, null, null, null, 0));
        PollResult up = account(roomA, roomB);
        writeBook(4, Bucket.LIGHT, new BucketState(Mode.NORMAL, 1.0, null, null, null, 0));
        PollResult stays = account(roomA, roomB);
        writeBook(3, Bucket.LIGHT, new BucketState(Mode.NORMAL, 1.0, null, null, null, 0));
        PollResult down = account(roomA, roomB);

        assertEquals(Set.of(roomA, roomB), ids(up));
        assertTrue(stays.getDevices().isEmpty(), ids(stays).toString());
        assertEquals(Set.of(roomA, roomB), ids(down));
    }

    @Test
    void account_shouldKeepNoEntryForAnIncompleteRoom_soItReportsItOnceComplete() {
        account(roomA);
        batch(roomA);

        PollResult result = account(roomA);

        assertEquals(Set.of(roomA), ids(result), "nothing was cached at the first call: the room had no report to compare with");
    }

    @Test
    void account_shouldReturnAnUnchangedRoomAsDueNowReadingOnlyItsLiveMeetingKey_whenItsLiveMeetingDetailsAreDue() {
        settings = TestSettings.withCredentials("displayLiveMeetingDetails", "true");
        zoom.answer("metrics/zoomrooms/" + roomA, "{\"live_meeting\":{\"host\":\"Room\"}}");
        zoom.tellMetricsLimit(new MetricsLimit(9_000, 0L));
        tick(roomA);
        account(roomA);
        dueNow(ZoomAccountState.room(roomA, ZoomAccountState.LIVE));
        reads.clear();

        PollResult result = account(roomA);

        assertTrue(result.getDevices().isEmpty(), ids(result).toString());
        assertEquals(Set.of(roomA), result.getDueAt().keySet());
        assertEquals(List.of(ZoomAccountState.room(roomA, ZoomAccountState.LIVE)),
                reads.stream().filter(key -> key.startsWith("room:") || key.startsWith("override:")).toList());
    }

    @Test
    void account_shouldMapAnUnchangedRoomAWebhookAskedAbout_withItsOverridesInCall_andSkipTheOthers() {
        zoom.answer("rooms/" + roomB + "/devices", "{\"devices\":[]}");
        tick(roomA, roomB);
        account(roomA, roomB);
        state().write(ZoomAccountState.override(roomA), new InCallOverride(false, System.currentTimeMillis()));
        epoch += CYCLE.toMillis();

        PollResult result = poller().poll(new PollScope(Set.of(roomA, roomB), CYCLE, REPORT, epoch, Set.of(roomA)));

        assertEquals(Set.of(roomA), ids(result), "room B is unchanged and was not asked about");
        assertFalse(inCall(result.getDevices().get(0)), "the webhook's inCall over the metrics' meeting");
    }

    @Test
    void account_shouldDrawTheFirstReportsSpread_afterTheLevelCrossedFour() {
        tick(roomA);
        long start = System.currentTimeMillis();

        boolean[] reported = new boolean[4];
        for (int minute = 0; minute < 4; minute++) {
            if (minute > 0) {
                writeBook(4, Bucket.LIGHT, new BucketState(Mode.NORMAL, 1.0, null, null, null, 0));
            }
            ZoomAccountPoller poller = poller();
            long now = start + minute * CYCLE.toMillis();
            poller.clock = () -> now;
            poller.random = () -> 0.0;
            reported[minute] = !poller.poll(scope(roomA)).getDevices().isEmpty();
        }

        assertTrue(reported[1], "crossed at minute 1");
        assertFalse(reported[2]);
        assertTrue(reported[3], "half of four minutes after the crossing, not 3.2");
    }

    @Test
    void account_shouldMapEveryRoom_whenTheConnectionsSettingsChanged() {
        zoom.answer("rooms/" + roomB + "/devices", "{\"devices\":[]}");
        tick(roomA, roomB);
        account(roomA, roomB);
        settings = TestSettings.withCredentials("includeRoomDevicesInCalls", "true");

        PollResult result = account(roomA, roomB);

        assertEquals(Set.of(roomA, roomB), ids(result));
    }

    @Test
    void account_shouldMapEveryRoom_whenTheLevelLeavesZeroWithLiveMeetingDetailsOn() {
        settings = TestSettings.withCredentials("displayLiveMeetingDetails", "true");
        zoom.answer("rooms/" + roomB + "/devices", "{\"devices\":[]}").answer("metrics/zoomrooms/" + roomA, "{\"live_meeting\":{\"host\":\"Room\"}}");
        zoom.tellMetricsLimit(new MetricsLimit(9_000, 0L));
        tick(roomA, roomB);
        account(roomA, roomB);
        writeBook(1, Bucket.LIGHT, new BucketState(Mode.NORMAL, 1.0, null, null, null, 0));

        PollResult result = account(roomA, roomB);

        assertEquals(Set.of(roomA, roomB), ids(result));
    }

    @Test
    void account_shouldMapEveryRoom_whenTheDashboardRemainderFallsBelowTheLiveMeetingThreshold() {
        settings = TestSettings.withCredentials("displayLiveMeetingDetails", "true");
        zoom.answer("rooms/" + roomB + "/devices", "{\"devices\":[]}").answer("metrics/zoomrooms/" + roomA, "{\"live_meeting\":{\"host\":\"Room\"}}");
        zoom.tellMetricsLimit(new MetricsLimit(9_000, 0L));
        tick(roomA, roomB);
        account(roomA, roomB);
        zoom.tellMetricsLimit(new MetricsLimit(4_000, 0L));

        PollResult result = account(roomA, roomB);

        assertEquals(Set.of(roomA, roomB), ids(result));
    }

    @Test
    void account_shouldKeepWhatItReported_whenTheScopeIsEmpty() {
        zoom.answer("rooms/" + roomB + "/devices", "{\"devices\":[]}");
        tick(roomA, roomB);
        account(roomA, roomB);
        account();

        PollResult result = account(roomA, roomB);

        assertTrue(result.getDevices().isEmpty(), ids(result).toString());
    }

    @Test
    void batch_shouldReportTheRoom_whenTwoOfItsSettingsFlippedInOppositeDirections() throws Exception {
        settings = TestSettings.withCredentials("displayRoomSettings", "true");
        String before = "{\"meeting\":{\"display_meeting_list\":true,\"hide_id_for_private_meeting\":false}}";
        String after = "{\"meeting\":{\"display_meeting_list\":false,\"hide_id_for_private_meeting\":true}}";
        ObjectMapper json = new ObjectMapper();
        assertEquals(json.readTree(before).hashCode(), json.readTree(after).hashCode(), "a case Jackson's node hash cannot tell apart");
        zoom.answer("rooms/" + roomA + "/settings", before);
        tick(roomA);
        dueNow(ZoomAccountState.room(roomA, ZoomAccountState.SETTINGS));
        zoom = zoom().answer("rooms/" + roomA + "/settings", after);

        PollResult result = batch(roomA);

        assertEquals(Set.of(roomA), ids(result));
    }

    @Test
    void account_shouldReportARoomAsTheBatchMappedItFromTheSameCache() {
        state().write(ZoomAccountState.override(roomA), new InCallOverride(false, System.currentTimeMillis()));
        PollResult batch = tick(roomA);

        PollResult account = account(roomA);

        AggregatedDevice expected = batch.getDevices().get(0);
        AggregatedDevice actual = account.getDevices().get(0);
        assertEquals(expected.getProperties(), actual.getProperties());
        assertEquals(expected.getControllableProperties(), actual.getControllableProperties());
        assertFalse(inCall(actual), "the webhook's inCall over the metrics' meeting");
        assertEquals(batch.getObservedAt(), account.getObservedAt());
    }

    @Test
    void batch_shouldNotReportTheRoom_whenItsRefreshedGroupCameBackWithTheSameBody() {
        tick(roomA);
        dueNow(ZoomAccountState.room(roomA, ZoomAccountState.USER));
        zoom = zoom();

        PollResult result = batch(roomA);

        assertEquals(1, zoom.count("users/"));
        assertTrue(result.getDevices().isEmpty(), ids(result).toString());
        assertEquals(Set.of(roomA), result.getDueAt().keySet(), "finished, due again later");
    }

    @Test
    void batch_shouldReportTheRoom_whenItsRefreshedGroupCameBackWithADifferentBody() {
        tick(roomA);
        dueNow(ZoomAccountState.room(roomA, ZoomAccountState.USER));
        zoom = zoom().answer("users/", "{\"role_name\":\"Member\",\"email\":\"room@example.com\"}");

        PollResult result = batch(roomA);

        assertEquals("Member", result.getDevices().get(0).getProperties().get("RoomUserDetails#RoleName"));
    }

    @Test
    void batch_shouldReportTheRoom_whenItsWebhookInCallChanged() {
        tick(roomA);
        state().write(ZoomAccountState.override(roomA), new InCallOverride(false, System.currentTimeMillis()));

        PollResult result = batch(roomA);

        assertFalse(inCall(result.getDevices().get(0)));
    }

    @Test
    void usageLine_shouldShowEachCategoryWithTheHeadersItGot_onOneLine() {
        Map<ApiUsage.Category, ApiUsage.CategoryUsage> categories = new HashMap<>();
        categories.put(ApiUsage.Category.TOKEN, new ApiUsage.CategoryUsage(1, 0, new ApiUsage.RateLimitHeaders(null, null, null, null, null)));
        categories.put(ApiUsage.Category.MEDIUM, new ApiUsage.CategoryUsage(15, 2, null));
        categories.put(ApiUsage.Category.RESOURCE_INTENSIVE, new ApiUsage.CategoryUsage(1, 0,
                new ApiUsage.RateLimitHeaders("Heavy", null, "60000", "56763", null)));
        categories.put(ApiUsage.Category.LIGHT, new ApiUsage.CategoryUsage(4, 0,
                new ApiUsage.RateLimitHeaders(null, "Daily-limit", null, null, "2026-12-06T00:00:00Z")));

        Map<Bucket, BucketState> buckets = new EnumMap<>(Bucket.class);
        buckets.put(Bucket.MEDIUM, new BucketState(Mode.BACKOFF, 0.6000000001, null, null, null, 0));
        buckets.put(Bucket.DASHBOARD_DAY, new BucketState(Mode.ECONOMY, 1.0, 56763, 1L, 60_000, 0));

        String line = ZoomAccountPoller.usageLine(new ApiUsage(categories, 7296, 56763), new BudgetBook(1, null, 0, buckets, 0, 0), 92, 4, 2, 3);

        assertEquals("Zoom poll usage: LIGHT 4 req 0x429 type=Daily-limit retryAfter=2026-12-06T00:00:00Z; MEDIUM 15 req 2x429; "
                + "RESOURCE_INTENSIVE 1 req 0x429 category=Heavy limit=60000 remaining=56763; TOKEN 1 req 0x429; "
                + "budget level=1 LIGHT=NORMAL MEDIUM=BACKOFF/0.6 HEAVY=NORMAL RI_MINUTE=NORMAL DASHBOARD_DAY=ECONOMY "
                + "network=7296ms mapping=92ms rooms=4 mapped=2 devices=3", line);
    }

    /**
     * {@link #zoom()}, except that live meeting details make the client learn {@code told}, as the real one does from the response
     * headers, and fail with {@code failure}. Records the live meeting details requests only.
     */
    private FakeZoomApi zoomWithLiveDetails(MetricsLimit told, Exception failure) {
        FakeZoomApi answering = zoom();
        return new FakeZoomApi() {
            @Override
            public JsonNode get(String path) throws Exception {
                if (path.startsWith("metrics/zoomrooms/")) {
                    requests().add(path);
                    tellMetricsLimit(told);
                    throw failure;
                }
                return answering.get(path);
            }
        };
    }

    private ZoomAccountPoller poller() {
        return poller(zoom, resources.workPool());
    }

    /**
     * A poller whose limiter never waits: pacing is the limiter's and the feeder's tests' business.
     */
    private ZoomAccountPoller poller(ZoomApi api, Executor workPool) {
        ZoomAccountPoller poller = new ZoomAccountPoller(settings, api, state(), workPool);
        poller.limiters = pace -> {
            startingPaces.add(pace);
            return new RateLimiter(pace, () -> 0L, nanos -> {
            });
        };
        return poller;
    }

    private ZoomAccountState state() {
        return new ZoomAccountState(cache);
    }

    /**
     * The account-level call of a new tick.
     */
    private PollScope scope(String... devices) {
        epoch += CYCLE.toMillis();
        return new PollScope(new HashSet<>(Arrays.asList(devices)), CYCLE, REPORT, epoch);
    }

    /**
     * Batch 0 of the last tick, polling {@code rooms} at the whole pace, with an hour to go.
     */
    private PollScope batchScope(String... rooms) {
        Set<String> units = new HashSet<>(Arrays.asList(rooms));
        return new PollScope(units, CYCLE, REPORT, epoch, 0, Instant.now().plus(Duration.ofHours(1)), 1, units);
    }

    private PollResult account(String... devices) {
        return poller().poll(scope(devices));
    }

    private PollResult batch(String... rooms) {
        return poller().poll(batchScope(rooms));
    }

    /**
     * A tick with one batch of {@code rooms}: the account-level call, then the batch, whose result it returns.
     */
    private PollResult tick(String... rooms) {
        account(rooms);
        return batch(rooms);
    }

    /**
     * Makes a cached response due now, keeping it: its cooldown has passed.
     */
    private void dueNow(String key) {
        ZoomAccountState state = state();
        CachedResponse cached = state.read(key, CachedResponse.class);
        state.write(key, new CachedResponse(cached.at(), 0L, cached.body()));
    }

    private CachedResponse cached(String key) {
        return state().read(key, CachedResponse.class);
    }

    /** The usage the last tick's batch 0 wrote. */
    private BatchUsage cachedUsage() {
        return state().read(ZoomAccountState.usage(epoch - CYCLE.toMillis(), 0), BatchUsage.class);
    }

    private BudgetBook book() {
        return state().read(ZoomAccountState.BUDGET, BudgetBook.class);
    }

    private void writeBook(int level, Bucket bucket, BucketState bucketState) {
        writeBook(level, null, bucket, bucketState);
    }

    private void writeBook(int level, Double othersPerMinute, Bucket bucket, BucketState bucketState) {
        writeBook(level, othersPerMinute, bucket, bucketState, 0);
    }

    private void writeBook(int level, Double othersPerMinute, Bucket bucket, BucketState bucketState, int metricsPages) {
        Map<Bucket, BucketState> buckets = new EnumMap<>(Bucket.class);
        buckets.put(bucket, bucketState);
        state().write(ZoomAccountState.BUDGET, new BudgetBook(level, othersPerMinute, 0, buckets, 0, metricsPages));
    }

    /**
     * Moves the time the book's Dashboard remainder was seen back by {@code minutes}.
     */
    private void dashboardSeenMinutesAgo(int minutes) {
        BudgetBook book = book();
        BucketState day = book.bucket(Bucket.DASHBOARD_DAY);
        writeBook(book.level(), book.othersPerMinute(), Bucket.DASHBOARD_DAY, new BucketState(day.mode(), day.pace(), day.remaining(),
                day.observedAt() - minutes * 60_000L, day.limit(), day.blockedUntil()));
    }

    private static RateLimitedException perSecond429() {
        return new RateLimitedException(new CommandFailureException("zoom", "request", "limit", 429), ApiUsage.Category.MEDIUM, true);
    }

    private static Set<String> ids(PollResult result) {
        return result.getDevices().stream().map(AggregatedDevice::getDeviceId).collect(Collectors.toSet());
    }

    private static boolean inCall(AggregatedDevice device) {
        return ((EndpointStatistics) device.getMonitoredStatistics().get(0)).isInCall();
    }

    private static String monitoredDevices(PollResult result) {
        return ((ExtendedStatistics) result.getAggregatorStatistics().get(0)).getDynamicStatistics().get("MonitoredDevicesTotal");
    }

    private static Map<String, String> statistics(PollResult result) {
        return ((ExtendedStatistics) result.getAggregatorStatistics().get(0)).getStatistics();
    }

    private static String room(String roomId, String userId) {
        return "{\"room_id\":\"" + roomId + "\",\"id\":\"" + userId + "\",\"name\":\"Room " + roomId + "\",\"status\":\"Available\"}";
    }
}
