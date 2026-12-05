/* Copyright (c) 2026 AVI-SPL Inc. All Rights Reserved. */
package com.avispl.symphony.dal.monitoring.zoom;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executor;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import com.avispl.symphony.api.dal.cloud.AdapterResources;
import com.avispl.symphony.api.dal.cloud.AdapterSettings;
import com.avispl.symphony.api.dal.cloud.ControlResult;
import com.avispl.symphony.api.dal.cloud.PollScope;
import com.avispl.symphony.api.dal.dto.control.ControllableProperty;
import com.avispl.symphony.dal.monitoring.zoom.state.AccessToken;
import com.avispl.symphony.dal.monitoring.zoom.state.CachedResponse;
import com.avispl.symphony.dal.monitoring.zoom.state.ZoomAccountState;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;

/**
 * ZoomMonitoringAdapterTest
 *
 * @author Mykola.Matsishin / Symphony Dev Team<br>
 * Created on 2026-12-04
 * @since 0.1.0
 */
class ZoomMonitoringAdapterTest {

    private static final AdapterSettings NO_SETTINGS = new AdapterSettings(ConnectionSettings.descriptors(), null);

    private final TestResources resources = new TestResources();

    @AfterEach
    void tearDown() {
        resources.close();
    }

    @Test
    void open_shouldApplyTheSettings() throws Exception {
        try (ZoomMonitoringAdapter adapter = new ZoomMonitoringAdapter()) {
            adapter.open(new AdapterSettings(ConnectionSettings.descriptors(), Collections.singletonMap("accountId", UUID.randomUUID().toString())),
                    new InMemoryMapCacheRepository(), resources);

            assertTrue(adapter.connect().getErrors().get("LoginError").contains("clientId"));
        }
    }

    @Test
    void open_shouldFailNamingTheClient_whenTheHostLendsNoHttpClient() {
        AdapterResources noClient = new AdapterResources() {
            @Override
            public Executor workPool() {
                return resources.workPool();
            }

            @Override
            public <T> T shared(Class<T> type) {
                return null;
            }
        };

        try (ZoomMonitoringAdapter adapter = new ZoomMonitoringAdapter()) {
            Exception failure = assertThrows(Exception.class, () -> adapter.open(NO_SETTINGS, new InMemoryMapCacheRepository(), noClient));

            assertTrue(failure.getMessage().contains("CloseableHttpClient"), failure.getMessage());
        }
    }

    @Test
    void close_shouldNotThrow_whenNeverOpenedOrCalledTwice() throws Exception {
        ZoomMonitoringAdapter opened = new ZoomMonitoringAdapter();
        opened.open(NO_SETTINGS, new InMemoryMapCacheRepository(), resources);

        assertDoesNotThrow(new ZoomMonitoringAdapter()::close);
        opened.close();
        assertDoesNotThrow(opened::close);
    }

    @Test
    void connect_shouldReportMissingCredentials_withoutAskingZoom() throws Exception {
        try (ZoomMonitoringAdapter adapter = new ZoomMonitoringAdapter()) {
            adapter.open(NO_SETTINGS, new InMemoryMapCacheRepository(), resources);

            assertTrue(adapter.connect().getErrors().get("LoginError").contains("accountId"));
        }
    }

    @Test
    void poll_shouldKeepATokenPastHalfItsLife_whenItIsABatch() throws Exception {
        List<String> paths = new CopyOnWriteArrayList<>();
        HttpServer zoom = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        zoom.createContext("/", exchange -> {
            paths.add(exchange.getRequestURI().getPath());
            byte[] body = "{}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        zoom.start();
        long now = System.currentTimeMillis();
        InMemoryMapCacheRepository cache = new InMemoryMapCacheRepository();
        ZoomAccountState state = new ZoomAccountState(cache);
        state.write(ZoomAccountState.TOKEN, new AccessToken(UUID.randomUUID().toString(), now - 3_000_000, now + 600_000), Duration.ofHours(1));
        state.write(ZoomAccountState.ROOMS, new CachedResponse(now, now + 60_000,
                new ObjectMapper().readTree("[{\"room_id\":\"r1\",\"id\":\"u1\",\"name\":\"Room\"}]")), Duration.ofHours(1));
        String port = String.valueOf(zoom.getAddress().getPort());
        Map<String, String> values = Map.of("accountId", UUID.randomUUID().toString(), "login", UUID.randomUUID().toString(), "password",
                UUID.randomUUID().toString(), "protocol", "http", "host", "127.0.0.1", "port", port, "zoomOAuthHostname", "127.0.0.1:" + port,
                "includeRoomsMetrics", "false");
        try (ZoomMonitoringAdapter adapter = new ZoomMonitoringAdapter()) {
            adapter.open(new AdapterSettings(ConnectionSettings.descriptors(), values), cache, resources);

            adapter.poll(new PollScope(Set.of("r1"), Duration.ofMinutes(1), Duration.ofMinutes(5), now, 0, Instant.ofEpochMilli(now + 60_000), 1,
                    Set.of("r1")));
        } finally {
            zoom.stop(0);
        }

        assertTrue(paths.contains("/v2/users/u1"), paths.toString());
        assertFalse(paths.stream().anyMatch(path -> path.contains("oauth")), "a batch leaves the renewal to the account-level call: " + paths);
    }

    @Test
    void control_shouldFail_whenTheSettingIsUnknown() throws Exception {
        try (ZoomMonitoringAdapter adapter = new ZoomMonitoringAdapter()) {
            adapter.open(NO_SETTINGS, new InMemoryMapCacheRepository(), resources);

            ControlResult result = adapter.control(new ControllableProperty("RoomControlsMeetingSettings#NoSuchSetting", "1",
                    UUID.randomUUID().toString()));

            assertFalse(result.isApplied());
            assertTrue(result.getError().contains("NoSuchSetting"));
        }
    }

    @Test
    void control_shouldFail_whenZoomRefusesTheLogin() throws Exception {
        try (ZoomMonitoringAdapter adapter = new ZoomMonitoringAdapter()) {
            adapter.open(NO_SETTINGS, new InMemoryMapCacheRepository(), resources);

            ControlResult result = adapter.control(new ControllableProperty("AccountMeetingSettings#UpcomingMeetingAlert", "1", null));

            assertFalse(result.isApplied());
            assertTrue(result.getError().contains("accountId"), result.getError());
        }
    }
}
