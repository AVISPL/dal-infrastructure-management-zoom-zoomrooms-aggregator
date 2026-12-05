/* Copyright (c) 2026 AVI-SPL Inc. All Rights Reserved. */
package com.avispl.symphony.dal.monitoring.zoom.poll;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletionService;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;

import javax.security.auth.login.FailedLoginException;

import com.avispl.symphony.dal.monitoring.zoom.api.ApiUsage;
import com.avispl.symphony.dal.monitoring.zoom.api.RateLimitedException;
import com.avispl.symphony.dal.monitoring.zoom.api.ZoomApi;
import com.avispl.symphony.dal.monitoring.zoom.state.MetricsLimit;
import com.fasterxml.jackson.databind.JsonNode;

/**
 * Feeder
 * <p>
 * One adapter call's way to Zoom. {@link #run} hands tasks to the host's work pool no faster than the {@link RateLimiter} allows, waiting
 * on the calling thread, and decides on the calling thread what a task's 429 or refused login means: a pool thread never sleeps, retries
 * or renews the token. Its {@link ZoomApi} methods are the calling thread's own requests (the rooms list, the metrics, the account
 * settings, a control), paced and decided the same way.
 *
 * @author Mykola.Matsishin / Symphony Dev Team<br>
 * Created on 2026-12-05
 * @since 0.1.0
 */
public class Feeder implements ZoomApi {

    private final Executor workPool;
    private final RateLimiter limiter;
    private final ZoomApi api;
    /** Set by the calling thread when the call ends early, read by the tasks still running on the pool. */
    private volatile boolean cancelled;
    /** Whether this call renewed the token; the calling thread's only. */
    private boolean renewed;

    /**
     * @param workPool the host's work pool
     * @param api the client the requests go through
     */
    public Feeder(Executor workPool, RateLimiter limiter, ZoomApi api) {
        this.workPool = workPool;
        this.limiter = limiter;
        this.api = api;
    }

    /**
     * A task making {@code cost} requests (per category) by {@code work}.
     */
    public static <T> Task<T> task(Map<ApiUsage.Category, Integer> cost, Callable<T> work) {
        return new Task<>() {
            @Override
            public Map<ApiUsage.Category, Integer> cost() {
                return cost;
            }

            @Override
            public T call() throws Exception {
                return work.call();
            }
        };
    }

    /**
     * The results of {@code tasks}, in their order, run on the work pool. A task ended by a per-second 429 runs once more, at the end of
     * the queue, after the limiter slowed its category down; one ended by a 429 again, or by a daily or per-minute one, has a {@code null}
     * result. The first refused login renews the token and runs again the tasks submitted before the renewal. A login refused after
     * that, an unreachable API, an interrupt or any other failure stops the call and is rethrown: tasks not started are cancelled, tasks
     * running stop at their next request ({@link #checkNotCancelled()}). A task whose slot would start after the limiter's
     * {@link RateLimiter#deadline deadline} is not submitted, nor any after it: its result is {@code null}; tasks running then finish.
     */
    public <T> List<T> run(List<? extends Task<T>> tasks) throws Exception {
        List<T> results = new ArrayList<>(Collections.nCopies(tasks.size(), null));
        Deque<Run<T>> queue = new ArrayDeque<>();
        for (int i = 0; i < tasks.size(); i++) {
            queue.add(new Run<>(i, tasks.get(i)));
        }
        CompletionService<Run<T>> completion = new ExecutorCompletionService<>(workPool);
        List<Future<Run<T>>> futures = new ArrayList<>();
        int running = 0;
        boolean finished = false;
        try {
            while (!queue.isEmpty() || running > 0) {
                Future<Run<T>> done = queue.isEmpty() ? completion.take() : completion.poll();
                if (done != null) {
                    running--;
                    settle(outcome(done), queue, results);
                    continue;
                }
                Run<T> next = queue.poll();
                if (!limiter.acquire(next.task.cost())) {
                    queue.clear();
                    continue;
                }
                api.token();
                next.afterRenewal = renewed;
                futures.add(submit(completion, next));
                running++;
            }
            finished = true;
            return results;
        } finally {
            if (!finished) {
                cancelled = true;
                // a running task stops at its next request; the pool's threads are the host's, never interrupted
                futures.forEach(future -> future.cancel(false));
            }
        }
    }

    /**
     * Throws once the call has ended early: a task checks it before each request.
     */
    public void checkNotCancelled() {
        if (cancelled) {
            throw new CancellationException("The adapter call has ended");
        }
    }

    @Override
    public JsonNode get(String path) throws Exception {
        return direct(path, () -> api.get(path));
    }

    @Override
    public void patch(String path, Object body) throws Exception {
        direct(path, () -> {
            api.patch(path, body);
            return null;
        });
    }

    @Override
    public void token() throws Exception {
        api.token();
    }

    @Override
    public void renewToken() throws Exception {
        renewed = true;
        api.renewToken();
    }

    @Override
    public MetricsLimit metricsLimit() {
        return api.metricsLimit();
    }

    @Override
    public ApiUsage usage() {
        return api.usage();
    }

    /**
     * {@code request} on the calling thread, charged to the limiter first. A per-second 429 is sent once more after the limiter slowed
     * down; the call's first refused login renews the token and sends it once more.
     */
    private <T> T direct(String path, Callable<T> request) throws Exception {
        boolean retried = false;
        while (true) {
            limiter.acquire(Map.of(ApiUsage.Category.of(path), 1));
            api.token();
            try {
                return request.call();
            } catch (RateLimitedException e) {
                if (!e.isPerSecond() || retried) {
                    throw e;
                }
                limiter.backOff(e.getCategory());
                retried = true;
            } catch (FailedLoginException e) {
                if (renewed) {
                    throw e;
                }
                renewToken();
            }
        }
    }

    private <T> void settle(Run<T> run, Deque<Run<T>> queue, List<T> results) throws Exception {
        Exception failure = run.failure;
        if (failure == null) {
            results.set(run.index, run.value);
            return;
        }
        if (failure instanceof RateLimitedException limited) {
            // not an error: the task keeps what it had, e.g. a room its cached data
            if (limited.isPerSecond()) {
                limiter.backOff(limited.getCategory());
                if (!run.retried) {
                    run.retried = true;
                    queue.add(run);
                }
            }
            return;
        }
        if (failure instanceof FailedLoginException && !run.afterRenewal) {
            if (!renewed) {
                renewToken();
            }
            queue.add(run);
            return;
        }
        throw failure;
    }

    private static <T> Future<Run<T>> submit(CompletionService<Run<T>> completion, Run<T> run) throws InterruptedException {
        try {
            return completion.submit(run);
        } catch (RejectedExecutionException e) {
            // the host's per-call cap rejects a submit interrupted while waiting for a free slot, keeping the interrupt flag
            if (Thread.interrupted()) {
                InterruptedException interrupted = new InterruptedException("Interrupted while waiting for a free slot of the work pool");
                interrupted.initCause(e);
                throw interrupted;
            }
            throw e;
        }
    }

    private static <T> Run<T> outcome(Future<Run<T>> done) throws InterruptedException {
        try {
            return done.get();
        } catch (ExecutionException e) {
            // a Run catches every Exception: only an Error gets here
            throw new IllegalStateException(e.getCause());
        }
    }

    /**
     * Work the feeder runs on a pool thread, start to finish: no sleep, no retry, no token renewal. A 429 or a refused login ends it with
     * that exception; the feeder may then run the same object again, so a task keeps what it has done and goes on from there.
     */
    public interface Task<T> extends Callable<T> {

        /**
         * Requests per category the next run makes, charged to the limiter before it is submitted.
         */
        Map<ApiUsage.Category, Integer> cost();
    }

    /**
     * One submission of a task. The pool thread writes the outcome, the calling thread reads it once the submission is done; the flags
     * are the calling thread's only.
     */
    private static final class Run<T> implements Callable<Run<T>> {

        private final int index;
        private final Task<T> task;
        private T value;
        private Exception failure;
        /** Whether a per-second 429 already ran it again. */
        private boolean retried;
        /** Whether it was submitted after the call renewed the token. */
        private boolean afterRenewal;

        private Run(int index, Task<T> task) {
            this.index = index;
            this.task = task;
        }

        @Override
        public Run<T> call() {
            failure = null;
            try {
                value = task.call();
            } catch (Exception e) {
                failure = e;
            }
            return this;
        }
    }
}
