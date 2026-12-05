/* Copyright (c) 2026 AVI-SPL Inc. All Rights Reserved. */
package com.avispl.symphony.dal.monitoring.zoom.state;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import com.avispl.symphony.cache.api.repository.MapCacheRepository;
import com.fasterxml.jackson.databind.JavaType;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * ZoomAccountState
 * <p>
 * Everything the adapter keeps between calls for one Zoom account, in the connection's account cache: values as JSON, an entry living
 * five cycles unless written with a lifetime of its own. One writer per key: {@code receive} writes {@link #override(String)} and
 * {@link #joined(String)} keys, a batch call its {@link #usage(long, int)} key and the {@link #room(String, String)} and
 * {@link #reported(String)} keys of its rooms, the account-level call the rest.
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
    public static final String BUDGET = "budget";
    public static final String ERRORS = "errors";
    public static final String CYCLE_DURATION = "cycle-duration";
    /** What the account-level call last reported of each room: {@link ReportedRooms}. */
    public static final String REPORTED = "reported";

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
     * Key of what batch {@code batch} of tick {@code epoch} spent.
     */
    public static String usage(long epoch, int batch) {
        return "usage:" + epoch + ":" + batch;
    }

    /**
     * Key of the hash of a room's groups and webhook inCall at the last report of the batch that holds it.
     */
    public static String reported(String roomId) {
        return "reported:" + roomId;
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
     * Sets the account's cycle for this object's writes only: a batch call leaves the stored one to the account-level call.
     */
    public void assumeCycle(Duration cycle) {
        this.cycle = cycle;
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

    /**
     * The values under {@code keys} that exist, by key, in one read of the cache.
     */
    public <T> Map<String, T> readAll(List<String> keys, Class<T> type) {
        Map<String, T> found = new HashMap<>();
        if (keys.isEmpty()) {
            return found;
        }
        List<String> values = cache.get(keys);
        for (int i = 0; i < keys.size(); i++) {
            if (values.get(i) != null) {
                found.put(keys.get(i), parse(keys.get(i), values.get(i), JSON.constructType(type)));
            }
        }
        return found;
    }

    private <T> T read(String key, JavaType type) {
        String json = cache.get(key);
        return json == null ? null : parse(key, json, type);
    }

    private static <T> T parse(String key, String json, JavaType type) {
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
        write(key, value, cycle().multipliedBy(LIFETIME_CYCLES));
    }

    public void write(String key, Object value, Duration lifetime) {
        try {
            cache.put(key, JSON.writeValueAsString(value), lifetime);
        } catch (IOException e) {
            throw new UncheckedIOException("Account cache entry " + key + " cannot be written", e);
        }
    }

    /**
     * Lifetime of a response due again {@code dueInMillis} after it came: two cycles past its due time, so it is still there when due,
     * and never less than five cycles.
     */
    public Duration responseLifetime(long dueInMillis) {
        Duration lifetime = Duration.ofMillis(dueInMillis).plus(cycle().multipliedBy(2));
        Duration shortest = cycle().multipliedBy(LIFETIME_CYCLES);
        return lifetime.compareTo(shortest) > 0 ? lifetime : shortest;
    }

    /**
     * Drops the entry under {@code key}, so the next poll requests it again.
     */
    public void evict(String key) {
        cache.evict(key);
    }
}
