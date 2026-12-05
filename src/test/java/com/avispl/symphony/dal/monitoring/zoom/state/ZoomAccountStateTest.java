/* Copyright (c) 2026 AVI-SPL Inc. All Rights Reserved. */
package com.avispl.symphony.dal.monitoring.zoom.state;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.time.Duration;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import com.avispl.symphony.cache.api.repository.MapCacheRepository;
import com.avispl.symphony.dal.monitoring.zoom.InMemoryMapCacheRepository;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;

/**
 * ZoomAccountStateTest
 *
 * @author Mykola.Matsishin / Symphony Dev Team<br>
 * Created on 2026-12-04
 * @since 0.1.0
 */
class ZoomAccountStateTest {

    private final InMemoryMapCacheRepository cache = new InMemoryMapCacheRepository();

    @Test
    void write_shouldBeReadByAnotherObject_whenTheyShareTheCache() {
        String value = UUID.randomUUID().toString();

        new ZoomAccountState(cache).write(ZoomAccountState.TOKEN, AccessToken.issued(value, 1L, 3600));

        assertEquals(value, new ZoomAccountState(cache).read(ZoomAccountState.TOKEN, AccessToken.class).value());
    }

    @Test
    void write_shouldLiveFiveCycles_whenThePollToldTheCycle() {
        Duration cycle = Duration.ofSeconds(60 + (UUID.randomUUID().hashCode() & 0xFF));
        ZoomAccountState state = new ZoomAccountState(cache);

        state.useCycle(cycle);
        state.write(ZoomAccountState.ERRORS, "x");

        assertEquals(cycle.multipliedBy(5), cache.lifetime(ZoomAccountState.ERRORS));
        assertEquals(cycle, new ZoomAccountState(cache).cycle());
    }

    @Test
    void cycle_shouldBeTheDefault_whenNoPollToldIt() {
        assertEquals(ZoomAccountState.DEFAULT_CYCLE, new ZoomAccountState(cache).cycle());
    }

    @Test
    void readAll_shouldReturnTheValuesFound_byKey() {
        ZoomAccountState state = new ZoomAccountState(cache);
        CachedResponse first = new CachedResponse(1L, 2L, JsonNodeFactory.instance.textNode(UUID.randomUUID().toString()));
        CachedResponse third = new CachedResponse(3L, 4L, JsonNodeFactory.instance.textNode(UUID.randomUUID().toString()));
        state.write("a", first);
        state.write("c", third);

        Map<String, CachedResponse> found = state.readAll(List.of("a", "b", "c"), CachedResponse.class);

        assertEquals(Map.of("a", first, "c", third), found);
    }

    @Test
    void readAll_shouldReadNothing_whenNoKeyIsAsked() {
        MapCacheRepository<String, String> refusingBulkReads = new InMemoryMapCacheRepository() {
            @Override
            public List<String> get(Collection<String> keys) {
                throw new IllegalStateException("a bulk read of no keys");
            }
        };

        assertEquals(Map.of(), new ZoomAccountState(refusingBulkReads).readAll(List.of(), CachedResponse.class));
    }

    @Test
    void evict_shouldDropTheEntry() {
        ZoomAccountState state = new ZoomAccountState(cache);
        state.write(ZoomAccountState.ROOMS, new CachedResponse(1L, 2L, null));

        state.evict(ZoomAccountState.ROOMS);

        assertNull(state.read(ZoomAccountState.ROOMS, CachedResponse.class));
    }
}
