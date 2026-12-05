/* Copyright (c) 2026 AVI-SPL Inc. All Rights Reserved. */
package com.avispl.symphony.dal.monitoring.zoom.connect;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;

import javax.security.auth.login.FailedLoginException;

import com.avispl.symphony.api.dal.cloud.AdapterStatus;
import com.avispl.symphony.api.dal.cloud.ConnectResult;
import com.avispl.symphony.api.dal.dto.monitor.aggregator.AggregatedDevice;
import com.avispl.symphony.api.dal.error.ResourceNotReachableException;
import com.avispl.symphony.dal.monitoring.zoom.ConnectionSettings;
import com.avispl.symphony.dal.monitoring.zoom.api.ApiUsage;
import com.avispl.symphony.dal.monitoring.zoom.api.RateLimitedException;
import com.avispl.symphony.dal.monitoring.zoom.api.ZoomApi;
import com.avispl.symphony.dal.monitoring.zoom.mapping.PropertyNameConstants;
import com.avispl.symphony.dal.monitoring.zoom.mapping.RoomDeviceMapper;
import com.avispl.symphony.dal.monitoring.zoom.mapping.ZoomMapping;
import com.avispl.symphony.dal.monitoring.zoom.poll.Feeder;
import com.avispl.symphony.dal.monitoring.zoom.poll.RateLimiter;
import com.avispl.symphony.dal.monitoring.zoom.poll.RoomsQuery;
import com.avispl.symphony.dal.monitoring.zoom.poll.ZoomAccountPoller;
import com.avispl.symphony.dal.monitoring.zoom.state.BudgetBook;
import com.avispl.symphony.dal.monitoring.zoom.state.ZoomAccountState;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;

/**
 * ZoomAccountConnector
 * <p>
 * What the adapter's settings tile asks: {@link #connect()} lists the account's rooms (and their devices, when room devices are on)
 * straight from Zoom, identity and online only, paced by a {@link Feeder}; {@link #status()} tells the adapter's health from the last poll,
 * without asking Zoom.
 *
 * @author Mykola.Matsishin / Symphony Dev Team<br>
 * Created on 2026-12-04
 * @since 0.1.0
 */
public class ZoomAccountConnector {

    /** Errors that mean nothing is monitored. */
    private static final Set<String> FAILING_KEYS = Set.of(PropertyNameConstants.LOGIN_ERROR_KEY, ZoomAccountPoller.UNREACHABLE_ERROR_KEY,
            ZoomAccountPoller.POLL_ERROR_KEY, PropertyNameConstants.ROOMS_LIST_RETRIEVAL_ERROR_KEY);

    /** A room's devices: one request; a second page goes uncharged, as in a poll. */
    private static final Map<ApiUsage.Category, Integer> ROOM_DEVICES_COST = Map.of(ApiUsage.Category.MEDIUM, 1);

    private final ConnectionSettings settings;
    private final ZoomApi api;
    private final ZoomAccountState state;
    private final Executor workPool;
    /** The pace of this call's requests; replaced only by tests before a call. */
    RateLimiter limiter = new RateLimiter();

    /**
     * @param workPool the host's work pool, where the per-room requests run
     */
    public ZoomAccountConnector(ConnectionSettings settings, ZoomApi api, ZoomAccountState state, Executor workPool) {
        this.settings = settings;
        this.api = api;
        this.state = state;
        this.workPool = workPool;
    }

    /**
     * Never throws: a refused login, an unreachable API or a failed room are in the result's errors.
     */
    public ConnectResult connect() {
        String missing = settings.missingCredentials();
        if (missing != null) {
            return new ConnectResult(null, Collections.singletonMap(PropertyNameConstants.LOGIN_ERROR_KEY, missing));
        }
        Map<String, String> errors = new ConcurrentHashMap<>();
        List<AggregatedDevice> devices = new ArrayList<>();
        Feeder feeder = new Feeder(workPool, limiter, api);
        try {
            ArrayNode rooms = RoomsQuery.list(settings, feeder);
            if (!rooms.isEmpty()) {
                devices.addAll(ZoomMapping.processor().extractDevices(JsonNodeFactory.instance.objectNode().set("rooms", rooms)));
            }
            if (settings.isIncludeRoomDevices()) {
                devices.addAll(roomDevices(feeder, rooms, errors));
            }
        } catch (FailedLoginException e) {
            errors.put(PropertyNameConstants.LOGIN_ERROR_KEY, settings.limitError(e.getMessage()));
        } catch (ResourceNotReachableException e) {
            errors.put(ZoomAccountPoller.UNREACHABLE_ERROR_KEY, settings.limitError(e.getMessage()));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            errors.put(ZoomAccountPoller.POLL_ERROR_KEY, "connect interrupted");
        } catch (Exception e) {
            errors.put(PropertyNameConstants.ROOMS_LIST_RETRIEVAL_ERROR_KEY, settings.limitError(e.getMessage()));
        }
        return new ConnectResult(devices, errors);
    }

    /**
     * The adapter's health as the last poll left it: FAILING when nothing is monitored, DEGRADED with any other error or while the
     * Dashboard's daily budget is blocked, else OK.
     */
    public AdapterStatus status() {
        Map<String, String> errors = state.readMap(ZoomAccountState.ERRORS);
        if (errors == null) {
            errors = Collections.emptyMap();
        }
        long blockedUntil = BudgetBook.read(state).bucket(BudgetBook.Bucket.DASHBOARD_DAY).blockedUntil();
        Instant rateLimitedUntil = blockedUntil > System.currentTimeMillis() ? Instant.ofEpochMilli(blockedUntil) : null;
        Long duration = state.read(ZoomAccountState.CYCLE_DURATION, Long.class);
        AdapterStatus.State health;
        if (errors.keySet().stream().anyMatch(FAILING_KEYS::contains)) {
            health = AdapterStatus.State.FAILING;
        } else if (!errors.isEmpty() || rateLimitedUntil != null) {
            health = AdapterStatus.State.DEGRADED;
        } else {
            health = AdapterStatus.State.OK;
        }
        return new AdapterStatus(health, errors, rateLimitedUntil, duration == null ? null : Duration.ofMillis(duration));
    }

    /**
     * Every room's devices, one request per room on the work pool; a failed room adds an error keyed by its id.
     */
    private List<AggregatedDevice> roomDevices(Feeder feeder, ArrayNode rooms, Map<String, String> errors) throws Exception {
        List<String> roomIds = new ArrayList<>();
        List<Feeder.Task<List<AggregatedDevice>>> tasks = new ArrayList<>();
        for (JsonNode room : rooms) {
            String roomId = room.path("room_id").asText();
            roomIds.add(roomId);
            tasks.add(Feeder.task(ROOM_DEVICES_COST, () -> {
                feeder.checkNotCancelled();
                List<AggregatedDevice> devices = new ArrayList<>();
                try {
                    for (JsonNode node : RoomsQuery.devices(settings, api, roomId)) {
                        AggregatedDevice device = RoomDeviceMapper.map(roomId, node);
                        if (device != null) {
                            devices.add(device);
                        }
                    }
                } catch (FailedLoginException | ResourceNotReachableException | InterruptedException | RateLimitedException e) {
                    throw e;
                } catch (Exception e) {
                    errors.put(roomId, settings.limitError(e.getMessage()));
                }
                return devices;
            }));
        }
        List<List<AggregatedDevice>> results = feeder.run(tasks);
        List<AggregatedDevice> devices = new ArrayList<>();
        for (int i = 0; i < results.size(); i++) {
            if (results.get(i) == null) {
                // a 429 ended the room's task; unlike a poll, connect has no cached devices to fall back on
                errors.put(roomIds.get(i), settings.limitError("Zoom rate limit: the room's devices were not listed"));
            } else {
                devices.addAll(results.get(i));
            }
        }
        return devices;
    }
}
