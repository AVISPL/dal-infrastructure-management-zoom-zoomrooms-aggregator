/* Copyright (c) 2026 AVI-SPL Inc. All Rights Reserved. */
package com.avispl.symphony.dal.monitoring.zoom.state;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

import com.avispl.symphony.cache.api.repository.MapCacheRepository;
import com.fasterxml.jackson.databind.JavaType;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * ZoomAccountState
 * <p>
 * Everything the adapter keeps between calls for one Zoom account, in the connection's account cache: values as JSON, every entry
 * living five cycles. One writer per key: {@code receive} writes {@link #override(String)} and {@link #joined(String)} keys, the poll
 * writes the rest.
 *
 * @author Mykola.Matsishin / Symphony Dev Team<br>
 * Created on 2026-12-04
 * @since 0.1.0
 */
public class ZoomAccountState {

    /** Cycles an entry outlives its last write. */
    static final int LIFETIME_CYCLES = 5;

    /** Cycle assumed until the first poll tells the real one. */
    static final Duration DEFAULT_CYCLE = Duration.ofMinutes(5);

    public static final String CYCLE = "cycle";
    public static final String TOKEN = "token";
    public static final String ROOMS = "rooms";
    public static final String METRICS = "metrics";
    public static final String METRICS_LIMIT = "metrics-limit";
    public static final String ERRORS = "errors";
    public static final String CYCLE_DURATION = "cycle-duration";

    /** The groups of {@link #room(String, String)}: the responses kept per room. */
    public static final String USER = "user";
    public static final String DEVICES = "devices";
    public static final String SETTINGS = "settings";
    public static final String LIVE = "live";

    private static final ObjectMapper JSON = new ObjectMapper();

    private final MapCacheRepository<String, String> cache;
    private Duration cycle;

    /**
     * @param cache the connection's account cache; the host keeps it apart from every other connection's
     */
    public ZoomAccountState(MapCacheRepository<String, String> cache) {
        this.cache = Objects.requireNonNull(cache, "cache");
    }

    /**
     * Key of an account settings response.
     */
    public static String account(String settingType) {
        return "account:" + settingType;
    }

    /**
     * Key of a room's property group response.
     */
    public static String room(String roomId, String group) {
        return "room:" + roomId + ":" + group;
    }

    /**
     * Key of a room's webhook inCall.
     */
    public static String override(String roomId) {
        return "override:" + roomId;
    }

    /**
     * Key of the meeting a room joined as a participant.
     */
    public static String joined(String roomId) {
        return "joined:" + roomId;
    }

    /**
     * The account's cycle: what the last poll was told, or {@link #DEFAULT_CYCLE}.
     */
    public Duration cycle() {
        if (cycle == null) {
            Long millis = read(CYCLE, Long.class);
            cycle = millis == null || millis <= 0 ? DEFAULT_CYCLE : Duration.ofMillis(millis);
        }
        return cycle;
    }

    /**
     * Sets the account's cycle for this object's writes and for later calls on any node.
     */
    public void useCycle(Duration cycle) {
        this.cycle = cycle;
        write(CYCLE, cycle.toMillis());
    }

    /**
     * The value under {@code key}, {@code null} when there is none (never written, or expired).
     */
    public <T> T read(String key, Class<T> type) {
        return read(key, JSON.constructType(type));
    }

    /**
     * The string map under {@code key}, {@code null} when there is none.
     */
    public Map<String, String> readMap(String key) {
        return read(key, JSON.getTypeFactory().constructMapType(HashMap.class, String.class, String.class));
    }

    private <T> T read(String key, JavaType type) {
        String json = cache.get(key);
        if (json == null) {
            return null;
        }
        try {
            return JSON.readValue(json, type);
        } catch (IOException e) {
            throw new UncheckedIOException("Unreadable account cache entry " + key, e);
        }
    }

    /**
     * Writes {@code value} as JSON; it lives five cycles.
     */
    public void write(String key, Object value) {
        try {
            cache.put(key, JSON.writeValueAsString(value), cycle().multipliedBy(LIFETIME_CYCLES));
        } catch (IOException e) {
            throw new UncheckedIOException("Account cache entry " + key + " cannot be written", e);
        }
    }

    /**
     * Drops the entry under {@code key}, so the next poll requests it again.
     */
    public void evict(String key) {
        cache.evict(key);
    }
}
