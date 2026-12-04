/* Copyright (c) 2026 AVI-SPL Inc. All Rights Reserved. */
package com.avispl.symphony.dal.monitoring.zoom.state;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.time.Duration;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import com.avispl.symphony.dal.monitoring.zoom.InMemoryMapCacheRepository;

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
    void evict_shouldDropTheEntry() {
        ZoomAccountState state = new ZoomAccountState(cache);
        state.write(ZoomAccountState.ROOMS, new CachedResponse(1L, 2L, null));

        state.evict(ZoomAccountState.ROOMS);

        assertNull(state.read(ZoomAccountState.ROOMS, CachedResponse.class));
    }
}
