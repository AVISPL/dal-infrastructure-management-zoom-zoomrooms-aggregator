/* Copyright (c) 2026 AVI-SPL Inc. All Rights Reserved. */
package com.avispl.symphony.dal.monitoring.zoom.mapping;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import com.avispl.symphony.api.dal.dto.monitor.EndpointStatistics;
import com.avispl.symphony.api.dal.dto.monitor.aggregator.AggregatedDevice;
import com.avispl.symphony.dal.monitoring.zoom.ConnectionSettings;
import com.avispl.symphony.dal.monitoring.zoom.TestSettings;
import com.avispl.symphony.dal.monitoring.zoom.state.CachedResponse;
import com.avispl.symphony.dal.monitoring.zoom.state.InCallOverride;
import com.avispl.symphony.dal.monitoring.zoom.state.MetricsLimit;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * RoomMapperTest
 *
 * @author Mykola.Matsishin / Symphony Dev Team<br>
 * Created on 2026-12-04
 * @since 0.1.0
 */
class RoomMapperTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    private ConnectionSettings settings = TestSettings.of();
    private final String roomId = UUID.randomUUID().toString();
    private final String userId = UUID.randomUUID().toString();

    @Test
    void map_shouldTakeStatusIssuesAndUptimeFromTheMetrics_andTimeThemByTheMetrics() throws Exception {
        long roomsAt = 1_000L;
        long metricsAt = 2_000L;
        RoomData data = new RoomData(room("Available"), roomsAt).metric(metric("In Meeting", "[\"Room Controller disconnected\"]"), metricsAt);

        MappedDevice mapped = new RoomMapper(settings).map(data).get(0);
        Map<String, String> properties = mapped.device().getProperties();

        assertEquals("InMeeting", properties.get("Metrics#RoomStatus"));
        assertEquals("DISCONNECTED", properties.get("RoomStatus#RoomController"));
        assertFalse(properties.containsKey("Metrics#Issues"));
        assertTrue(properties.containsKey("Metrics#Uptime(min)"));
        assertEquals("1970-01-01T00:00:02Z", properties.get("Metrics#DataRetrievedTime"));
        assertTrue(inCall(mapped.device()));
        assertEquals(metricsAt, mapped.times().get(MappedDevice.IN_CALL).longValue());
        assertEquals(metricsAt, mapped.device().getTimestamp().longValue());
        assertEquals(userId, mapped.device().getSerialNumber());
    }

    @Test
    void map_shouldTakeStatusAndInCallFromTheRoomsList_andTimeThemByIt_whenTheRoomsListIsNewerThanTheMetrics() throws Exception {
        long metricsAt = 1_000L;
        long roomsAt = 2_000L;
        RoomData data = new RoomData(room("InMeeting"), roomsAt).metric(metric("Available", null), metricsAt);
        RoomMapper mapper = new RoomMapper(settings);

        MappedDevice mapped = mapper.map(data).get(0);

        assertEquals("InMeeting", mapped.device().getProperties().get("Metrics#RoomStatus"));
        assertEquals(roomsAt, mapped.times().get("Metrics#RoomStatus").longValue());
        assertTrue(inCall(mapped.device()));
        assertEquals(roomsAt, mapped.times().get(MappedDevice.IN_CALL).longValue());
        assertTrue(mapper.inMeeting(data), "inMeeting agrees with map");
        assertEquals("1970-01-01T00:00:01Z", mapped.device().getProperties().get("Metrics#DataRetrievedTime"), "the rest stays from the metrics");
    }

    @Test
    void map_shouldTimeStatusAndInCallByTheRoomsList_whenTheNewerMetricsDoNotHoldTheRoom() throws Exception {
        long roomsAt = 1_000L;
        long eventAt = roomsAt - InCallOverride.SETTLE_MS + 1;
        RoomData data = new RoomData(room("InMeeting"), roomsAt).metric(null, roomsAt + InCallOverride.SETTLE_MS);
        RoomMapper mapper = new RoomMapper(settings);

        MappedDevice mapped = mapper.map(data).get(0);
        MappedDevice overridden = mapper.map(data.override(new InCallOverride(false, eventAt))).get(0);

        assertTrue(inCall(mapped.device()));
        assertEquals(roomsAt, mapped.times().get(MappedDevice.IN_CALL).longValue());
        assertEquals(roomsAt, mapped.times().get("Metrics#RoomStatus").longValue());
        assertFalse(inCall(overridden.device()), "the webhook holds over the rooms list, observed within its settle time");
    }

    @Test
    void map_shouldTakeStatusAndInCallFromTheMetrics_whenTheyCameWithTheRoomsList() throws Exception {
        long at = 1_000L;
        RoomData data = new RoomData(room("InMeeting"), at).metric(metric("Available", null), at);
        RoomMapper mapper = new RoomMapper(settings);

        MappedDevice mapped = mapper.map(data).get(0);

        assertEquals("Available", mapped.device().getProperties().get("Metrics#RoomStatus"));
        assertFalse(inCall(mapped.device()));
        assertFalse(mapper.inMeeting(data));
    }

    @Test
    void map_shouldTakeInCallFromTheWebhook_whileTheRoomsListIsNewerButOlderThanItsSettleTime() throws Exception {
        long eventAt = 10_000L;
        RoomData data = new RoomData(room("Available"), eventAt + InCallOverride.SETTLE_MS - 1).metric(metric("Available", null), 1_000L)
                .override(new InCallOverride(true, eventAt));

        assertTrue(inCall(new RoomMapper(settings).map(data).get(0).device()));
    }

    @Test
    void map_shouldTakeInCallFromTheRoomsList_onceItHasSettled_whenItIsNewerThanTheMetrics() throws Exception {
        long eventAt = 10_000L;
        RoomData data = new RoomData(room("Available"), eventAt + InCallOverride.SETTLE_MS).metric(metric("Available", null), 1_000L)
                .override(new InCallOverride(true, eventAt));

        assertFalse(inCall(new RoomMapper(settings).map(data).get(0).device()));
    }

    @Test
    void map_shouldTakeInCallFromTheWebhook_whileTheMetricsAreOlderThanItsSettleTime() throws Exception {
        long eventAt = 10_000L;
        RoomData data = new RoomData(room("Available"), 1_000L).metric(metric("Available", null), eventAt + InCallOverride.SETTLE_MS - 1)
                .override(new InCallOverride(true, eventAt));

        MappedDevice mapped = new RoomMapper(settings).map(data).get(0);

        assertTrue(inCall(mapped.device()));
        assertEquals(eventAt, mapped.times().get(MappedDevice.IN_CALL).longValue());
    }

    @Test
    void map_shouldTakeInCallFromTheMetrics_onceTheyHaveSettled() throws Exception {
        long eventAt = 10_000L;
        RoomData data = new RoomData(room("Available"), 1_000L).metric(metric("Available", null), eventAt + InCallOverride.SETTLE_MS)
                .override(new InCallOverride(true, eventAt));

        assertFalse(inCall(new RoomMapper(settings).map(data).get(0).device()));
    }

    @Test
    void map_shouldReportNoInCall_whenMetricsAreOffAndNoWebhookTold() throws Exception {
        settings = TestSettings.of("includeRoomsMetrics", "false");

        AggregatedDevice room = new RoomMapper(settings).map(new RoomData(room("InMeeting"), 1_000L)).get(0).device();

        assertNull(room.getMonitoredStatistics());
    }

    @Test
    void map_shouldLeaveTheRoomStatusAsTheRoomsListMapsIt_whenMetricsAreOffAndTheRoomHasNoStatus() throws Exception {
        settings = TestSettings.of("includeRoomsMetrics", "false");
        JsonNode room = JSON.readTree("{\"room_id\":\"" + roomId + "\",\"id\":\"" + userId + "\",\"name\":\"Room\"}");

        Map<String, String> properties = new RoomMapper(settings).map(new RoomData(room, 1_000L)).get(0).device().getProperties();

        assertNull(properties.get("Metrics#RoomStatus"));
    }

    @Test
    void map_shouldMarkTheUptimeOffline_whenTheRoomIsOffline() throws Exception {
        AggregatedDevice room = new RoomMapper(settings).map(new RoomData(room("Offline"), 1_000L)).get(0).device();

        assertFalse(room.getDeviceOnline());
        assertEquals("ZR Offline", room.getProperties().get("Metrics#Uptime"));
    }

    @Test
    void map_shouldCountTheRoomDevicesAndListThem_whenRoomDevicesAreIncluded() throws Exception {
        settings = TestSettings.of("includeRoomDevices", "true", "includeRoomDevicesInCalls", "true");
        long devicesAt = 3_000L;
        JsonNode devices = JSON.readTree("[{\"id\":\"d1\",\"room_name\":\"R\",\"device_hostname\":\"pc\",\"device_type\":\"Zoom Rooms Computer\","
                + "\"app_version\":\"5.1\",\"device_system\":\"Win 10\",\"status\":\"Online\",\"device_mac_addresses\":[\"aabbccddeeff\"]},"
                + "{\"id\":\"d2\",\"room_name\":\"R\",\"serial_number\":\"s2\",\"device_type\":\"Controller\",\"status\":\"Offline\"}]");
        RoomData data = new RoomData(room("InMeeting"), 1_000L).metric(metric("In Meeting", null), 2_000L)
                .devices(new CachedResponse(devicesAt, devicesAt + 1, devices));

        List<MappedDevice> mapped = new RoomMapper(settings).map(data);
        Map<String, String> room = mapped.get(0).device().getProperties();

        assertEquals("1", room.get("RoomDevicesZoomRoomsComputers#OnlineDevicesTotal"));
        assertEquals("5.1 [Win 10]", room.get("RoomDevicesZoomRoomsComputers#OnlineAppVersions"));
        assertEquals("1", room.get("RoomDevicesControllers#OfflineDevicesTotal"));
        assertFalse(mapped.get(0).device().getDeviceOnline(), "the last listed device sets the room's online, as in CommProxy");
        assertEquals(3, mapped.size());
        AggregatedDevice computer = mapped.get(1).device();
        assertEquals("R: pc", computer.getDeviceName());
        assertEquals("Zoom Rooms", computer.getCategory());
        assertEquals("aa:bb:cc:dd:ee:ff", computer.getMacAddresses().get(0));
        assertEquals(roomId, computer.getProperties().get(RoomDeviceMapper.ZOOM_ROOM_ID_PROPERTY));
        assertTrue(inCall(computer), "a room device follows its room's call when includeRoomDevicesInCalls is on");
        assertEquals("AV Controllers", mapped.get(2).device().getCategory());
    }

    @Test
    void map_shouldOfferTheRoomSettingsAsControls_andDropControlsZoomDidNotReturn() throws Exception {
        settings = TestSettings.of("displayRoomSettings", "true");
        JsonNode body = JSON.readTree("{\"meeting\":{\"zoom_rooms\":{\"upcoming_meeting_alert\":true}},"
                + "\"alert\":{\"notification\":{\"battery_percentage\":20}}}");
        RoomData data = new RoomData(room("Available"), 1_000L).settings(new CachedResponse(4_000L, 5_000L, body));

        AggregatedDevice room = new RoomMapper(settings).map(data).get(0).device();

        assertEquals("true", room.getProperties().get("RoomControlsMeetingSettings#UpcomingMeetingAlert"));
        assertEquals("20", room.getProperties().get("RoomControlsAlertSettings#BatteryPercentage"));
        assertFalse(room.getProperties().containsKey("RoomControlsMeetingSettings#ShowAlertBeforeMeeting"));
        assertTrue(room.getControllableProperties().stream().anyMatch(control -> control.getName().endsWith("#UpcomingMeetingAlert")));
        assertTrue(room.getControllableProperties().stream().noneMatch(control -> control.getName().endsWith("#ShowAlertBeforeMeeting")));
    }

    @Test
    void map_shouldWarnInsteadOfLiveMeetingDetails_whenTheMetricsBudgetIsBelowTheThreshold() throws Exception {
        settings = TestSettings.of("displayLiveMeetingDetails", "true");
        RoomData data = new RoomData(room("InMeeting"), 1_000L).metric(metric("In Meeting", null), 2_000L)
                .metricsLimit(new MetricsLimit(settings.getInt("liveMeetingDetailsDailyRequestRateThreshold") - 1, 0L));

        Map<String, String> properties = new RoomMapper(settings).map(data).get(0).device().getProperties();

        assertTrue(properties.containsKey("LiveMeeting#Warning"));
    }

    @Test
    void inMeeting_shouldFollowTheMetrics_whenTheyAreNewerThanTheRoomsList() throws Exception {
        RoomMapper mapper = new RoomMapper(settings);

        assertTrue(mapper.inMeeting(new RoomData(room("Available"), 1L).metric(metric("In Meeting", null), 2L)));
        assertFalse(mapper.inMeeting(new RoomData(room("InMeeting"), 1L).metric(metric("Available", null), 2L)));
    }

    @Test
    void inMeeting_shouldFollowTheRoomsList_whenItIsNewerThanTheMetrics() throws Exception {
        RoomMapper mapper = new RoomMapper(settings);

        assertTrue(mapper.inMeeting(new RoomData(room("InMeeting"), 2L).metric(metric("Available", null), 1L)));
        assertFalse(mapper.inMeeting(new RoomData(room("Available"), 2L).metric(metric("In Meeting", null), 1L)));
    }

    @Test
    void inMeeting_shouldFollowTheRoomsList_whenMetricsAreOff() throws Exception {
        settings = TestSettings.of("includeRoomsMetrics", "false");

        assertTrue(new RoomMapper(settings).inMeeting(new RoomData(room("InMeeting"), 2L).metric(metric("Available", null), 3L)));
    }

    private JsonNode room(String status) throws Exception {
        return JSON.readTree("{\"room_id\":\"" + roomId + "\",\"id\":\"" + userId + "\",\"name\":\"Room\",\"status\":\"" + status + "\"}");
    }

    private JsonNode metric(String status, String issues) throws Exception {
        return JSON.readTree("{\"id\":\"" + roomId + "\",\"device_ip\":\"10.0.0.1\",\"status\":\"" + status + "\",\"last_start_time\":"
                + "\"2026-12-01T00:00:00Z\"" + (issues == null ? "" : ",\"issues\":" + issues) + "}");
    }

    private static boolean inCall(AggregatedDevice device) {
        return device.getMonitoredStatistics() != null && device.getMonitoredStatistics().stream()
                .anyMatch(statistics -> statistics instanceof EndpointStatistics && ((EndpointStatistics) statistics).isInCall());
    }
}
