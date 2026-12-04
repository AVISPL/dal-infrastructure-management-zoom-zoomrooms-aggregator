/* Copyright (c) 2026 AVI-SPL Inc. All Rights Reserved. */
package com.avispl.symphony.dal.monitoring.zoom;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.Collections;
import java.util.Date;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import com.avispl.symphony.api.dal.cloud.AdapterSettings;
import com.avispl.symphony.api.dal.cloud.AdapterStatus;
import com.avispl.symphony.api.dal.cloud.ControlResult;
import com.avispl.symphony.api.dal.cloud.PollScope;
import com.avispl.symphony.api.dal.cloud.WebhookRequest;
import com.avispl.symphony.api.dal.dto.control.ControllableProperty;

/**
 * ZoomMonitoringAdapterTest
 *
 * @author Mykola.Matsishin / Symphony Dev Team<br>
 * Created on 2026-12-04
 * @since 1.2.10
 */
class ZoomMonitoringAdapterTest {

    private static final AdapterSettings NO_SETTINGS = new AdapterSettings(null);

    @Test
    void operations_shouldFailWithNoAccountCache_whenNotOpened() {
        ZoomMonitoringAdapter adapter = new ZoomMonitoringAdapter();

        assertNoAccountCache(adapter);
    }

    @Test
    void open_shouldApplyTheSettings() throws Exception {
        try (ZoomMonitoringAdapter adapter = new ZoomMonitoringAdapter()) {
            adapter.open(new AdapterSettings(Collections.singletonMap("accountId", UUID.randomUUID().toString())),
                    new InMemoryMapCacheRepository());

            assertTrue(adapter.connect().getErrors().get("LoginError").contains("clientId"));
        }
    }

    @Test
    void open_shouldRefuseAndStayClosed_whenASettingIsNotANumber() {
        ZoomMonitoringAdapter adapter = new ZoomMonitoringAdapter();
        AdapterSettings settings = new AdapterSettings(Collections.singletonMap("port", "https"));

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> adapter.open(settings, new InMemoryMapCacheRepository()));

        assertTrue(error.getMessage().contains("port"), error.getMessage());
        assertNoAccountCache(adapter);
    }

    @Test
    void open_shouldRefuse_whenTheCacheIsNull() {
        ZoomMonitoringAdapter adapter = new ZoomMonitoringAdapter();

        assertThrows(IllegalArgumentException.class, () -> adapter.open(NO_SETTINGS, null));

        assertNoAccountCache(adapter);
    }

    @Test
    void close_shouldEndTheOperations_whenCalledTwice() throws Exception {
        ZoomMonitoringAdapter adapter = new ZoomMonitoringAdapter();
        adapter.open(NO_SETTINGS, new InMemoryMapCacheRepository());

        adapter.close();
        adapter.close();

        assertNoAccountCache(adapter);
    }

    @Test
    void close_shouldDoNothing_whenNeverOpened() {
        ZoomMonitoringAdapter adapter = new ZoomMonitoringAdapter();

        adapter.close();

        assertNoAccountCache(adapter);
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

    private static void assertNoAccountCache(ZoomMonitoringAdapter adapter) {
        assertTrue(adapter.poll(new PollScope(Collections.singleton("r"), Duration.ofMinutes(1))).getErrors()
                .containsKey(ZoomMonitoringAdapter.NO_CACHE_ERROR_KEY));
        assertEquals(503, adapter.receive(new WebhookRequest(null, "{}", new Date())).getStatus());
        assertTrue(adapter.connect().getErrors().containsKey(ZoomMonitoringAdapter.NO_CACHE_ERROR_KEY));
        assertEquals(AdapterStatus.State.FAILING, adapter.status().getState());
        assertFalse(adapter.control(new ControllableProperty("AccountMeetingSettings#UpcomingMeetingAlert", "1", null)).isApplied());
    }
}
