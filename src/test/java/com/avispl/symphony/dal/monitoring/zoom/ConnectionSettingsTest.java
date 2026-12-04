/* Copyright (c) 2026 AVI-SPL Inc. All Rights Reserved. */
package com.avispl.symphony.dal.monitoring.zoom;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import com.avispl.symphony.api.dal.cloud.SettingDescriptor;

/**
 * ConnectionSettingsTest
 *
 * @author Mykola.Matsishin / Symphony Dev Team<br>
 * Created on 2026-12-04
 * @since 0.1.0
 */
class ConnectionSettingsTest {

    @Test
    void getMetricsRetrievalTimeout_shouldBeTheDescribedDefault_whenTheHostPassesNothing() {
        SettingDescriptor described = ConnectionSettings.descriptors().stream()
                .filter(setting -> "metricsRetrievalTimeout".equals(setting.getName())).findFirst().orElseThrow();

        assertEquals(Long.parseLong(described.getDefaultValue()), TestSettings.of().getMetricsRetrievalTimeout());
    }

    @Test
    void getMetricsRetrievalTimeout_shouldBeRaisedToTheDescribedMinimum_whenTheValueIsBelowIt() {
        ConnectionSettings settings = TestSettings.of("metricsRetrievalTimeout", "1");

        assertEquals(ConnectionSettings.MIN_COOLDOWN_MS, settings.getMetricsRetrievalTimeout());
    }

    @Test
    void new_shouldRefuseNamingTheSetting_whenAFlagIsNotABoolean() {
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class, () -> TestSettings.of("includeRoomDevices", "yes"));

        assertTrue(error.getMessage().contains("includeRoomDevices"), error.getMessage());
    }

    @Test
    void getters_shouldAllReadADescribedSetting_whenTheHostPassesNothing() throws Exception {
        ConnectionSettings settings = TestSettings.of();

        for (Method getter : ConnectionSettings.class.getDeclaredMethods()) {
            if (Modifier.isPublic(getter.getModifiers()) && !Modifier.isStatic(getter.getModifiers()) && getter.getParameterCount() == 0) {
                // a getter that names a setting nobody described fails here
                getter.invoke(settings);
            }
        }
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
