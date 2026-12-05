/* Copyright (c) 2026 AVI-SPL Inc. All Rights Reserved. */
package com.avispl.symphony.dal.monitoring.zoom;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;

import org.junit.jupiter.api.Test;

/**
 * ConnectionSettingsTest
 *
 * @author Mykola.Matsishin / Symphony Dev Team<br>
 * Created on 2026-12-04
 * @since 0.1.0
 */
class ConnectionSettingsTest {

    @Test
    void getLong_shouldBeRaisedToTheDescribedMinimum_whenTheCooldownIsBelowIt() {
        assertEquals(ConnectionSettings.MIN_COOLDOWN_MS, TestSettings.of("metricsRetrievalTimeout", "1").getLong("metricsRetrievalTimeout"));
    }

    @Test
    void getLong_shouldRefreshTheRoomsListEveryMinuteAndTheMetricsEveryFiveMinutes_byDefault() {
        ConnectionSettings settings = TestSettings.of();

        assertEquals(60_000L, settings.getLong("deviceMetaDataRetrievalTimeout"));
        assertEquals(300_000L, settings.getLong("metricsRetrievalTimeout"));
    }

    @Test
    void collectsRoomDevices_shouldHold_whenTheGroupIsExcludedButRoomDevicesAreReported() {
        ConnectionSettings settings = TestSettings.of("excludePropertyGroups", " RoomDevices , RoomUserDetails", "includeRoomDevices", "true");

        assertFalse(settings.showsRoomDevicesGroup());
        assertTrue(settings.collectsRoomDevices());
        assertFalse(settings.collectsUserDetails());
    }

    @Test
    void collectsRoomSettings_shouldNeedTheFlagAndTheGroup() {
        assertFalse(TestSettings.of().collectsRoomSettings());
        assertTrue(TestSettings.of("displayRoomSettings", "true").collectsRoomSettings());
        assertFalse(TestSettings.of("displayRoomSettings", "true", "excludePropertyGroups", "RoomControlSettings").collectsRoomSettings());
    }

    @Test
    void limitError_shouldCutToMaxErrorLength() {
        String message = UUID.randomUUID().toString();

        assertEquals(message.substring(0, 5) + "...", TestSettings.of("maxErrorLength", "5").limitError(message));
    }
}
