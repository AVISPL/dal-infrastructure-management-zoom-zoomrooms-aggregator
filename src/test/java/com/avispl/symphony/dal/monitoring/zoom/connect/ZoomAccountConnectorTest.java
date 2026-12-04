/* Copyright (c) 2026 AVI-SPL Inc. All Rights Reserved. */
package com.avispl.symphony.dal.monitoring.zoom.connect;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.Collections;
import java.util.UUID;

import javax.security.auth.login.FailedLoginException;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.avispl.symphony.api.dal.cloud.AdapterStatus;
import com.avispl.symphony.api.dal.cloud.ConnectResult;
import com.avispl.symphony.api.dal.error.CommandFailureException;
import com.avispl.symphony.dal.monitoring.zoom.ConnectionSettings;
import com.avispl.symphony.dal.monitoring.zoom.FakeZoomApi;
import com.avispl.symphony.dal.monitoring.zoom.InMemoryMapCacheRepository;
import com.avispl.symphony.dal.monitoring.zoom.state.MetricsLimit;
import com.avispl.symphony.dal.monitoring.zoom.state.ZoomAccountState;

/**
 * ZoomAccountConnectorTest
 *
 * @author Mykola.Matsishin / Symphony Dev Team<br>
 * Created on 2026-12-04
 * @since 1.2.10
 */
class ZoomAccountConnectorTest {

    private final InMemoryMapCacheRepository cache = new InMemoryMapCacheRepository();
    private final ConnectionSettings settings = new ConnectionSettings();
    private final String roomId = UUID.randomUUID().toString();
    private final FakeZoomApi zoom = new FakeZoomApi();
    private ZoomAccountState state;

    @BeforeEach
    void setUp() {
        settings.setAccountId(UUID.randomUUID().toString());
        settings.setLogin(UUID.randomUUID().toString());
        settings.setPassword(UUID.randomUUID().toString());
        state = new ZoomAccountState(cache, settings.getAccountId(), settings.getLogin());
        zoom.answer("rooms?", "{\"rooms\":[{\"room_id\":\"" + roomId + "\",\"id\":\"u\",\"name\":\"Board\",\"status\":\"Offline\"}]}");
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
        settings.setIncludeRoomDevices(true);
        zoom.fail("rooms/" + roomId + "/devices", new CommandFailureException("zoom", "devices", "boom", 500));

        ConnectResult result = connector().connect();

        assertEquals(1, result.getDevices().size());
        assertTrue(result.getErrors().containsKey(roomId));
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
        settings.setPassword(null);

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
    void status_shouldBeDegradedWithTheBlock_whileTheMetricsAreRateLimited() {
        long until = System.currentTimeMillis() + 3_600_000;
        state.write(ZoomAccountState.ERRORS, Collections.emptyMap());
        state.write(ZoomAccountState.METRICS_LIMIT, new MetricsLimit(0, until));
        state.write(ZoomAccountState.CYCLE_DURATION, 4_000L);

        AdapterStatus status = connector().status();

        assertEquals(AdapterStatus.State.DEGRADED, status.getState());
        assertEquals(until, status.getRateLimitedUntil().toEpochMilli());
        assertEquals(Duration.ofSeconds(4), status.getLastCycleDuration());
    }

    @Test
    void status_shouldBeOkWithNothingKnown_beforeTheFirstPoll() {
        AdapterStatus status = connector().status();

        assertEquals(AdapterStatus.State.OK, status.getState());
        assertNull(status.getLastCycleDuration());
        assertTrue(zoom.requests().isEmpty());
    }

    private ZoomAccountConnector connector() {
        return new ZoomAccountConnector(settings, zoom, state);
    }
}
