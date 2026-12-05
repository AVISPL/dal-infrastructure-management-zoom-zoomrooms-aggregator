/* Copyright (c) 2026 AVI-SPL Inc. All Rights Reserved. */
package com.avispl.symphony.dal.monitoring.zoom.mapping;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import com.avispl.symphony.api.dal.dto.control.AdvancedControllableProperty;
import com.avispl.symphony.api.dal.dto.monitor.EndpointStatistics;
import com.avispl.symphony.api.dal.dto.monitor.Statistics;
import com.avispl.symphony.api.dal.dto.monitor.aggregator.AggregatedDevice;
import com.avispl.symphony.dal.monitoring.zoom.ConnectionSettings;
import com.avispl.symphony.dal.monitoring.zoom.state.BudgetBook;
import com.avispl.symphony.dal.monitoring.zoom.state.CachedResponse;
import com.avispl.symphony.dal.monitoring.zoom.state.InCallOverride;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * RoomMapper
 * <p>
 * Builds a Zoom Room and its room devices from cached Zoom responses, with the same properties, controls and inCall as the CommProxy
 * adapter. Pure: reads only {@link RoomData}, the settings and the degradation level.
 *
 * @author Mykola.Matsishin / Symphony Dev Team<br>
 * Created on 2026-12-04
 * @since 0.1.0
 */
public final class RoomMapper {

    private static final String OFFLINE_UPTIME = "ZR Offline";

    private final ConnectionSettings settings;
    private final int level;

    public RoomMapper(ConnectionSettings settings) {
        this(settings, 0);
    }

    /**
     * @param level the degradation level the poll works at; at the top one no metrics are requested
     */
    public RoomMapper(ConnectionSettings settings, int level) {
        this.settings = settings;
        this.level = level;
    }

    /**
     * Whether the room's status is a meeting, as {@link #map(RoomData)} decides it.
     */
    public boolean inMeeting(RoomData data) {
        return DeviceStatus.isInCall(status(data).value());
    }

    /**
     * A hash of what the account-level call knows of the room: the JSON text of its rooms list and metrics entries (content only) and the
     * status they resolve to, which can change with only the times the two came.
     */
    public int accountFingerprint(RoomData data) {
        // shortcut: a 32-bit hash, a collision delays a change to the room's next report by interval; use a digest if one is ever seen
        return Objects.hash(text(data.room), text(data.metric), status(data).value());
    }

    /**
     * A hash of what a batch adds to the room: the JSON text of its groups' bodies and its webhook inCall.
     */
    public static int groupsFingerprint(RoomData data) {
        InCallOverride override = data.override;
        return Objects.hash(text(body(data.user)), text(body(data.devices)), text(body(data.settings)), text(body(data.live)),
                override == null ? null : override.inCall() + "@" + override.at());
    }

    private static JsonNode body(CachedResponse response) {
        return response == null ? null : response.body();
    }

    /**
     * The JSON text: unlike {@link JsonNode#hashCode()}, which sums its fields, its hash tells two fields flipped in opposite directions
     * apart, and it is the same on every JVM.
     */
    private static String text(JsonNode node) {
        return node == null ? null : node.toString();
    }

    /**
     * A room's status, the epoch millis of the response it came from, and whether that was the metrics.
     */
    private record Status(String value, long at, boolean fromMetrics) {
    }

    /**
     * The room's status from the fresher of the two responses that carry it: the metrics' when they are on, hold the room and are not
     * older than the rooms list; else the rooms list's. Metrics refresh far less often than the rooms list, so the older one would report
     * a meeting start or end minutes late.
     */
    private Status status(RoomData data) {
        String listed = data.room.path("status").asText().replace(" ", "");
        if (!settings.isIncludeRoomsMetrics() || data.metric == null || data.metricsAt == null || data.roomsAt > data.metricsAt) {
            return new Status(listed, data.roomsAt, false);
        }
        String status = metricProperties(data.metric).getOrDefault(PropertyNameConstants.METRICS_ROOM_STATUS, listed);
        return new Status(status, data.metricsAt, true);
    }

    private static Map<String, String> metricProperties(JsonNode metric) {
        Map<String, String> metrics = new HashMap<>();
        ZoomMapping.processor().applyProperties(metrics, metric, "ZoomRoomMetrics");
        return metrics;
    }

    /**
     * Whether the cache holds every response the room needs: the metrics (when on and requested at this level) and each of its enabled
     * groups.
     */
    public boolean complete(RoomData data) {
        return (!settings.isIncludeRoomsMetrics() || level >= BudgetBook.TOP_LEVEL || data.metricsAt != null)
                && (!settings.collectsUserDetails() || data.user != null)
                && (!settings.collectsRoomDevices() || data.devices != null)
                && (!settings.collectsRoomSettings() || data.settings != null);
    }

    /**
     * The room first, then its room devices when {@code includeRoomDevices} is on.
     */
    public List<MappedDevice> map(RoomData data) {
        Map<String, Long> times = new HashMap<>();
        AggregatedDevice room = identity(data, times);
        Map<String, String> properties = new HashMap<>(room.getProperties() == null ? Map.of() : room.getProperties());
        List<AdvancedControllableProperty> controls = new ArrayList<>();

        Status status = status(data);
        applyMetrics(data, status, properties, times);
        applyInCall(data, status, room, times);
        if (DeviceStatus.isInCall(status.value())) {
            applyLiveMeeting(data, properties, times);
        }
        if (settings.collectsUserDetails() && data.user != null && data.user.body() != null) {
            Map<String, String> user = new HashMap<>();
            ZoomMapping.processor().applyProperties(user, data.user.body(), "RoomUserDetails");
            put(properties, times, user, data.user.at());
        }
        if (settings.showsRoomDevicesGroup() && data.devices != null) {
            applyRoomDevicesGroup(data.devices, room, properties, times);
        }
        if (settings.collectsRoomSettings() && data.settings != null) {
            applySettings(data.settings, properties, controls, times);
        }
        if (Boolean.FALSE.equals(room.getDeviceOnline())) {
            properties.put(PropertyNameConstants.METRICS_DATA_DEVICE_UPTIME, OFFLINE_UPTIME);
            properties.put(PropertyNameConstants.METRICS_DATA_DEVICE_UPTIME_MIN, OFFLINE_UPTIME);
        }
        room.setProperties(properties);
        room.setControllableProperties(controls);

        List<MappedDevice> mapped = new ArrayList<>();
        mapped.add(new MappedDevice(room, times));
        if (settings.isIncludeRoomDevices() && data.devices != null && data.devices.body() != null) {
            for (JsonNode node : data.devices.body()) {
                AggregatedDevice device = RoomDeviceMapper.map(room.getDeviceId(), node);
                if (device != null) {
                    mapped.add(roomDevice(device, room, times, data.devices.at()));
                }
            }
        }
        return mapped;
    }

    private static AggregatedDevice identity(RoomData data, Map<String, Long> times) {
        ObjectNode page = JsonNodeFactory.instance.objectNode();
        page.putArray("rooms").add(data.room);
        AggregatedDevice room = ZoomMapping.processor().extractDevices(page).get(0);
        if (room.getProperties() != null) {
            room.getProperties().keySet().forEach(key -> times.put(key, data.roomsAt));
        }
        times.put(MappedDevice.ONLINE, data.roomsAt);
        return room;
    }

    /**
     * The metrics' properties, timed by the metrics; the room status only when it came from them, else the rooms list's stands.
     */
    private void applyMetrics(RoomData data, Status status, Map<String, String> properties, Map<String, Long> times) {
        if (!settings.isIncludeRoomsMetrics() || data.metric == null || data.metricsAt == null) {
            return;
        }
        Map<String, String> metrics = metricProperties(data.metric);
        if (!status.fromMetrics()) {
            metrics.remove(PropertyNameConstants.METRICS_ROOM_STATUS);
        }
        String startedAt = metrics.get("Metrics#LastStartTime");
        if (startedAt != null) {
            Duration uptime = Duration.between(Instant.parse(startedAt), Instant.now());
            metrics.put(PropertyNameConstants.METRICS_DATA_DEVICE_UPTIME, normalizeUptime(uptime.toMinutes() * 60));
            metrics.put(PropertyNameConstants.METRICS_DATA_DEVICE_UPTIME_MIN, String.valueOf(uptime.toMinutes()));
        }
        metrics.put(PropertyNameConstants.METRICS_DATA_RETRIEVED_TIME, ZoomMapping.retrievedTime(data.metricsAt));
        RoomStatusProcessor.processIssuesList(metrics.remove(PropertyNameConstants.METRICS_ISSUES))
                .forEach((key, value) -> metrics.put(PropertyNameConstants.ROOM_STATUS_GROUP + key, value));
        put(properties, times, metrics, data.metricsAt);
    }

    /**
     * inCall from the webhook while it holds over the response the status came from, else from the status; none when metrics are off and
     * no webhook told.
     */
    private void applyInCall(RoomData data, Status status, AggregatedDevice room, Map<String, Long> times) {
        boolean metricsOn = settings.isIncludeRoomsMetrics();
        boolean inCall;
        long at;
        if (data.override != null && data.override.holdsOver(metricsOn ? status.at() : null)) {
            inCall = data.override.inCall();
            at = data.override.at();
        } else if (metricsOn) {
            inCall = DeviceStatus.isInCall(status.value());
            at = status.at();
        } else {
            return;
        }
        EndpointStatistics endpoint = new EndpointStatistics();
        endpoint.setInCall(inCall);
        room.setMonitoredStatistics(new ArrayList<>(List.<Statistics>of(endpoint)));
        times.put(MappedDevice.IN_CALL, at);
    }

    private void applyLiveMeeting(RoomData data, Map<String, String> properties, Map<String, Long> times) {
        if (!settings.getBoolean("displayLiveMeetingDetails")) {
            return;
        }
        long threshold = settings.getLong("liveMeetingDetailsDailyRequestRateThreshold");
        if (data.metricsLimit == null || !data.metricsLimit.leaves(threshold)) {
            properties.put(PropertyNameConstants.LIVE_MEETING_GROUP_WARNING, String.format("Daily request rate threshold of %s for the Meeting "
                    + "Dashboard API was reached.", threshold));
            return;
        }
        if (data.live != null && data.live.body() != null && data.live.body().has("live_meeting")) {
            Map<String, String> live = new HashMap<>();
            ZoomMapping.processor().applyProperties(live, data.live.body(), "ZoomRoomMeeting");
            live.put(PropertyNameConstants.LIVE_MEETING_DATA_RETRIEVED_TIME, ZoomMapping.retrievedTime(data.live.at()));
            put(properties, times, live, data.live.at());
        }
    }

    /**
     * Counts of the room's devices per type, online and offline, with their app versions and systems. As in the CommProxy adapter, every
     * listed device also sets the room's online, so the last one listed wins over the rooms list.
     */
    private static void applyRoomDevicesGroup(CachedResponse devices, AggregatedDevice room, Map<String, String> properties,
            Map<String, Long> times) {
        if (devices.body() == null || !devices.body().isArray()) {
            return;
        }
        Map<String, List<Map<String, String>>> byType = new LinkedHashMap<>();
        for (JsonNode node : devices.body()) {
            Map<String, String> device = new HashMap<>();
            ZoomMapping.processor().applyProperties(device, node, "RoomDevice");
            room.setDeviceOnline(DeviceStatus.isOnline(node.at("/status").asText()));
            times.put(MappedDevice.ONLINE, devices.at());
            byType.computeIfAbsent(device.get(PropertyNameConstants.DEVICE_TYPE_PROPERTY), type -> new ArrayList<>()).add(device);
        }
        Map<String, String> group = new HashMap<>();
        byType.forEach((type, typeDevices) -> {
            List<String> onlineVersions = new ArrayList<>();
            List<String> offlineVersions = new ArrayList<>();
            List<String> onlineSystems = new ArrayList<>();
            List<String> offlineSystems = new ArrayList<>();
            int online = 0;
            int offline = 0;
            for (Map<String, String> device : typeDevices) {
                String appVersion = device.get(PropertyNameConstants.APP_VERSION_PROPERTY);
                String system = device.get(PropertyNameConstants.DEVICE_SYSTEM_PROPERTY);
                boolean isOnline = Objects.equals("Online", device.get(PropertyNameConstants.DEVICE_STATUS_PROPERTY));
                if (appVersion != null && !appVersion.isEmpty()) {
                    (isOnline ? onlineVersions : offlineVersions).add(String.format("%s [%s]", appVersion, system));
                }
                if (system != null && !system.isEmpty()) {
                    (isOnline ? onlineSystems : offlineSystems).add(system);
                }
                if (isOnline) {
                    online++;
                } else {
                    offline++;
                }
            }
            group.put(roomDevicesProperty(type, PropertyNameConstants.ONLINE_APP_VERSIONS_PROPERTY), String.join("; ", onlineVersions));
            group.put(roomDevicesProperty(type, PropertyNameConstants.OFFLINE_APP_VERSIONS_PROPERTY), String.join("; ", offlineVersions));
            group.put(roomDevicesProperty(type, PropertyNameConstants.ONLINE_DEVICE_SYSTEMS_PROPERTY), String.join("; ", onlineSystems));
            group.put(roomDevicesProperty(type, PropertyNameConstants.OFFLINE_DEVICE_SYSTEMS_PROPERTY), String.join("; ", offlineSystems));
            group.put(roomDevicesProperty(type, PropertyNameConstants.ONLINE_DEVICES_TOTAL_PROPERTY), String.valueOf(online));
            group.put(roomDevicesProperty(type, PropertyNameConstants.OFFLINE_DEVICES_TOTAL_PROPERTY), String.valueOf(offline));
        });
        put(properties, times, group, devices.at());
    }

    private static String roomDevicesProperty(String type, String name) {
        return String.format(PropertyNameConstants.ROOM_DEVICES_TEMPLATE_PROPERTY, type, name);
    }

    /**
     * Room meeting and alert settings as properties and controls; a control whose setting Zoom did not return goes with its property.
     */
    private static void applySettings(CachedResponse response, Map<String, String> properties, List<AdvancedControllableProperty> controls,
            Map<String, Long> times) {
        JsonNode body = response.body();
        if (body == null) {
            return;
        }
        Map<String, String> values = new HashMap<>();
        List<AdvancedControllableProperty> settingControls = new ArrayList<>();
        if (body.hasNonNull("meeting")) {
            ZoomMapping.processor().applyProperties(values, settingControls, body.get("meeting"), "RoomMeetingSettings");
        }
        JsonNode alert = body.get("alert");
        if (alert != null && !alert.isNull()) {
            ZoomMapping.processor().applyProperties(values, settingControls, alert, "RoomAlertSettings");
            JsonNode battery = alert.path("notification").get("battery_percentage");
            if (battery != null) {
                // not in the yml mapping yet (SYAL-625): a Numeric control built by hand, as in the CommProxy adapter
                String name = PropertyNameConstants.ROOM_CONTROLS_ALERT_SETTINGS_GROUP + "BatteryPercentage";
                values.put(name, String.valueOf(battery.asInt()));
                AdvancedControllableProperty control = new AdvancedControllableProperty();
                control.setType(new AdvancedControllableProperty.Numeric());
                control.setTimestamp(new Date(response.at()));
                control.setValue(battery.asInt());
                control.setName(name);
                settingControls.add(control);
            }
        }
        ZoomMapping.dropUnsetControls(settingControls, values);
        put(properties, times, values, response.at());
        controls.addAll(settingControls);
    }

    private MappedDevice roomDevice(AggregatedDevice device, AggregatedDevice room, Map<String, Long> roomTimes, long at) {
        Map<String, Long> times = new HashMap<>();
        device.getProperties().keySet().forEach(key -> times.put(key, at));
        times.put(MappedDevice.ONLINE, at);
        if (settings.getBoolean("includeRoomDevicesInCalls") && room.getMonitoredStatistics() != null) {
            device.setMonitoredStatistics(new ArrayList<>(room.getMonitoredStatistics()));
            Long inCallAt = roomTimes.get(MappedDevice.IN_CALL);
            if (inCallAt != null) {
                times.put(MappedDevice.IN_CALL, inCallAt);
            }
        }
        return new MappedDevice(device, times);
    }

    private static void put(Map<String, String> properties, Map<String, Long> times, Map<String, String> values, long at) {
        properties.putAll(values);
        values.keySet().forEach(key -> times.put(key, at));
    }

    /**
     * Seconds as "x d x hr x min x sec", zero parts left out, as in the CommProxy adapter.
     */
    static String normalizeUptime(long uptimeSeconds) {
        StringBuilder uptime = new StringBuilder();
        long days = uptimeSeconds / 86400;
        long hours = uptimeSeconds % 86400 / 3600;
        long minutes = uptimeSeconds % 3600 / 60;
        if (days > 0) {
            uptime.append(days).append(" d ");
        }
        if (hours > 0) {
            uptime.append(hours).append(" hr ");
        }
        if (minutes > 0) {
            uptime.append(minutes).append(" min ");
        }
        return uptime.append(uptimeSeconds % 60).append(" sec").toString();
    }
}
