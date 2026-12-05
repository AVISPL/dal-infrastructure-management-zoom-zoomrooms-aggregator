/* Copyright (c) 2026 AVI-SPL Inc. All Rights Reserved. */
package com.avispl.symphony.dal.monitoring.zoom.connect;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;

import javax.security.auth.login.FailedLoginException;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.avispl.symphony.api.dal.cloud.AdapterStatus;
import com.avispl.symphony.api.dal.cloud.ConnectResult;
import com.avispl.symphony.api.dal.dto.monitor.aggregator.AggregatedDevice;
import com.avispl.symphony.api.dal.error.CommandFailureException;
import com.avispl.symphony.dal.monitoring.zoom.ConnectionSettings;
import com.avispl.symphony.dal.monitoring.zoom.FakeZoomApi;
import com.avispl.symphony.dal.monitoring.zoom.InMemoryMapCacheRepository;
import com.avispl.symphony.dal.monitoring.zoom.TestResources;
import com.avispl.symphony.dal.monitoring.zoom.TestSettings;
import com.avispl.symphony.dal.monitoring.zoom.api.ApiUsage;
import com.avispl.symphony.dal.monitoring.zoom.api.RateLimitedException;
import com.avispl.symphony.dal.monitoring.zoom.poll.RateLimiter;
import com.avispl.symphony.dal.monitoring.zoom.poll.ZoomAccountPoller;
import com.avispl.symphony.dal.monitoring.zoom.state.BudgetBook;
import com.avispl.symphony.dal.monitoring.zoom.state.BudgetBook.Bucket;
import com.avispl.symphony.dal.monitoring.zoom.state.BudgetBook.BucketState;
import com.avispl.symphony.dal.monitoring.zoom.state.BudgetBook.Mode;
import com.avispl.symphony.dal.monitoring.zoom.state.ZoomAccountState;

/**
 * ZoomAccountConnectorTest
 *
 * @author Mykola.Matsishin / Symphony Dev Team<br>
 * Created on 2026-12-04
 * @since 0.1.0
 */
class ZoomAccountConnectorTest {

    private final InMemoryMapCacheRepository cache = new InMemoryMapCacheRepository();
    private ConnectionSettings settings = TestSettings.withCredentials();
    private static final long MEDIUM_SPACING = 66_666_667L;

    private final String roomId = UUID.randomUUID().toString();
    private final FakeZoomApi zoom = new FakeZoomApi();
    private final TestResources resources = new TestResources();
    private ZoomAccountState state;
    private long now;
    private final List<Long> waits = new ArrayList<>();

    @BeforeEach
    void setUp() {
        state = new ZoomAccountState(cache);
        zoom.answer("rooms?", "{\"rooms\":[{\"room_id\":\"" + roomId + "\",\"id\":\"u\",\"name\":\"Board\",\"status\":\"Offline\"}]}");
    }

    @AfterEach
    void tearDown() {
        resources.close();
    }

    @Test
    void connect_shouldListTheRoomsWithTheirOnline() {
        ConnectResult result = connector().connect();

        assertTrue(result.getErrors().isEmpty());
        assertEquals(roomId, result.getDevices().get(0).getDeviceId());
        assertEquals("Board", result.getDevices().get(0).getDeviceName());
        assertFalse(result.getDevices().get(0).getDeviceOnline());
    }

    @Test
    void connect_shouldListTheRoomDevicesToo_andReportAFailedRoom_whenRoomDevicesAreIncluded() {
        settings = TestSettings.withCredentials("includeRoomDevices", "true");
        zoom.fail("rooms/" + roomId + "/devices", new CommandFailureException("zoom", "devices", "boom", 500));

        ConnectResult result = connector().connect();

        assertEquals(1, result.getDevices().size());
        assertTrue(result.getErrors().containsKey(roomId));
    }

    @Test
    void connect_shouldListTheRoomDevicesInTheRoomsOrder_whenALaterRoomFinishesFirst() {
        settings = TestSettings.withCredentials("includeRoomDevices", "true");
        String otherRoomId = UUID.randomUUID().toString();
        zoom.answer("rooms?", "{\"rooms\":[{\"room_id\":\"" + roomId + "\",\"id\":\"u\"},{\"room_id\":\"" + otherRoomId + "\",\"id\":\"v\"}]}");
        zoom.answer("rooms/" + roomId + "/devices", "{\"devices\":[{\"id\":\"first\"}]}");
        zoom.answer("rooms/" + otherRoomId + "/devices", "{\"devices\":[{\"id\":\"second\"}]}");
        List<Runnable> held = new ArrayList<>();
        Executor laterRoomFirst = task -> {
            if (held.isEmpty()) {
                held.add(task);
            } else {
                task.run();
                held.get(0).run();
            }
        };

        ConnectResult result = connector(laterRoomFirst).connect();

        assertEquals(List.of(roomId, otherRoomId, "first", "second"), result.getDevices().stream().map(AggregatedDevice::getDeviceId).toList());
    }

    @Test
    void connect_shouldAskForTheRoomsDevicesOnceMoreAndReportTheRoom_whenZoomAnswersAPerSecond429Twice() {
        settings = TestSettings.withCredentials("includeRoomDevices", "true");
        zoom.fail("rooms/" + roomId + "/devices", new RateLimitedException(new CommandFailureException("zoom", "devices", "limit", 429),
                ApiUsage.Category.MEDIUM, true));

        ConnectResult result = connector().connect();

        assertEquals(List.of(MEDIUM_SPACING, MEDIUM_SPACING), waits, "after the rooms list, then the slot reserved before the back-off");
        assertEquals(2, zoom.count("rooms/" + roomId + "/devices"));
        assertEquals(1, result.getDevices().size(), "the room is listed");
        assertTrue(result.getErrors().containsKey(roomId), "nothing to fall back on: the room's devices are missing");
    }

    @Test
    void connect_shouldReportAnInterruptedConnect_whenInterruptedWhileWaitingForAFreePoolSlot() {
        settings = TestSettings.withCredentials("includeRoomDevices", "true");
        Executor full = task -> {
            Thread.currentThread().interrupt();
            throw new RejectedExecutionException("interrupted while waiting for a slot");
        };

        ConnectResult result = connector(full).connect();

        assertTrue(Thread.interrupted(), "the interrupt is kept for the host");
        assertEquals("connect interrupted", result.getErrors().get(ZoomAccountPoller.POLL_ERROR_KEY));
    }

    @Test
    void connect_shouldReportTheLogin_whenZoomRefusesIt() {
        zoom.fail("rooms?", new FailedLoginException("Invalid client secret"));

        ConnectResult result = connector().connect();

        assertTrue(result.getDevices().isEmpty());
        assertEquals("Invalid client secret", result.getErrors().get("LoginError"));
    }

    @Test
    void connect_shouldAskZoomNothing_whenCredentialsAreMissing() {
        settings = TestSettings.of("accountId", UUID.randomUUID().toString(), "login", UUID.randomUUID().toString());

        ConnectResult result = connector().connect();

        assertTrue(result.getErrors().get("LoginError").contains("clientSecret"));
        assertTrue(zoom.requests().isEmpty());
    }

    @Test
    void status_shouldBeFailing_whenTheLastPollCouldNotLogIn() {
        state.write(ZoomAccountState.ERRORS, Collections.singletonMap("LoginError", "refused"));

        assertEquals(AdapterStatus.State.FAILING, connector().status().getState());
    }

    @Test
    void status_shouldBeDegradedWithTheBooksBlock_whileTheDashboardIsExhausted() {
        long until = System.currentTimeMillis() + 3_600_000;
        state.write(ZoomAccountState.ERRORS, Collections.emptyMap());
        state.write(ZoomAccountState.BUDGET, new BudgetBook(4, null, 0, Map.of(Bucket.DASHBOARD_DAY,
                new BucketState(Mode.EXHAUSTED, 1.0, 0, System.currentTimeMillis(), 30_000, until)), 0, 0));
        state.write(ZoomAccountState.CYCLE_DURATION, 4_000L);

        AdapterStatus status = connector().status();

        assertEquals(AdapterStatus.State.DEGRADED, status.getState());
        assertEquals(until, status.getRateLimitedUntil().toEpochMilli());
        assertEquals(Duration.ofSeconds(4), status.getLastCycleDuration());
    }

    @Test
    void status_shouldBeOkWithoutABlock_whenTheBookIsUnreadable() {
        state.write(ZoomAccountState.ERRORS, Collections.emptyMap());
        cache.put(ZoomAccountState.BUDGET, "{\"level\":\"" + UUID.randomUUID() + "\"}", Duration.ofMinutes(1));

        AdapterStatus status = connector().status();

        assertEquals(AdapterStatus.State.OK, status.getState());
        assertNull(status.getRateLimitedUntil());
    }

    @Test
    void status_shouldBeOkWithoutABlock_whenTheBookCannotBeReadFromTheCache() {
        InMemoryMapCacheRepository failing = new InMemoryMapCacheRepository() {
            @Override
            public String get(String key) {
                if (ZoomAccountState.BUDGET.equals(key)) {
                    throw new IllegalStateException("read timed out");
                }
                return super.get(key);
            }
        };
        state = new ZoomAccountState(failing);
        state.write(ZoomAccountState.ERRORS, Collections.emptyMap());

        AdapterStatus status = connector().status();

        assertEquals(AdapterStatus.State.OK, status.getState());
        assertNull(status.getRateLimitedUntil());
    }

    @Test
    void status_shouldBeOkWithNothingKnown_beforeTheFirstPoll() {
        AdapterStatus status = connector().status();

        assertEquals(AdapterStatus.State.OK, status.getState());
        assertNull(status.getLastCycleDuration());
        assertTrue(zoom.requests().isEmpty());
    }

    private ZoomAccountConnector connector() {
        return connector(resources.workPool());
    }

    /**
     * A connector whose limiter waits on a fake clock, recording the waits instead of sleeping.
     */
    private ZoomAccountConnector connector(Executor workPool) {
        ZoomAccountConnector connector = new ZoomAccountConnector(settings, zoom, state, workPool);
        connector.limiter = new RateLimiter(() -> now, nanos -> {
            waits.add(nanos);
            now += nanos;
        });
        return connector;
    }
}
