/* Copyright (c) 2026 AVI-SPL Inc. All Rights Reserved. */
package com.avispl.symphony.dal.monitoring.zoom;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Collections;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import com.avispl.symphony.api.dal.cloud.AdapterSettings;
import com.avispl.symphony.api.dal.cloud.ControlResult;
import com.avispl.symphony.api.dal.dto.control.ControllableProperty;

/**
 * ZoomMonitoringAdapterTest
 *
 * @author Mykola.Matsishin / Symphony Dev Team<br>
 * Created on 2026-12-04
 * @since 0.1.0
 */
class ZoomMonitoringAdapterTest {

    private static final AdapterSettings NO_SETTINGS = new AdapterSettings(null);

    @Test
    void open_shouldApplyTheSettings() throws Exception {
        try (ZoomMonitoringAdapter adapter = new ZoomMonitoringAdapter()) {
            adapter.open(new AdapterSettings(Collections.singletonMap("accountId", UUID.randomUUID().toString())),
                    new InMemoryMapCacheRepository());

            assertTrue(adapter.connect().getErrors().get("LoginError").contains("clientId"));
        }
    }

    @Test
    void open_shouldRefuseNamingTheSetting_whenItIsNotANumber() {
        ZoomMonitoringAdapter adapter = new ZoomMonitoringAdapter();
        AdapterSettings settings = new AdapterSettings(Collections.singletonMap("port", "https"));

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> adapter.open(settings, new InMemoryMapCacheRepository()));

        assertTrue(error.getMessage().contains("port"), error.getMessage());
    }

    @Test
    void close_shouldNotThrow_whenNeverOpenedOrCalledTwice() throws Exception {
        ZoomMonitoringAdapter opened = new ZoomMonitoringAdapter();
        opened.open(NO_SETTINGS, new InMemoryMapCacheRepository());

        assertDoesNotThrow(new ZoomMonitoringAdapter()::close);
        opened.close();
        assertDoesNotThrow(opened::close);
    }

    @Test
    void connect_shouldReportMissingCredentials_withoutAskingZoom() throws Exception {
        try (ZoomMonitoringAdapter adapter = new ZoomMonitoringAdapter()) {
            adapter.open(NO_SETTINGS, new InMemoryMapCacheRepository());

            assertTrue(adapter.connect().getErrors().get("LoginError").contains("accountId"));
        }
    }

    @Test
    void control_shouldFail_whenTheSettingIsUnknown() throws Exception {
        try (ZoomMonitoringAdapter adapter = new ZoomMonitoringAdapter()) {
            adapter.open(NO_SETTINGS, new InMemoryMapCacheRepository());

            ControlResult result = adapter.control(new ControllableProperty("RoomControlsMeetingSettings#NoSuchSetting", "1",
                    UUID.randomUUID().toString()));

            assertFalse(result.isApplied());
            assertTrue(result.getError().contains("NoSuchSetting"));
        }
    }

    @Test
    void control_shouldFail_whenZoomRefusesTheLogin() throws Exception {
        try (ZoomMonitoringAdapter adapter = new ZoomMonitoringAdapter()) {
            adapter.open(NO_SETTINGS, new InMemoryMapCacheRepository());

            ControlResult result = adapter.control(new ControllableProperty("AccountMeetingSettings#UpcomingMeetingAlert", "1", null));

            assertFalse(result.isApplied());
            assertTrue(result.getError().contains("accountId"), result.getError());
        }
    }
}
