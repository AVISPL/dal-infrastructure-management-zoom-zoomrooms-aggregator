/* Copyright (c) 2026 AVI-SPL Inc. All Rights Reserved. */
package com.avispl.symphony.dal.monitoring.zoom.poll;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;

import javax.security.auth.login.FailedLoginException;

import org.junit.jupiter.api.Test;

import com.avispl.symphony.api.dal.error.CommandFailureException;
import com.avispl.symphony.api.dal.error.ResourceNotReachableException;
import com.avispl.symphony.dal.monitoring.zoom.FakeZoomApi;
import com.avispl.symphony.dal.monitoring.zoom.api.ApiUsage.Category;
import com.avispl.symphony.dal.monitoring.zoom.api.RateLimitedException;

/**
 * FeederTest
 *
 * @author Mykola.Matsishin / Symphony Dev Team<br>
 * Created on 2026-12-05
 * @since 0.1.0
 */
class FeederTest {

    private static final Map<Category, Integer> ONE_MEDIUM = Map.of(Category.MEDIUM, 1);
    private static final long MEDIUM_SPACING = 66_666_667L;

    private long now;
    private final List<Long> waits = new ArrayList<>();
    private final RateLimiter limiter = new RateLimiter(() -> now, nanos -> {
        waits.add(nanos);
        now += nanos;
    });
    private final FakeZoomApi zoom = new FakeZoomApi();
    private final List<Long> submittedAt = new ArrayList<>();
    private final Executor recording = task -> {
        submittedAt.add(now);
        task.run();
    };

    @Test
    void run_shouldSubmitNoFasterThanTheLimiterAllows_andReturnTheResultsInOrder() throws Exception {
        String a = UUID.randomUUID().toString();
        String b = UUID.randomUUID().toString();
        String c = UUID.randomUUID().toString();

        List<String> results = new Feeder(recording, limiter, zoom).run(List.of(Feeder.task(ONE_MEDIUM, () -> a),
                Feeder.task(Map.of(Category.MEDIUM, 2), () -> b), Feeder.task(ONE_MEDIUM, () -> c)));

        assertEquals(List.of(a, b, c), results);
        assertEquals(List.of(0L, MEDIUM_SPACING, 3 * MEDIUM_SPACING), submittedAt, "the second task makes two requests");
    }

    @Test
    void run_shouldReturnTheResultsInTheGivenOrder_whenALaterTaskFinishesFirst() throws Exception {
        String a = UUID.randomUUID().toString();
        String b = UUID.randomUUID().toString();
        List<Runnable> held = new ArrayList<>();
        Executor laterFirst = task -> {
            if (held.isEmpty()) {
                held.add(task);
            } else {
                task.run();
                held.get(0).run();
            }
        };

        List<String> results = new Feeder(laterFirst, limiter, zoom).run(List.of(Feeder.task(ONE_MEDIUM, () -> a),
                Feeder.task(ONE_MEDIUM, () -> b)));

        assertEquals(List.of(a, b), results);
    }

    @Test
    void run_shouldRunAPerSecondLimitedTaskOnceMoreAtTheEndAfterBackingOff_andEndItTheSecondTime() throws Exception {
        List<String> runs = new ArrayList<>();

        List<String> results = new Feeder(recording, limiter, zoom).run(List.of(Feeder.task(ONE_MEDIUM, () -> {
            runs.add("limited");
            throw rateLimited(Category.MEDIUM, true);
        }), Feeder.task(ONE_MEDIUM, () -> {
            runs.add("ok");
            return "ok";
        })));

        assertEquals(Arrays.asList(null, "ok"), results, "no failure: the task ends without a result");
        assertEquals(List.of("limited", "ok", "limited"), runs);
        assertEquals(List.of(0L, MEDIUM_SPACING, 3 * MEDIUM_SPACING), submittedAt, "medium at half its pace after the first 429");
    }

    @Test
    void run_shouldNotRunADailyLimitedTaskAgainNorSlowDown() throws Exception {
        AtomicInteger runs = new AtomicInteger();

        List<String> results = new Feeder(recording, limiter, zoom).run(List.of(Feeder.task(ONE_MEDIUM, () -> {
            runs.incrementAndGet();
            throw rateLimited(Category.MEDIUM, false);
        }), Feeder.task(ONE_MEDIUM, () -> "ok"), Feeder.task(ONE_MEDIUM, () -> "ok")));

        assertEquals(Arrays.asList(null, "ok", "ok"), results);
        assertEquals(1, runs.get());
        assertEquals(List.of(0L, MEDIUM_SPACING, 2 * MEDIUM_SPACING), submittedAt);
    }

    @Test
    void run_shouldRenewTheTokenOnceOnTheCallingThread_andRunTheTasksItRefusedAgain() throws Exception {
        AtomicInteger tokens = new AtomicInteger();
        List<Thread> renewedOn = new CopyOnWriteArrayList<>();
        FakeZoomApi renewing = new FakeZoomApi() {
            @Override
            public void renewToken() throws Exception {
                renewedOn.add(Thread.currentThread());
                super.renewToken();
                tokens.incrementAndGet();
            }
        };
        List<String> values = List.of(UUID.randomUUID().toString(), UUID.randomUUID().toString(), UUID.randomUUID().toString());
        List<Feeder.Task<String>> tasks = new ArrayList<>();
        for (String value : values) {
            tasks.add(Feeder.task(ONE_MEDIUM, () -> {
                if (tokens.get() == 0) {
                    throw new FailedLoginException("token expired");
                }
                return value;
            }));
        }
        ExecutorService pool = Executors.newSingleThreadExecutor();
        List<String> results;
        try {
            results = new Feeder(pool, limiter, renewing).run(tasks);
        } finally {
            pool.shutdownNow();
        }

        assertEquals(values, results);
        assertEquals(List.of(Thread.currentThread()), renewedOn);
    }

    @Test
    void run_shouldStopWithTheLoginError_whenATaskIsRefusedAgainAfterTheRenewal() {
        AtomicInteger runs = new AtomicInteger();
        String message = UUID.randomUUID().toString();
        Feeder feeder = new Feeder(recording, limiter, zoom);

        FailedLoginException failure = assertThrows(FailedLoginException.class, () -> feeder.run(List.of(Feeder.task(ONE_MEDIUM, () -> {
            runs.incrementAndGet();
            throw new FailedLoginException(message);
        }))));

        assertEquals(message, failure.getMessage());
        assertEquals(2, runs.get());
        assertEquals(1, zoom.count(FakeZoomApi.RENEWAL));
    }

    @Test
    void run_shouldStopAndCancelTheTasksNotStarted_whenInterruptedWhileWaitingForTheLimiter() {
        RateLimiter interrupted = new RateLimiter(() -> now, nanos -> {
            throw new InterruptedException();
        });
        AtomicInteger runs = new AtomicInteger();
        List<Runnable> submitted = new ArrayList<>();
        Feeder feeder = new Feeder(submitted::add, interrupted, zoom);

        assertThrows(InterruptedException.class, () -> feeder.run(List.of(Feeder.task(ONE_MEDIUM, runs::incrementAndGet),
                Feeder.task(ONE_MEDIUM, runs::incrementAndGet))));
        submitted.forEach(Runnable::run);

        assertEquals(1, submitted.size(), "the second task waited for the limiter and was never submitted");
        assertEquals(0, runs.get(), "the first was cancelled before it started");
    }

    @Test
    void run_shouldReportAnInterruptWhileWaitingForAFreePoolSlot_asAnInterrupt() {
        Executor full = task -> {
            Thread.currentThread().interrupt();
            throw new RejectedExecutionException("interrupted while waiting for a slot");
        };

        try {
            assertThrows(InterruptedException.class, () -> new Feeder(full, limiter, zoom).run(List.of(Feeder.task(ONE_MEDIUM, () -> "x"))));
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void run_shouldStopTheTasksStillRunningAtTheirNextRequest_whenTheApiIsUnreachable() {
        Feeder feeder = new Feeder(recording, limiter, zoom);

        assertThrows(ResourceNotReachableException.class, () -> feeder.run(List.of(Feeder.task(ONE_MEDIUM, () -> {
            throw new ResourceNotReachableException("zoom down");
        }))));

        assertThrows(CancellationException.class, feeder::checkNotCancelled);
    }

    @Test
    void get_shouldAskOnceMoreAfterBackingOff_andGiveUpTheSecondTime_whenZoomAnswersAPerSecond429() {
        zoom.fail("rooms", rateLimited(Category.MEDIUM, true));

        assertThrows(RateLimitedException.class, () -> new Feeder(recording, limiter, zoom).get("rooms?page_size=10"));

        assertEquals(2, zoom.count("rooms?"));
        assertEquals(List.of(MEDIUM_SPACING), waits);
    }

    @Test
    void get_shouldAskOnce_whenZoomAnswersADailyLimit() {
        zoom.fail("metrics/zoomrooms", rateLimited(Category.RESOURCE_INTENSIVE, false));

        assertThrows(RateLimitedException.class, () -> new Feeder(recording, limiter, zoom).get("metrics/zoomrooms?page_size=10"));

        assertEquals(1, zoom.count("metrics/zoomrooms"));
    }

    @Test
    void get_shouldRenewTheTokenOnceAndAskOnceMore_whenZoomRefusesTheLogin() {
        zoom.fail("rooms", new FailedLoginException("token expired"));

        assertThrows(FailedLoginException.class, () -> new Feeder(recording, limiter, zoom).get("rooms?page_size=10"));

        assertEquals(2, zoom.count("rooms?"));
        assertEquals(1, zoom.count(FakeZoomApi.RENEWAL));
    }

    @Test
    void getAll_shouldChargeEachPageAsItIsAskedFor() throws Exception {
        zoom.answer("rooms?", "{\"rooms\":[{\"room_id\":\"a\"}],\"next_page_token\":\"p2\"}");
        zoom.answer("rooms?page_size=1&next_page_token=p2", "{\"rooms\":[{\"room_id\":\"b\"}]}");

        int rooms = new Feeder(recording, limiter, zoom).getAll("rooms?page_size=1", "rooms").size();

        assertEquals(2, rooms);
        assertEquals(List.of(MEDIUM_SPACING), waits);
    }

    private static RateLimitedException rateLimited(Category category, boolean perSecond) {
        return new RateLimitedException(new CommandFailureException("zoom", "request", "limit", 429), category, perSecond);
    }

    @Test
    void run_shouldSubmitNothingWhoseSlotStartsAfterTheDeadline_andLeaveItsResultEmpty() throws Exception {
        limiter.deadline(MEDIUM_SPACING + 1);
        AtomicInteger runs = new AtomicInteger();

        List<Integer> results = new Feeder(recording, limiter, zoom).run(List.of(Feeder.task(ONE_MEDIUM, runs::incrementAndGet),
                Feeder.task(ONE_MEDIUM, runs::incrementAndGet), Feeder.task(ONE_MEDIUM, runs::incrementAndGet)));

        assertEquals(Arrays.asList(1, 2, null), results);
        assertEquals(List.of(0L, MEDIUM_SPACING), submittedAt);
        assertEquals(List.of(MEDIUM_SPACING), waits, "never waits for a slot past the deadline");
    }
}
