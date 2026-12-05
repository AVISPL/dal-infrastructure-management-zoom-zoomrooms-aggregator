/* Copyright (c) 2026 AVI-SPL Inc. All Rights Reserved. */
package com.avispl.symphony.dal.monitoring.zoom;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

import com.avispl.symphony.cache.api.repository.MapCacheRepository;

/**
 * InMemoryMapCacheRepository
 * <p>
 * The host's Redis cache for tests: entries and their lifetimes in memory; {@link #expireAll()} and {@link #pass(Duration)} play the
 * passing of time.
 *
 * @author Mykola.Matsishin / Symphony Dev Team<br>
 * Created on 2026-12-04
 * @since 0.1.0
 */
public class InMemoryMapCacheRepository implements MapCacheRepository<String, String> {

    private final Map<String, String> values = new ConcurrentHashMap<>();
    private final Map<String, Duration> lifetimes = new ConcurrentHashMap<>();

    /**
     * The lifetime the last write of {@code key} asked for, {@code null} if none.
     */
    public Duration lifetime(String key) {
        return lifetimes.get(key);
    }

    /**
     * Every key, as the adapter wrote it.
     */
    public Map<String, String> entries() {
        return values;
    }

    /**
     * Drops every entry, as if the account was idle for five cycles.
     */
    public void expireAll() {
        values.clear();
    }

    /**
     * Drops the entries whose lifetime is not longer than {@code elapsed}, as if that much time passed; the due times inside the entries
     * stay where they were.
     */
    public void pass(Duration elapsed) {
        values.keySet().removeIf(key -> lifetimes.containsKey(key) && lifetimes.get(key).compareTo(elapsed) <= 0);
    }

    @Override
    public String get(String key) {
        return values.get(key);
    }

    @Override
    public List<String> get(Collection<String> keys) {
        List<String> found = new ArrayList<>();
        keys.forEach(key -> found.add(values.get(key)));
        return found;
    }

    @Override
    public void put(String key, String value) {
        values.put(key, value);
    }

    @Override
    public void put(String key, String value, Duration lifetime) {
        values.put(key, value);
        lifetimes.put(key, lifetime);
    }

    @Override
    public void putMulti(Map<String, String> entries) {
        values.putAll(entries);
    }

    @Override
    public void putMulti(Map<String, String> entries, Duration lifetime) {
        entries.forEach((key, value) -> put(key, value, lifetime));
    }

    @Override
    public void putMulti(List<String> entries, Function<String, String> key) {
        entries.forEach(value -> values.put(key.apply(value), value));
    }

    @Override
    public void putAfterCommit(String key, String value) {
        values.put(key, value);
    }

    @Override
    public void evict(String key) {
        values.remove(key);
    }

    @Override
    public void evictAfterCommit(String key) {
        values.remove(key);
    }

    @Override
    public String getKey() {
        return "adapter-state-by-key";
    }
}
