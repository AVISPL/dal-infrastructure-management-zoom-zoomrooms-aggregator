/* Copyright (c) 2026 AVI-SPL Inc. All Rights Reserved. */
package com.avispl.symphony.dal.monitoring.zoom.poll;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Map;
import java.util.UUID;

import javax.security.auth.login.FailedLoginException;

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
import com.avispl.symphony.dal.monitoring.zoom.TestSettings;
import com.avispl.symphony.dal.monitoring.zoom.state.CachedResponse;
import com.avispl.symphony.dal.monitoring.zoom.state.InCallOverride;
import com.avispl.symphony.dal.monitoring.zoom.state.MetricsLimit;
import com.avispl.symphony.dal.monitoring.zoom.state.ZoomAccountState;

/**
 * ZoomAccountPollerTest
 *
 * @author Mykola.Matsishin / Symphony Dev Team<br>
 * Created on 2026-12-04
 * @since 0.1.0
 */
class ZoomAccountPollerTest {

    private static final Duration CYCLE = Duration.ofMinutes(1);

    private final InMemoryMapCacheRepository cache = new InMemoryMapCacheRepository();
    private ConnectionSettings settings = TestSettings.withCredentials();
    private final String roomA = UUID.randomUUID().toString();
    private final String roomB = UUID.randomUUID().toString();
    private final String userA = UUID.randomUUID().toString();
    private FakeZoomApi zoom;

    @BeforeEach
    void setUp() {
        zoom = new FakeZoomApi()
                .answer("rooms?", "{\"rooms\":[" + room(roomA, userA) + "," + room(roomB, UUID.randomUUID().toString()) + "]}")
                .answer("metrics/zoomrooms?", "{\"zoom_rooms\":[{\"id\":\"" + roomA + "\",\"device_ip\":\"10.0.0.1\",\"status\":\"In Meeting\"}]}")
                .answer("users/", "{\"role_name\":\"Admin\",\"email\":\"room@example.com\"}")
                .answer("rooms/" + roomA + "/devices", "{\"devices\":[{\"id\":\"d1\",\"device_type\":\"Controller\",\"status\":\"Online\"}]}");
    }

    @Test
    void poll_shouldReportTheScopedRoomsWithTheirGroups_andListEveryRoom() {
        PollResult result = poller().poll(scope(roomA));

        assertEquals(1, result.getDevices().size());
        AggregatedDevice room = result.getDevices().get(0);
        assertEquals(roomA, room.getDeviceId());
        assertEquals("Admin", room.getProperties().get("RoomUserDetails#RoleName"));
        assertEquals("1", room.getProperties().get("RoomDevicesControllers#OnlineDevicesTotal"));
        assertTrue(((EndpointStatistics) room.getMonitoredStatistics().get(0)).isInCall());
        assertEquals(new HashSet<>(Arrays.asList(roomA, roomB)), result.getListed());
        assertTrue(result.getObservedAt().get(roomA).containsKey("RoomUserDetails#RoleName"));
        assertTrue(result.getErrors().isEmpty());
        assertEquals(0, zoom.count("users/" + UUID.randomUUID()), "only the scoped room is asked about");
        assertEquals(1, zoom.count("users/"));
    }

    @Test
    void poll_shouldAskZoomNothing_whenAnotherNodePolledWithinTheCooldowns() {
        PollResult first = poller().poll(scope(roomA));
        FakeZoomApi second = new FakeZoomApi();

        PollResult again = new ZoomAccountPoller(settings, second, state()).poll(scope(roomA));

        assertTrue(second.requests().isEmpty(), second.requests().toString());
        assertEquals(first.getDevices().get(0).getProperties(), again.getDevices().get(0).getProperties());
    }

    @Test
    void poll_shouldAskZoomAgain_whenTheCachedResponsesExpired() {
        poller().poll(scope(roomA));
        cache.expireAll();

        poller().poll(scope(roomA));

        assertEquals(2, zoom.count("rooms?"));
        assertEquals(2, zoom.count("users/"));
    }

    @Test
    void poll_shouldKeepTheCachedGroupAndReportTheRoomError_whenTheGroupFailsAfterItWasCached() {
        poller().poll(scope(roomA));
        zoom.fail("users/", new CommandFailureException("zoom", "users", "boom", 500));
        dueNow(ZoomAccountState.room(roomA, ZoomAccountState.USER));

        PollResult result = poller().poll(scope(roomA));

        assertEquals(1, result.getDevices().size());
        assertEquals("Admin", result.getDevices().get(0).getProperties().get("RoomUserDetails#RoleName"));
        assertTrue(result.getErrors().get(roomA).startsWith("user: "));
        assertEquals(2, zoom.count("users/"), "the failed group is due again on the next poll");
    }

    @Test
    void poll_shouldLeaveTheRoomOut_whenOneOfItsGroupsWasNeverFetched() {
        zoom.fail("users/", new CommandFailureException("zoom", "users", "boom", 500));

        PollResult result = poller().poll(scope(roomA));

        assertTrue(result.getDevices().isEmpty());
        assertTrue(result.getErrors().containsKey(roomA));
    }

    @Test
    void poll_shouldStopWithALoginError_whenZoomRefusesTheLogin() {
        zoom.fail("rooms?", new FailedLoginException("Invalid client secret"));

        PollResult result = poller().poll(scope(roomA));

        assertTrue(result.getDevices().isEmpty());
        assertEquals("Invalid client secret", result.getErrors().get("LoginError"));
        Map<String, String> statistics = ((ExtendedStatistics) result.getAggregatorStatistics().get(0)).getStatistics();
        assertEquals("Invalid client secret", statistics.get("Errors#LoginError"));
    }

    @Test
    void poll_shouldStop_whenInterruptedWhileListingTheRooms() {
        zoom.fail("rooms?", new InterruptedException());

        PollResult result = poller().poll(scope(roomA));

        assertTrue(Thread.interrupted(), "the interrupt is kept for the host");
        assertEquals("poll interrupted", result.getErrors().get(ZoomAccountPoller.POLL_ERROR_KEY));
        assertFalse(result.getErrors().containsKey("ZoomRoomsListRetrievalError"));
        assertEquals(0, zoom.count("metrics/zoomrooms?"), "an interrupted poll asks Zoom nothing more");
    }

    @Test
    void poll_shouldNotRequestTheMetrics_whileA429BlocksThem() {
        state().write(ZoomAccountState.METRICS_LIMIT, new MetricsLimit(0, System.currentTimeMillis() + 3_600_000));

        poller().poll(scope(roomA));

        assertEquals(0, zoom.count("metrics/zoomrooms?"));
    }

    @Test
    void poll_shouldKeepTheCachedMetricsWithoutAnError_whenZoomAnswers429() {
        poller().poll(scope(roomA));
        zoom.fail("metrics/zoomrooms?", new CommandFailureException("zoom", "metrics", "limit", 429));
        dueNow(ZoomAccountState.METRICS);

        PollResult result = poller().poll(scope(roomA));

        assertEquals(2, zoom.count("metrics/zoomrooms?"));
        assertFalse(result.getErrors().containsKey("ZoomRoomsMetricsRetrievalError"));
        assertEquals(1, result.getDevices().size());
    }

    @Test
    void poll_shouldTakeTheRoomsInCallFromTheWebhook_whenAMeetingEventIsNewerThanTheMetrics() {
        zoom.answer("metrics/zoomrooms?", "{\"zoom_rooms\":[{\"id\":\"" + roomA + "\",\"device_ip\":\"10.0.0.1\",\"status\":\"Available\"}]}");
        state().write(ZoomAccountState.override(roomA), new InCallOverride(true, System.currentTimeMillis()));

        AggregatedDevice room = poller().poll(scope(roomA)).getDevices().get(0);

        assertTrue(((EndpointStatistics) room.getMonitoredStatistics().get(0)).isInCall());
    }

    @Test
    void poll_shouldCountTheReportedDevicesAndTheCycle_inTheAggregatorStatistics() {
        zoom.answer("rooms/" + roomB + "/devices", "{\"devices\":[]}");

        ExtendedStatistics statistics = (ExtendedStatistics) poller().poll(scope(roomA, roomB)).getAggregatorStatistics().get(0);

        assertEquals("2", statistics.getDynamicStatistics().get("MonitoredDevicesTotal"));
        assertEquals("1", statistics.getStatistics().get("MonitoringCycleInterval(min)"));
    }

    @Test
    void poll_shouldListRoomsOfTheConfiguredLocationsOnly() {
        settings = TestSettings.withCredentials("zoomRoomLocations", "HQ");
        zoom.answer("rooms/locations", "{\"locations\":[{\"id\":\"loc1\",\"name\":\"HQ\"},{\"id\":\"loc2\",\"name\":\"HQ2\"}]}");

        poller().poll(scope(roomA));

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

        PollResult result = poller().poll(scope(roomA));

        assertTrue(result.getErrors().isEmpty(), result.getErrors().toString());
        assertEquals(2, zoom.count("rooms/account_settings"), "meeting and alert");
        assertEquals(2, zoom.count("rooms/" + roomA + "/settings"), "meeting and alert");
        assertEquals(1, zoom.count("metrics/zoomrooms/" + roomA));
        assertEquals("true", result.getDevices().get(0).getProperties().get("RoomControlsMeetingSettings#UpcomingMeetingAlert"));
    }

    @Test
    void poll_shouldWriteEveryEntryForFiveCycles() {
        poller().poll(scope(roomA));

        assertTrue(cache.entries().keySet().stream().allMatch(key -> CYCLE.multipliedBy(5).equals(cache.lifetime(key))));
    }

    private ZoomAccountPoller poller() {
        return new ZoomAccountPoller(settings, zoom, state());
    }

    private ZoomAccountState state() {
        return new ZoomAccountState(cache);
    }

    private static PollScope scope(String... devices) {
        return new PollScope(new HashSet<>(Arrays.asList(devices)), CYCLE);
    }

    /**
     * Makes a cached response due now, keeping it: its cooldown has passed.
     */
    private void dueNow(String key) {
        ZoomAccountState state = state();
        CachedResponse cached = state.read(key, CachedResponse.class);
        state.write(key, new CachedResponse(cached.at(), 0L, cached.body()));
    }

    private static String room(String roomId, String userId) {
        return "{\"room_id\":\"" + roomId + "\",\"id\":\"" + userId + "\",\"name\":\"Room " + roomId + "\",\"status\":\"Available\"}";
    }
}
