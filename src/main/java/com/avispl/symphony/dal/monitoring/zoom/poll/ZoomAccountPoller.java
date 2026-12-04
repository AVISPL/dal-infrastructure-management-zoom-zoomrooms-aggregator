/* Copyright (c) 2026 AVI-SPL Inc. All Rights Reserved. */
package com.avispl.symphony.dal.monitoring.zoom.poll;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

import javax.security.auth.login.FailedLoginException;

import com.avispl.symphony.api.dal.cloud.PollResult;
import com.avispl.symphony.api.dal.cloud.PollScope;
import com.avispl.symphony.api.dal.dto.monitor.aggregator.AggregatedDevice;
import com.avispl.symphony.api.dal.error.CommandFailureException;
import com.avispl.symphony.api.dal.error.ResourceNotReachableException;
import com.avispl.symphony.dal.monitoring.zoom.ConnectionSettings;
import com.avispl.symphony.dal.monitoring.zoom.api.ZoomApi;
import com.avispl.symphony.dal.monitoring.zoom.mapping.AggregatorStatisticsMapper;
import com.avispl.symphony.dal.monitoring.zoom.mapping.MappedDevice;
import com.avispl.symphony.dal.monitoring.zoom.mapping.PropertyNameConstants;
import com.avispl.symphony.dal.monitoring.zoom.mapping.RoomData;
import com.avispl.symphony.dal.monitoring.zoom.mapping.RoomMapper;
import com.avispl.symphony.dal.monitoring.zoom.state.CachedResponse;
import com.avispl.symphony.dal.monitoring.zoom.state.InCallOverride;
import com.avispl.symphony.dal.monitoring.zoom.state.MetricsLimit;
import com.avispl.symphony.dal.monitoring.zoom.state.ZoomAccountState;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * ZoomAccountPoller
 * <p>
 * One poll of a Zoom account. Every Zoom response is cached with the time it is due again (its cooldown); a poll requests only what is
 * due and builds the devices from the cache, so the same data and the same request rate come out whichever node runs the poll. A
 * response that fails keeps the cached one and is due again on the next poll. A refused login or an unreachable API stops the poll.
 * <p>
 * A room of the scope is reported once the cache holds every response it needs: the rooms list, the metrics (when on) and each of its
 * enabled groups. Live meeting details are optional. Room devices are reported with their room, when in the scope too.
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

    private final ConnectionSettings settings;
    private final ZoomApi api;
    private final ZoomAccountState state;
    private final RoomMapper mapper;

    public ZoomAccountPoller(ConnectionSettings settings, ZoomApi api, ZoomAccountState state) {
        this.settings = settings;
        this.api = api;
        this.state = state;
        this.mapper = new RoomMapper(settings);
    }

    /**
     * Never throws: what failed is in the result's errors.
     */
    public PollResult poll(PollScope scope) {
        long started = System.currentTimeMillis();
        Map<String, String> errors = new ConcurrentHashMap<>();
        PollResult.Builder result = PollResult.builder();
        MetricsLimit metricsLimit = null;
        Map<String, CachedResponse> accountSettings = Map.of();
        List<AggregatedDevice> devices = new ArrayList<>();
        try {
            state.useCycle(scope.getCycle());
            CachedResponse rooms = refreshRooms(errors);
            CachedResponse metrics = refreshMetrics(errors);
            metricsLimit = state.read(ZoomAccountState.METRICS_LIMIT, MetricsLimit.class);
            accountSettings = refreshAccountSettings(errors);
            if (rooms != null) {
                Map<String, RoomData> scoped = scopedRooms(rooms, metrics, metricsLimit, scope.getDevices());
                refreshRoomGroups(scoped, errors);
                Map<String, Map<String, Long>> observedAt = new HashMap<>();
                Set<String> listed = new HashSet<>();
                rooms.body().forEach(room -> listed.add(room.path("room_id").asText()));
                for (RoomData data : scoped.values()) {
                    report(data, scope.getDevices(), devices, observedAt, listed);
                }
                result.observedAt(observedAt).listed(listed);
            }
        } catch (FailedLoginException e) {
            errors.put(PropertyNameConstants.LOGIN_ERROR_KEY, settings.limitError(e.getMessage()));
        } catch (ResourceNotReachableException e) {
            errors.put(UNREACHABLE_ERROR_KEY, settings.limitError(e.getMessage()));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            errors.put(POLL_ERROR_KEY, "poll interrupted");
        } catch (Exception e) {
            errors.put(POLL_ERROR_KEY, settings.limitError(e.getMessage()));
        }
        Duration duration = Duration.ofMillis(System.currentTimeMillis() - started);
        state.write(ZoomAccountState.ERRORS, new HashMap<>(errors));
        state.write(ZoomAccountState.CYCLE_DURATION, duration.toMillis());
        return result.devices(devices).errors(errors)
                .aggregatorStatistics(Collections.singletonList(AggregatorStatisticsMapper.map(settings, accountSettings, errors, metricsLimit,
                        scope.getCycle(), duration, devices.size())))
                .build();
    }

    /**
     * The rooms list, requested when due: filtered by the location names (matched whole) and the room types.
     */
    private CachedResponse refreshRooms(Map<String, String> errors) throws Exception {
        return refresh(ZoomAccountState.ROOMS, settings.getLong("deviceMetaDataRetrievalTimeout"), () -> RoomsQuery.list(settings, api),
                e -> errors.put(PropertyNameConstants.ROOMS_LIST_RETRIEVAL_ERROR_KEY, settings.limitError(e.getMessage())));
    }

    /**
     * The rooms metrics, requested when due and not blocked by a 429; a 429 keeps the cached metrics without an error.
     */
    private CachedResponse refreshMetrics(Map<String, String> errors) throws Exception {
        if (!settings.isIncludeRoomsMetrics()) {
            return null;
        }
        MetricsLimit limit = state.read(ZoomAccountState.METRICS_LIMIT, MetricsLimit.class);
        if (limit != null && limit.isBlocked(System.currentTimeMillis())) {
            return state.read(ZoomAccountState.METRICS, CachedResponse.class);
        }
        try {
            return refresh(ZoomAccountState.METRICS, settings.getLong("metricsRetrievalTimeout"),
                    () -> api.getAll("metrics/zoomrooms?page_size=" + settings.getLong("roomMetricsPageSize"), "zoom_rooms"), e -> {
                        if (!(e instanceof CommandFailureException failure) || failure.getStatusCode() != 429) {
                            errors.put(PropertyNameConstants.ROOMS_METRICS_RETRIEVAL_ERROR_KEY, settings.limitError(e.getMessage()));
                        }
                    });
        } finally {
            MetricsLimit told = api.metricsLimit();
            if (told != null) {
                state.write(ZoomAccountState.METRICS_LIMIT, told);
            }
        }
    }

    /**
     * The account meeting and alert settings, each requested when due, with the rooms list's cooldown.
     */
    private Map<String, CachedResponse> refreshAccountSettings(Map<String, String> errors) throws Exception {
        if (!settings.getBoolean("displayAccountSettings")) {
            return Map.of();
        }
        Map<String, CachedResponse> responses = new HashMap<>();
        List<String> failures = new ArrayList<>();
        for (String type : List.of("meeting", "alert")) {
            CachedResponse response = refresh(ZoomAccountState.account(type), settings.getLong("deviceMetaDataRetrievalTimeout"),
                    () -> api.get("rooms/account_settings?setting_type=" + type),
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
     * The scope's rooms with their cached responses, by room id, in the rooms list's order.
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
                        .metricsLimit(limit)
                        .override(state.read(ZoomAccountState.override(roomId), InCallOverride.class)));
            }
        }
        return scoped;
    }

    /**
     * Requests the due groups of every scoped room, in parallel; a refused login or an unreachable API stops them all.
     */
    private void refreshRoomGroups(Map<String, RoomData> rooms, Map<String, String> errors) throws Exception {
        List<Callable<Void>> tasks = new ArrayList<>();
        rooms.forEach((roomId, data) -> tasks.add(() -> {
            refreshRoomGroups(roomId, data, errors);
            return null;
        }));
        Parallel.run(settings.getInt("executorServiceThreadCount"), tasks);
    }

    private void refreshRoomGroups(String roomId, RoomData data, Map<String, String> errors) throws Exception {
        List<String> failures = new ArrayList<>();
        String userId = data.room().path("id").asText();
        if (settings.collectsUserDetails()) {
            data.user(refreshGroup(roomId, ZoomAccountState.USER, settings.getLong("roomUserDetailsRetrievalTimeout"), failures,
                    () -> api.get("users/" + userId)));
        }
        if (settings.collectsRoomDevices()) {
            data.devices(refreshGroup(roomId, ZoomAccountState.DEVICES, settings.getLong("roomDevicesRetrievalTimeout"), failures,
                    () -> RoomsQuery.devices(settings, api, roomId)));
        }
        if (settings.collectsRoomSettings()) {
            data.settings(refreshGroup(roomId, ZoomAccountState.SETTINGS, settings.getLong("roomSettingsRetrievalTimeout"), failures, () -> {
                ObjectNode body = JsonNodeFactory.instance.objectNode();
                body.set("meeting", api.get("rooms/" + roomId + "/settings?setting_type=meeting"));
                body.set("alert", api.get("rooms/" + roomId + "/settings?setting_type=alert"));
                return body;
            }));
        }
        if (settings.getBoolean("displayLiveMeetingDetails") && mapper.inMeeting(data) && liveMeetingAllowed(data.metricsLimit())) {
            data.live(refreshGroup(roomId, ZoomAccountState.LIVE, settings.getLong("liveMeetingDetailsRetrievalTimeout"), failures, () -> {
                try {
                    return api.get("metrics/zoomrooms/" + roomId);
                } catch (CommandFailureException e) {
                    if (e.getStatusCode() == 429) {
                        // the daily Dashboard limit: no details this time, not an error, as in the CommProxy adapter
                        return null;
                    }
                    throw e;
                }
            }));
        }
        if (!failures.isEmpty()) {
            errors.put(roomId, String.join("; ", failures));
        }
    }

    private boolean liveMeetingAllowed(MetricsLimit limit) {
        return limit != null && limit.leaves(settings.getLong("liveMeetingDetailsDailyRequestRateThreshold"))
                && !limit.isBlocked(System.currentTimeMillis());
    }

    private CachedResponse refreshGroup(String roomId, String group, long cooldown, List<String> failures, Callable<JsonNode> request)
            throws Exception {
        return refresh(ZoomAccountState.room(roomId, group), cooldown, request,
                e -> failures.add(group + ": " + settings.limitError(e.getMessage())));
    }

    /**
     * The response under {@code key}, requested first when due. A failure keeps the cached one and goes to {@code onFailure}; a refused
     * login, an unreachable API and an interrupt stop the poll.
     */
    private CachedResponse refresh(String key, long cooldown, Callable<? extends JsonNode> request, Consumer<Exception> onFailure)
            throws Exception {
        CachedResponse cached = state.read(key, CachedResponse.class);
        if (cached != null && !cached.isDue(System.currentTimeMillis())) {
            return cached;
        }
        try {
            JsonNode body = request.call();
            long at = System.currentTimeMillis();
            CachedResponse fresh = new CachedResponse(at, at + cooldown, body);
            state.write(key, fresh);
            return fresh;
        } catch (FailedLoginException | ResourceNotReachableException | InterruptedException e) {
            throw e;
        } catch (Exception e) {
            onFailure.accept(e);
            return cached;
        }
    }

    private void report(RoomData data, Set<String> scope, List<AggregatedDevice> devices, Map<String, Map<String, Long>> observedAt,
            Set<String> listed) {
        List<MappedDevice> mapped = mapper.map(data);
        mapped.stream().skip(1).forEach(device -> listed.add(device.device().getDeviceId()));
        if (!mapper.complete(data)) {
            return;
        }
        for (MappedDevice device : mapped) {
            String deviceId = device.device().getDeviceId();
            if (scope.contains(deviceId)) {
                devices.add(device.device());
                observedAt.put(deviceId, device.times());
            }
        }
    }
}
