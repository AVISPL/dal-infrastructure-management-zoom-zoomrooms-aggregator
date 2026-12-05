/* Copyright (c) 2026 AVI-SPL Inc. All Rights Reserved. */
package com.avispl.symphony.dal.monitoring.zoom.poll;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.DoubleSupplier;
import java.util.function.Function;
import java.util.function.LongSupplier;

import javax.security.auth.login.FailedLoginException;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;

import com.avispl.symphony.api.dal.cloud.PollResult;
import com.avispl.symphony.api.dal.cloud.PollScope;
import com.avispl.symphony.api.dal.dto.monitor.ExtendedStatistics;
import com.avispl.symphony.api.dal.dto.monitor.aggregator.AggregatedDevice;
import com.avispl.symphony.api.dal.error.CommandFailureException;
import com.avispl.symphony.api.dal.error.ResourceNotReachableException;
import com.avispl.symphony.dal.monitoring.zoom.ConnectionSettings;
import com.avispl.symphony.dal.monitoring.zoom.api.ApiUsage;
import com.avispl.symphony.dal.monitoring.zoom.api.RateLimitedException;
import com.avispl.symphony.dal.monitoring.zoom.api.ZoomApi;
import com.avispl.symphony.dal.monitoring.zoom.mapping.AggregatorStatisticsMapper;
import com.avispl.symphony.dal.monitoring.zoom.mapping.MappedDevice;
import com.avispl.symphony.dal.monitoring.zoom.mapping.PropertyNameConstants;
import com.avispl.symphony.dal.monitoring.zoom.mapping.RoomData;
import com.avispl.symphony.dal.monitoring.zoom.mapping.RoomMapper;
import com.avispl.symphony.dal.monitoring.zoom.state.BatchUsage;
import com.avispl.symphony.dal.monitoring.zoom.state.BudgetBook;
import com.avispl.symphony.dal.monitoring.zoom.state.BudgetBook.Bucket;
import com.avispl.symphony.dal.monitoring.zoom.state.CachedResponse;
import com.avispl.symphony.dal.monitoring.zoom.state.InCallOverride;
import com.avispl.symphony.dal.monitoring.zoom.state.MetricsLimit;
import com.avispl.symphony.dal.monitoring.zoom.state.ReportedRooms;
import com.avispl.symphony.dal.monitoring.zoom.state.ZoomAccountState;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * ZoomAccountPoller
 * <p>
 * One call of a Zoom account's tick. Every Zoom response is cached with the time it is due again (its cooldown); a call requests only
 * what is due and builds the devices from the cache, so the same data and the same request rate come out whichever node runs it. A
 * response that fails keeps the cached one and is due again later. A refused login or an unreachable API stops the call.
 * <p>
 * The account-level call refreshes the rooms list, the metrics and the account settings on the calling thread and requests nothing per
 * room. A batch call requests the due groups of its rooms, each room by one task on the host's work pool. Both are paced by a
 * {@link Feeder}, which decides what a 429 or a refused login means. A 429 is no error: what it refused keeps its cached response.
 * <p>
 * A room of the scope is reported once the cache holds every response it needs: the rooms list, the metrics (when on) and each of its
 * enabled groups. Live meeting details are optional. Room devices are reported with their room, when in the scope too. Mapping is the
 * CPU a call spends, so each call maps only the rooms whose inputs it owns changed since its last report: the account-level call when the
 * room's rooms list or metrics entry changed, when a webhook asked about it and, changed or not, once per report interval
 * ({@link ReportedRooms}); a batch when the bodies of the room's groups or its webhook inCall changed
 * ({@link ZoomAccountState#reported(String)}).
 * <p>
 * Both calls work at the pace and degradation level of the {@link BudgetBook}. Only the account-level call writes it, at its end, with
 * the usage the last tick's batches left in their own keys folded in.
 *
 * @author Mykola.Matsishin / Symphony Dev Team<br>
 * Created on 2026-12-04
 * @since 0.1.0
 */
public class ZoomAccountPoller {

    /** Error key of an unreachable Zoom API. */
    public static final String UNREACHABLE_ERROR_KEY = "ZoomApiUnreachable";

    /** Error key of a failure the poll did not expect. */
    public static final String POLL_ERROR_KEY = "PollError";

    /** The share of its cooldown after which a batch requests a group again: the planner takes a room early from 80% of its interval. */
    static final double BATCH_DUE_SHARE = 0.8;


    private static final Log logger = LogFactory.getLog(ZoomAccountPoller.class);

    /** Requests per category of each room group; the settings are two (meeting and alert). */
    private static final Map<String, Map<ApiUsage.Category, Integer>> GROUP_COST = Map.of(ZoomAccountState.USER,
            Map.of(ApiUsage.Category.LIGHT, 1), ZoomAccountState.DEVICES, Map.of(ApiUsage.Category.MEDIUM, 1), ZoomAccountState.SETTINGS,
            Map.of(ApiUsage.Category.MEDIUM, 2), ZoomAccountState.LIVE, Map.of(ApiUsage.Category.HEAVY, 1));

    /** The setting that holds each room group's cooldown. */
    private static final Map<String, String> GROUP_COOLDOWN = Map.of(ZoomAccountState.USER, "roomUserDetailsRetrievalTimeout",
            ZoomAccountState.DEVICES, "roomDevicesRetrievalTimeout", ZoomAccountState.SETTINGS, "roomSettingsRetrievalTimeout",
            ZoomAccountState.LIVE, "liveMeetingDetailsRetrievalTimeout");

    private final ConnectionSettings settings;
    private final ZoomApi api;
    private final ZoomAccountState state;
    private final Executor workPool;
    /**
     * Draws the spread of a room group's due time and of a room's next report, in [0, 1); read by the work pool's threads, replaced only by
     * tests before a poll.
     */
    DoubleSupplier random = () -> ThreadLocalRandom.current().nextDouble();
    /** Makes the poll's limiter from the book's pace per category; replaced only by tests before a poll. */
    Function<Map<ApiUsage.Category, Double>, RateLimiter> limiters = RateLimiter::new;
    /** The time the next book is computed at; replaced only by tests before a poll. */
    LongSupplier clock = System::currentTimeMillis;
    /**
     * This poll's way to Zoom, degradation level and mapper; set when the poll starts, before any task is submitted, so the pool's threads
     * see them.
     */
    private Feeder feeder;
    private int level;
    private RoomMapper mapper;

    /**
     * @param workPool the host's work pool, where the per-room requests run
     */
    public ZoomAccountPoller(ConnectionSettings settings, ZoomApi api, ZoomAccountState state, Executor workPool) {
        this.settings = settings;
        this.api = api;
        this.state = state;
        this.workPool = workPool;
    }

    /**
     * The account-level call or a batch, as the scope says. Never throws: what failed is in the result's errors.
     */
    public PollResult poll(PollScope scope) {
        BudgetBook book = BudgetBook.read(state);
        level = book.level();
        mapper = new RoomMapper(settings, level);
        return scope.isAccountLevel() ? account(scope, book) : batch(scope, book);
    }

    /**
     * Refreshes the rooms list, the metrics and the account settings when due, reports the complete scoped rooms that changed or are due
     * from the cache, folds this call's and the last tick's batches' usage into the next book and returns the tick's capacity. Requests
     * nothing per room.
     */
    private PollResult account(PollScope scope, BudgetBook book) {
        long started = System.currentTimeMillis();
        Map<String, String> errors = new ConcurrentHashMap<>();
        PollResult.Builder result = PollResult.builder();
        Map<String, CachedResponse> accountSettings = Map.of();
        List<AggregatedDevice> devices = new ArrayList<>();
        boolean counted = false;
        int roomsInScope = 0;
        int roomsInMeeting = 0;
        int metricsPages = 0;
        int seenPages = settings.isIncludeRoomsMetrics() ? book.metricsPages() : 0;
        long mappingMillis = 0;
        int roomsMapped = 0;
        // the devices of the rooms not mapped this call, as they were last reported
        int unchangedDevices = 0;
        ReportedRooms reported = null;
        Map<String, Long> dueNow = new HashMap<>();
        // only a later tick folds: a call of the same tick (a recovered planner) or an older one would fold the same batches twice
        List<BatchUsage> batches = scope.getEpoch() > book.epoch() ? batchUsages(book.epoch()) : List.of();
        Map<ApiUsage.Category, Double> starting = Budget.paces(book);
        RateLimiter limiter = limiters.apply(starting);
        feeder = new Feeder(workPool, limiter, api);
        try {
            state.useCycle(scope.getCycle());
            CachedResponse rooms = refreshRooms(errors);
            CachedResponse metrics = refreshMetrics(errors, book);
            if (settings.isIncludeRoomsMetrics() && metrics != null && metrics.body() != null) {
                seenPages = pages(metrics.body().size());
            }
            metricsPages = metricsPages(seenPages, rooms);
            accountSettings = refreshAccountSettings(errors);
            if (rooms != null) {
                MetricsLimit limit = dashboardLimit(book, api.metricsLimit());
                Map<String, RoomData> scoped = scopedRooms(rooms, metrics, limit, scope.getDevices());
                counted = true;
                roomsInScope = scoped.size();
                roomsInMeeting = roomsInMeeting(scoped);
                Set<String> listed = new HashSet<>();
                rooms.body().forEach(room -> listed.add(room.path("room_id").asText()));
                ReportedRooms last = readOrNull(ZoomAccountState.REPORTED, ReportedRooms.class);
                boolean top = level >= BudgetBook.TOP_LEVEL;
                int inputs = inputs(limit);
                // the metrics start or stop counting for completeness, or something else that shapes every record changed: every room is
                // mapped again
                boolean crossed = last != null && (last.top() != top || last.inputs() != inputs);
                long reportTime = clock.getAsLong();
                Map<String, RoomData> changed = new LinkedHashMap<>();
                // each changed room's next entry, its room devices known once it is mapped
                Map<String, ReportedRooms.Room> pending = new HashMap<>();
                Map<String, ReportedRooms.Room> entries = new HashMap<>();
                for (Map.Entry<String, RoomData> room : scoped.entrySet()) {
                    String roomId = room.getKey();
                    RoomData data = room.getValue();
                    ReportedRooms.Room entry = last == null ? null : last.rooms().get(roomId);
                    int fingerprint = mapper.accountFingerprint(data);
                    // a webhook's inCall lives in the room's override, which the fingerprint does not see
                    if (entry == null || crossed || scope.getAsked().contains(roomId) || entry.fingerprint() != fingerprint
                            || entry.reportBy() <= reportTime) {
                        changed.put(roomId, data.override(state.read(ZoomAccountState.override(roomId), InCallOverride.class)));
                        pending.put(roomId, new ReportedRooms.Room(fingerprint, reportBy(reportTime, scope, entry == null || crossed),
                                List.of()));
                        continue;
                    }
                    entries.put(roomId, entry);
                    listed.addAll(entry.roomDevices());
                    unchangedDevices += 1 + (int) entry.roomDevices().stream().filter(scope.getDevices()::contains).count();
                    if (groups(data).contains(ZoomAccountState.LIVE) && dueForBatch(state.read(ZoomAccountState.room(roomId,
                            ZoomAccountState.LIVE), CachedResponse.class), System.currentTimeMillis())) {
                        // only this call sees the meeting: the planner takes the room this tick, as one call per tick did
                        dueNow.put(roomId, System.currentTimeMillis());
                    }
                }
                // fills each changed room's data from the cache; the due groups are the batches' to request
                for (RoomTask task : roomTasks(changed, errors)) {
                    if (task.due.containsKey(ZoomAccountState.LIVE)) {
                        dueNow.put(task.roomId, System.currentTimeMillis());
                    }
                }
                Map<String, Map<String, Long>> observedAt = new HashMap<>();
                long mappingStarted = System.currentTimeMillis();
                for (Map.Entry<String, RoomData> room : changed.entrySet()) {
                    List<MappedDevice> mapped = report(room.getValue(), scope.getDevices(), devices, observedAt, listed);
                    if (mapped != null) {
                        ReportedRooms.Room entry = pending.get(room.getKey());
                        entries.put(room.getKey(), new ReportedRooms.Room(entry.fingerprint(), entry.reportBy(),
                                mapped.stream().skip(1).map(device -> device.device().getDeviceId()).toList()));
                    }
                }
                mappingMillis = System.currentTimeMillis() - mappingStarted;
                roomsMapped = changed.size();
                // a scope that could not be read must not wipe what was reported: the next tick would map the whole account
                reported = scope.getDevices().isEmpty() ? null : new ReportedRooms(top, inputs, entries);
                result.observedAt(observedAt).listed(listed);
            }
        } catch (Exception e) {
            stopped(e, errors);
        }
        batches.forEach(batch -> batch.errors().forEach(errors::putIfAbsent));
        ApiUsage own = api.usage();
        long now = clock.getAsLong();
        // after the call's own try: a call that failed halfway still records what it spent
        BudgetBook next = Budget.next(book, new Budget.Seen(category -> Budget.pace(limiter.pace(category), starting.getOrDefault(category, 1.0),
                batches.stream().anyMatch(batch -> batch.perSecond().contains(category))), Budget.fold(own, batches, now), told(batches), counted,
                roomsInScope, roomsInMeeting, metricsPages), now, scope.getCycle(), settings)
                .withTick(Math.max(book.epoch(), scope.getEpoch()), seenPages);
        if (logger.isDebugEnabled()) {
            logger.debug(usageLine(own, next, mappingMillis, roomsInScope, roomsMapped, devices.size()));
        }
        Duration duration = Duration.ofMillis(System.currentTimeMillis() - started);
        guarded("the budget book, errors and cycle duration", () -> {
            state.write(ZoomAccountState.BUDGET, next, Duration.ofDays(1).plus(scope.getCycle()));
            state.write(ZoomAccountState.ERRORS, new HashMap<>(errors));
            state.write(ZoomAccountState.CYCLE_DURATION, duration.toMillis());
        });
        if (reported != null) {
            ReportedRooms written = reported;
            guarded("the reported rooms", () -> state.write(ZoomAccountState.REPORTED, written, Duration.ofDays(1)));
        }
        ExtendedStatistics statistics = AggregatorStatisticsMapper.map(settings, accountSettings, errors, scope.getCycle(), duration,
                devices.size() + unchangedDevices);
        AggregatorStatisticsMapper.applyBudget(statistics.getStatistics(), next);
        if (counted) {
            result.capacity(Budget.capacity(next, own, scope.getCycle(), settings, scope.getDevices().size()));
        }
        return result.devices(devices).errors(errors).aggregatorStatistics(Collections.singletonList(statistics)).dueAt(dueNow).build();
    }

    /**
     * An end-of-call cache write: a failure is logged, and the call still returns what it learned.
     */
    private static void guarded(String what, Runnable write) {
        try {
            write.run();
        } catch (RuntimeException e) {
            logger.warn("Zoom account cache: " + what + " not written: " + e.getMessage());
        }
    }

    /**
     * When a room reported at {@code now} is reported again even if unchanged: one report interval less one cycle, as the next report
     * happens on a tick, drawn in [0.5, 1.0) of that at the room's first report and in [0.8, 1.0) afterwards, so the rooms' reports drift
     * apart instead of landing on one tick; {@code now} when the report interval is one cycle or less.
     */
    private long reportBy(long now, PollScope scope, boolean first) {
        long slack = Math.max(0, scope.getReportInterval().toMillis() - scope.getCycle().toMillis());
        double spread = first ? 0.5 + 0.5 * random.getAsDouble() : 0.8 + 0.2 * random.getAsDouble();
        return now + Math.round(slack * spread);
    }

    /**
     * A hash of what shapes every room's record besides its own responses: the connection's settings and, with live meeting details on,
     * whether the level requests them, whether the Dashboard remainder is above their threshold and whether they are allowed now.
     */
    private int inputs(MetricsLimit limit) {
        boolean live = settings.getBoolean("displayLiveMeetingDetails");
        long threshold = settings.getLong("liveMeetingDetailsDailyRequestRateThreshold");
        return Objects.hash(settings.fingerprint(), live && level == 0, live && limit.leaves(threshold), live && liveMeetingAllowed(limit));
    }

    /**
     * The value under {@code key}; {@code null} when there is none or it cannot be read, which makes the call map its rooms as if none
     * was ever reported.
     */
    private <T> T readOrNull(String key, Class<T> type) {
        try {
            return state.read(key, type);
        } catch (RuntimeException e) {
            logger.warn("Zoom account cache: " + key + " unreadable, taken as none: " + e.getMessage());
            return null;
        }
    }

    /**
     * Polls the batch's units that are rooms of the cached rooms list: requests their groups due at {@link #BATCH_DUE_SHARE} of their
     * cooldown, at the book's pace times the batch's share, submitting nothing after the deadline. Reports its finished complete rooms whose
     * groups or webhook inCall changed since its last report of them, writes its usage key and the room and reported keys of its rooms,
     * nothing else.
     */
    private PollResult batch(PollScope scope, BudgetBook book) {
        // when a Dashboard remainder this batch is told was seen at the latest: a batch that ends after 00:00 UTC may hold yesterday's
        long started = clock.getAsLong();
        Map<String, String> errors = new ConcurrentHashMap<>();
        List<AggregatedDevice> devices = new ArrayList<>();
        Map<String, Map<String, Long>> observedAt = new HashMap<>();
        Set<String> unreached = new HashSet<>();
        Map<String, Long> dueAt = new HashMap<>();
        Map<ApiUsage.Category, Double> paces = Budget.paces(book);
        paces.replaceAll((category, pace) -> pace * scope.getPaceShare());
        RateLimiter limiter = limiters.apply(paces);
        limiter.deadline(TimeUnit.MILLISECONDS.toNanos(scope.getDeadline().toEpochMilli() - started));
        feeder = new Feeder(workPool, limiter, api);
        Map<String, RoomData> polled = Map.of();
        List<RoomTask> tasks = null;
        try {
            state.assumeCycle(scope.getCycle());
            CachedResponse rooms = state.read(ZoomAccountState.ROOMS, CachedResponse.class);
            if (rooms != null) {
                CachedResponse metrics = settings.isIncludeRoomsMetrics() ? state.read(ZoomAccountState.METRICS, CachedResponse.class) : null;
                polled = scopedRooms(rooms, metrics, dashboardLimit(book, api.metricsLimit()), scope.getUnits());
                polled.forEach((roomId, data) -> data.override(state.read(ZoomAccountState.override(roomId), InCallOverride.class)));
                tasks = roomTasks(polled, errors);
                feeder.run(tasks.stream().filter(task -> !task.finished).toList());
            }
        } catch (Exception e) {
            stopped(e, errors);
        }
        long now = clock.getAsLong();
        Map<String, RoomTask> byRoom = new HashMap<>();
        if (tasks == null) {
            // no rooms list, or the call stopped before it knew which units are rooms: every unit is as due as before
            unreached.addAll(scope.getUnits());
        } else {
            tasks.forEach(task -> byRoom.put(task.roomId, task));
            // not a room of the list (a room device, a room filtered out for now): looked at again after the longest cooldown
            long later = now + Budget.roomCooldown(Math.max(settings.getLong("roomUserDetailsRetrievalTimeout"), Math.max(
                    settings.getLong("roomDevicesRetrievalTimeout"), settings.getLong("roomSettingsRetrievalTimeout"))), level);
            scope.getUnits().stream().filter(unit -> !byRoom.containsKey(unit)).forEach(unit -> dueAt.put(unit, later));
        }
        int roomsMapped = 0;
        long mappingStarted = System.currentTimeMillis();
        for (Map.Entry<String, RoomData> room : polled.entrySet()) {
            String roomId = room.getKey();
            RoomTask task = byRoom.get(roomId);
            if (task == null || !task.finished) {
                unreached.add(roomId);
                continue;
            }
            Long due = task.earliestDue(now);
            if (due != null) {
                dueAt.put(roomId, due);
            }
            int fingerprint = RoomMapper.groupsFingerprint(room.getValue());
            if (Objects.equals(fingerprint, readOrNull(ZoomAccountState.reported(roomId), Integer.class))) {
                continue;
            }
            roomsMapped++;
            if (report(room.getValue(), scope.getDevices(), devices, observedAt, new HashSet<>()) != null) {
                Duration lifetime = task.longestLifetime();
                guarded("the reported hash of room " + roomId, () -> state.write(ZoomAccountState.reported(roomId), fingerprint, lifetime));
            }
        }
        long mappingMillis = System.currentTimeMillis() - mappingStarted;
        ApiUsage usage = api.usage();
        Map<ApiUsage.Category, Integer> requests = new EnumMap<>(ApiUsage.Category.class);
        Map<ApiUsage.Category, Integer> rateLimited = new EnumMap<>(ApiUsage.Category.class);
        usage.categories().forEach((category, spent) -> {
            requests.put(category, spent.requests());
            rateLimited.put(category, spent.rateLimited());
        });
        Set<ApiUsage.Category> perSecond = new HashSet<>();
        paces.forEach((category, pace) -> {
            if (limiter.pace(category) < pace) {
                perSecond.add(category);
            }
        });
        Map<String, String> roomErrors = new HashMap<>(errors);
        roomErrors.keySet().retainAll(polled.keySet());
        MetricsLimit told = api.metricsLimit();
        guarded("the batch usage", () -> state.write(ZoomAccountState.usage(scope.getEpoch(), scope.getBatch()), new BatchUsage(requests,
                rateLimited, perSecond, usage.lowestDashboardRemaining(), started, told == null ? 0 : told.blockedUntil(), roomErrors),
                scope.getCycle().multipliedBy(2)));
        if (logger.isDebugEnabled()) {
            logger.debug(usageLine(usage, book, mappingMillis, polled.size(), roomsMapped, devices.size()) + " batch=" + scope.getBatch());
        }
        return PollResult.builder().devices(devices).observedAt(observedAt).errors(errors).unreached(unreached).dueAt(dueAt).build();
    }

    /**
     * Puts what stopped a call in its errors; a refused login, an unreachable API and an interrupt under their own keys.
     */
    private void stopped(Exception e, Map<String, String> errors) {
        if (e instanceof FailedLoginException) {
            errors.put(PropertyNameConstants.LOGIN_ERROR_KEY, settings.limitError(e.getMessage()));
        } else if (e instanceof ResourceNotReachableException) {
            errors.put(UNREACHABLE_ERROR_KEY, settings.limitError(e.getMessage()));
        } else if (e instanceof InterruptedException) {
            Thread.currentThread().interrupt();
            errors.put(POLL_ERROR_KEY, "poll interrupted");
        } else {
            errors.put(POLL_ERROR_KEY, settings.limitError(e.getMessage()));
        }
    }

    /**
     * The usage keys of tick {@code epoch}'s batches that exist; one unreadable is left out.
     */
    private List<BatchUsage> batchUsages(long epoch) {
        List<BatchUsage> batches = new ArrayList<>();
        if (epoch == 0) {
            return batches;
        }
        for (int batch = 0; batch < PollScope.MAX_BATCHES; batch++) {
            try {
                BatchUsage usage = state.read(ZoomAccountState.usage(epoch, batch), BatchUsage.class);
                if (usage != null) {
                    batches.add(usage);
                }
            } catch (RuntimeException e) {
                logger.warn("Zoom batch usage " + epoch + ":" + batch + " unreadable, left out: " + e.getMessage());
            }
        }
        return batches;
    }

    /**
     * The Dashboard budget the call and the batches were told: this call's remainder, the latest block of any.
     */
    private MetricsLimit told(List<BatchUsage> batches) {
        MetricsLimit own = api.metricsLimit();
        long blocked = Math.max(own == null ? 0 : own.blockedUntil(), batches.stream().mapToLong(BatchUsage::blockedUntil).max().orElse(0));
        return own == null && blocked == 0 ? null : new MetricsLimit(own == null ? null : own.remaining(), blocked);
    }

    /**
     * The poll's DEBUG line: per category that sent anything, its requests, its 429s and the rate-limit headers it got; then the next
     * book's level and each bucket's mode, with its pace when below full.
     */
    static String usageLine(ApiUsage usage, BudgetBook book, long mappingMillis, int roomsInScope, int roomsMapped, int devicesReported) {
        StringBuilder line = new StringBuilder("Zoom poll usage: ");
        usage.categories().forEach((category, spent) -> {
            line.append(category).append(' ').append(spent.requests()).append(" req ").append(spent.rateLimited()).append("x429");
            ApiUsage.RateLimitHeaders headers = spent.headers();
            if (headers != null) {
                appendHeader(line, "category", headers.category());
                appendHeader(line, "type", headers.type());
                appendHeader(line, "limit", headers.limit());
                appendHeader(line, "remaining", headers.remaining());
                appendHeader(line, "retryAfter", headers.retryAfter());
            }
            line.append("; ");
        });
        line.append("budget level=").append(book.level());
        for (Bucket bucket : Bucket.values()) {
            BudgetBook.BucketState spent = book.bucket(bucket);
            line.append(' ').append(bucket).append('=').append(spent.mode());
            if (spent.pace() < 1.0) {
                line.append('/').append(BigDecimal.valueOf(spent.pace()).setScale(2, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString());
            }
        }
        line.append(' ');
        return line.append(String.format("network=%dms mapping=%dms rooms=%d mapped=%d devices=%d", usage.networkMillis(), mappingMillis,
                roomsInScope, roomsMapped, devicesReported)).toString();
    }

    private static void appendHeader(StringBuilder line, String name, String value) {
        if (value != null) {
            line.append(' ').append(name).append('=').append(value);
        }
    }

    /**
     * The rooms list, requested when due: filtered by the location names (matched whole) and the room types.
     */
    private CachedResponse refreshRooms(Map<String, String> errors) throws Exception {
        return refresh(ZoomAccountState.ROOMS, settings.getLong("deviceMetaDataRetrievalTimeout"), () -> RoomsQuery.list(settings, feeder),
                e -> errors.put(PropertyNameConstants.ROOMS_LIST_RETRIEVAL_ERROR_KEY, settings.limitError(e.getMessage())));
    }

    /**
     * The rooms metrics, requested when due with the level's cooldown; none requested at the top level or while the book's Dashboard or
     * metrics-minute bucket is exhausted. A 429 keeps the cached metrics without an error.
     */
    private CachedResponse refreshMetrics(Map<String, String> errors, BudgetBook book) throws Exception {
        if (!settings.isIncludeRoomsMetrics()) {
            return null;
        }
        long now = System.currentTimeMillis();
        if (level >= BudgetBook.TOP_LEVEL || book.blocks(Bucket.DASHBOARD_DAY, now) || book.blocks(Bucket.RI_MINUTE, now)) {
            return state.read(ZoomAccountState.METRICS, CachedResponse.class);
        }
        return refresh(ZoomAccountState.METRICS, Budget.metricsCooldown(settings, level),
                () -> feeder.getAll("metrics/zoomrooms?page_size=" + settings.getLong("roomMetricsPageSize"), "zoom_rooms"), e -> {
                    if (!(e instanceof CommandFailureException failure) || failure.getStatusCode() != 429) {
                        errors.put(PropertyNameConstants.ROOMS_METRICS_RETRIEVAL_ERROR_KEY, settings.limitError(e.getMessage()));
                    }
                });
    }

    /**
     * Pages of the metrics list for the forecast: {@code seen}, the last real count, or while none was ever seen the rooms list's (which
     * undercounts on a connection filtered by location or room type: the metrics list has every room of the account); 0 when the metrics
     * are off.
     */
    private int metricsPages(int seen, CachedResponse rooms) {
        if (!settings.isIncludeRoomsMetrics()) {
            return 0;
        }
        if (seen > 0) {
            return seen;
        }
        return pages(rooms != null && rooms.body() != null ? rooms.body().size() : 0);
    }

    private int pages(int entries) {
        return Math.max(1, (int) Math.ceil(entries / (double) settings.getLong("roomMetricsPageSize")));
    }

    /**
     * The Dashboard budget for the live meeting details threshold: what this poll was told so far, over the book's.
     */
    private static MetricsLimit dashboardLimit(BudgetBook book, MetricsLimit told) {
        BudgetBook.BucketState day = book.bucket(Bucket.DASHBOARD_DAY);
        Integer remaining = told != null && told.remaining() != null ? told.remaining() : day.remaining();
        return new MetricsLimit(remaining, Math.max(day.blockedUntil(), told == null ? 0 : told.blockedUntil()));
    }

    /**
     * The scoped rooms in a meeting, counted only while live meeting details are on: only they spend on it.
     */
    private int roomsInMeeting(Map<String, RoomData> scoped) {
        if (!settings.getBoolean("displayLiveMeetingDetails")) {
            return 0;
        }
        return (int) scoped.values().stream().filter(mapper::inMeeting).count();
    }

    /**
     * The account meeting and alert settings, each requested when due, with the room settings' cooldown.
     */
    private Map<String, CachedResponse> refreshAccountSettings(Map<String, String> errors) throws Exception {
        if (!settings.getBoolean("displayAccountSettings")) {
            return Map.of();
        }
        Map<String, CachedResponse> responses = new HashMap<>();
        List<String> failures = new ArrayList<>();
        for (String type : List.of("meeting", "alert")) {
            CachedResponse response = refresh(ZoomAccountState.account(type), settings.getLong("roomSettingsRetrievalTimeout"),
                    () -> feeder.get("rooms/account_settings?setting_type=" + type),
                    e -> failures.add(type + ": " + settings.limitError(e.getMessage())));
            if (response != null) {
                responses.put(type, response);
            }
        }
        if (!failures.isEmpty()) {
            errors.put(PropertyNameConstants.ACCOUNT_SETTINGS_RETRIEVAL_ERROR_KEY, String.join("; ", failures));
        }
        return responses;
    }

    /**
     * The scope's rooms with their rooms list and metrics entries, by room id, in the rooms list's order; reads nothing per room.
     */
    private Map<String, RoomData> scopedRooms(CachedResponse rooms, CachedResponse metrics, MetricsLimit limit, Set<String> scope) {
        Map<String, JsonNode> metricsByRoom = new HashMap<>();
        if (metrics != null && metrics.body() != null) {
            metrics.body().forEach(metric -> metricsByRoom.put(metric.path("id").asText(), metric));
        }
        Map<String, RoomData> scoped = new LinkedHashMap<>();
        for (JsonNode room : rooms.body()) {
            String roomId = room.path("room_id").asText();
            if (scope.contains(roomId)) {
                scoped.put(roomId, new RoomData(room, rooms.at())
                        .metric(metricsByRoom.get(roomId), metrics == null ? null : metrics.at())
                        .metricsLimit(limit));
            }
        }
        return scoped;
    }

    /**
     * A task per room, with the room's cached groups set in its data (one read per key) and its groups due at {@link #BATCH_DUE_SHARE} of
     * their cooldown; a task with none due is finished from the start.
     */
    private List<RoomTask> roomTasks(Map<String, RoomData> rooms, Map<String, String> errors) {
        Map<String, List<String>> groupsByRoom = new LinkedHashMap<>();
        List<String> keys = new ArrayList<>();
        rooms.forEach((roomId, data) -> {
            List<String> groups = groups(data);
            groupsByRoom.put(roomId, groups);
            groups.forEach(group -> keys.add(ZoomAccountState.room(roomId, group)));
        });
        Map<String, CachedResponse> cached = state.readAll(keys, CachedResponse.class);
        long now = System.currentTimeMillis();
        List<RoomTask> tasks = new ArrayList<>();
        groupsByRoom.forEach((roomId, groups) -> {
            RoomTask task = new RoomTask(roomId, rooms.get(roomId), groups, errors);
            for (String group : groups) {
                CachedResponse response = cached.get(ZoomAccountState.room(roomId, group));
                task.keep(group, response);
                if (dueForBatch(response, now)) {
                    task.due.put(group, response);
                }
            }
            task.finished = task.due.isEmpty();
            tasks.add(task);
        });
        return tasks;
    }

    /**
     * Whether a batch requests the group of this cached response at {@code now}: none cached, or {@link #BATCH_DUE_SHARE} of its cooldown
     * passed.
     */
    private static boolean dueForBatch(CachedResponse response, long now) {
        return response == null || response.at() + BATCH_DUE_SHARE * (response.due() - response.at()) <= now;
    }

    /**
     * The groups the room needs, in the order they are requested; live meeting details only at level 0.
     */
    private List<String> groups(RoomData data) {
        List<String> groups = new ArrayList<>();
        if (settings.collectsUserDetails()) {
            groups.add(ZoomAccountState.USER);
        }
        if (settings.collectsRoomDevices()) {
            groups.add(ZoomAccountState.DEVICES);
        }
        if (settings.collectsRoomSettings()) {
            groups.add(ZoomAccountState.SETTINGS);
        }
        if (level == 0 && settings.getBoolean("displayLiveMeetingDetails") && mapper.inMeeting(data)
                && liveMeetingAllowed(data.metricsLimit())) {
            groups.add(ZoomAccountState.LIVE);
        }
        return groups;
    }

    private static void set(RoomData data, String group, CachedResponse response) {
        switch (group) {
            case ZoomAccountState.USER -> data.user(response);
            case ZoomAccountState.DEVICES -> data.devices(response);
            case ZoomAccountState.SETTINGS -> data.settings(response);
            default -> data.live(response);
        }
    }

    private boolean liveMeetingAllowed(MetricsLimit limit) {
        return limit != null && limit.leaves(settings.getLong("liveMeetingDetailsDailyRequestRateThreshold"))
                && !limit.isBlocked(System.currentTimeMillis());
    }

    /**
     * The response under {@code key}, requested first when due. A 429 is no error while a cached response stands in for it, as for a room.
     */
    private CachedResponse refresh(String key, long cooldown, Callable<? extends JsonNode> request, Consumer<Exception> onFailure)
            throws Exception {
        CachedResponse cached = state.read(key, CachedResponse.class);
        if (cached != null && !cached.isDue(System.currentTimeMillis())) {
            return cached;
        }
        return fetch(key, cached, cooldown, false, request, e -> {
            if (cached == null || !(e instanceof RateLimitedException)) {
                onFailure.accept(e);
            }
        });
    }

    /**
     * Requests the response under {@code key} and caches it for {@link ZoomAccountState#responseLifetime} of its due time. With
     * {@code spread}, the due time of a first fetch falls in [0.5, 1.0) of the cooldown and of a refresh in [0.9, 1.1), so rooms drift apart
     * instead of refreshing in the same poll. A failure keeps {@code cached} and goes to {@code onFailure}; a refused login, an unreachable
     * API, an interrupt and the end of the call stop the poll.
     */
    private CachedResponse fetch(String key, CachedResponse cached, long cooldown, boolean spread, Callable<? extends JsonNode> request,
            Consumer<Exception> onFailure) throws Exception {
        try {
            JsonNode body = request.call();
            long at = System.currentTimeMillis();
            double factor = 1;
            if (spread) {
                factor = cached == null ? 0.5 + 0.5 * random.getAsDouble() : 0.9 + 0.2 * random.getAsDouble();
            }
            CachedResponse fresh = new CachedResponse(at, at + Math.round(cooldown * factor), body);
            state.write(key, fresh, state.responseLifetime(fresh.due() - at));
            return fresh;
        } catch (FailedLoginException | ResourceNotReachableException | InterruptedException | CancellationException e) {
            throw e;
        } catch (Exception e) {
            onFailure.accept(e);
            return cached;
        }
    }

    /**
     * The due groups of one room, requested one after another on a pool thread, each response written to the cache and the room's data.
     * Between two runs only the calling thread touches it.
     */
    private final class RoomTask implements Feeder.Task<Void> {

        private final String roomId;
        private final RoomData data;
        /** The groups the room collects. */
        private final List<String> groups;
        /** The latest response of each group, as set in {@link #data}. */
        private final Map<String, CachedResponse> responses = new HashMap<>();
        private final Map<String, String> errors;
        /**
         * Whether no group is left due; written last by the pool thread, so the calling thread that reads it {@code true} sees the data.
         */
        private volatile boolean finished;
        /** The due groups not requested yet, with their cached responses; a run ended by a 429 leaves the rest to the next run. */
        private final Map<String, CachedResponse> due = new LinkedHashMap<>();
        private final List<String> failures = new ArrayList<>();

        private RoomTask(String roomId, RoomData data, List<String> groups, Map<String, String> errors) {
            this.roomId = roomId;
            this.data = data;
            this.groups = groups;
            this.errors = errors;
        }

        /**
         * When the room is next due: the earliest due time of its groups, {@code now} for one without a response; {@code null} when it
         * collects none.
         */
        private Long earliestDue(long now) {
            Long earliest = null;
            for (String group : groups) {
                CachedResponse response = responses.get(group);
                long due = response == null ? now : response.due();
                earliest = earliest == null ? due : Math.min(earliest, due);
            }
            return earliest;
        }

        /**
         * The lifetime of the room's longest-lived group response.
         */
        private Duration longestLifetime() {
            return state.responseLifetime(responses.values().stream().filter(Objects::nonNull).mapToLong(response -> response.due() - response.at())
                    .max().orElse(0));
        }

        @Override
        public Map<ApiUsage.Category, Integer> cost() {
            Map<ApiUsage.Category, Integer> cost = new EnumMap<>(ApiUsage.Category.class);
            due.keySet().forEach(group -> GROUP_COST.get(group).forEach((category, requests) -> cost.merge(category, requests, Integer::sum)));
            return cost;
        }

        @Override
        public Void call() throws Exception {
            try {
                for (Iterator<Map.Entry<String, CachedResponse>> groups = due.entrySet().iterator(); groups.hasNext(); ) {
                    Map.Entry<String, CachedResponse> group = groups.next();
                    feeder.checkNotCancelled();
                    long cooldown = Budget.roomCooldown(settings.getLong(GROUP_COOLDOWN.get(group.getKey())), level);
                    keep(group.getKey(), fetch(ZoomAccountState.room(roomId, group.getKey()), group.getValue(), cooldown, true,
                            request(group.getKey()), e -> {
                                if (e instanceof RateLimitedException limited) {
                                    // the feeder's to decide; the room keeps its cached response, a 429 is no error of the room
                                    throw limited;
                                }
                                failures.add(group.getKey() + ": " + settings.limitError(e.getMessage()));
                            }));
                    groups.remove();
                }
                finished = true;
            } finally {
                if (!failures.isEmpty()) {
                    errors.put(roomId, String.join("; ", failures));
                }
            }
            return null;
        }

        private void keep(String group, CachedResponse response) {
            set(data, group, response);
            responses.put(group, response);
        }

        private Callable<JsonNode> request(String group) {
            return switch (group) {
                case ZoomAccountState.USER -> () -> api.get("users/" + data.room().path("id").asText());
                // shortcut: a second page of devices (over roomRequestPageSize, 300) goes uncharged; charge per page if rooms ever have that many
                case ZoomAccountState.DEVICES -> () -> RoomsQuery.devices(settings, api, roomId);
                case ZoomAccountState.SETTINGS -> () -> {
                    ObjectNode body = JsonNodeFactory.instance.objectNode();
                    body.set("meeting", api.get("rooms/" + roomId + "/settings?setting_type=meeting"));
                    feeder.checkNotCancelled();
                    body.set("alert", api.get("rooms/" + roomId + "/settings?setting_type=alert"));
                    return body;
                };
                default -> () -> {
                    try {
                        return api.get("metrics/zoomrooms/" + roomId);
                    } catch (CommandFailureException e) {
                        if (e.getStatusCode() == 429) {
                            // the daily Dashboard limit: no details this time, not an error, as in the CommProxy adapter
                            return null;
                        }
                        throw e;
                    }
                };
            };
        }
    }

    /**
     * Maps the room and lists its room devices; adds its scoped devices to {@code devices} when it is complete.
     *
     * @return the room and its room devices when reported, {@code null} when the room is not complete
     */
    private List<MappedDevice> report(RoomData data, Set<String> scope, List<AggregatedDevice> devices,
            Map<String, Map<String, Long>> observedAt, Set<String> listed) {
        List<MappedDevice> mapped = mapper.map(data);
        mapped.stream().skip(1).forEach(device -> listed.add(device.device().getDeviceId()));
        if (!mapper.complete(data)) {
            return null;
        }
        for (MappedDevice device : mapped) {
            String deviceId = device.device().getDeviceId();
            if (scope.contains(deviceId)) {
                devices.add(device.device());
                observedAt.put(deviceId, device.times());
            }
        }
        return mapped;
    }
}
