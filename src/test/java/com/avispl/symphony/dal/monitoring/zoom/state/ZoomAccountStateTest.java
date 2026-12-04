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
 * @since 1.2.10
 */
class ZoomAccountStateTest {

    private final InMemoryMapCacheRepository cache = new InMemoryMapCacheRepository();
    private final String accountId = UUID.randomUUID().toString();
    private final String clientId = UUID.randomUUID().toString();

    @Test
    void write_shouldBeReadByAnotherObjectOfTheSameAccount_whenTheyShareTheCache() {
        String value = UUID.randomUUID().toString();

        new ZoomAccountState(cache, accountId, clientId).write(ZoomAccountState.TOKEN, AccessToken.issued(value, 1L, 3600));

        assertEquals(value, new ZoomAccountState(cache, accountId, clientId).read(ZoomAccountState.TOKEN, AccessToken.class).value());
    }

    @Test
    void read_shouldFindNothing_whenAnotherOAuthAppOfTheAccountWroteIt() {
        new ZoomAccountState(cache, accountId, clientId).write(ZoomAccountState.TOKEN, AccessToken.issued("t", 1L, 3600));

        assertNull(new ZoomAccountState(cache, accountId, UUID.randomUUID().toString()).read(ZoomAccountState.TOKEN, AccessToken.class));
    }

    @Test
    void write_shouldLiveFiveCycles_whenThePollToldTheCycle() {
        Duration cycle = Duration.ofSeconds(60 + (UUID.randomUUID().hashCode() & 0xFF));
        ZoomAccountState state = new ZoomAccountState(cache, accountId, clientId);

        state.useCycle(cycle);
        state.write(ZoomAccountState.ERRORS, "x");

        assertEquals(cycle.multipliedBy(5), cache.lifetime("zoom:" + accountId + ":" + clientId + ":" + ZoomAccountState.ERRORS));
        assertEquals(cycle, new ZoomAccountState(cache, accountId, clientId).cycle());
    }

    @Test
    void cycle_shouldBeTheDefault_whenNoPollToldIt() {
        assertEquals(ZoomAccountState.DEFAULT_CYCLE, new ZoomAccountState(cache, accountId, clientId).cycle());
    }

    @Test
    void evict_shouldDropTheEntry() {
        ZoomAccountState state = new ZoomAccountState(cache, accountId, clientId);
        state.write(ZoomAccountState.ROOMS, new CachedResponse(1L, 2L, null));

        state.evict(ZoomAccountState.ROOMS);

        assertNull(state.read(ZoomAccountState.ROOMS, CachedResponse.class));
    }
}
