/* Copyright (c) 2026 AVI-SPL Inc. All Rights Reserved. */
package com.avispl.symphony.dal.monitoring.zoom.control;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.avispl.symphony.api.dal.dto.control.ControllableProperty;
import com.avispl.symphony.dal.monitoring.zoom.FakeZoomApi;
import com.avispl.symphony.dal.monitoring.zoom.InMemoryMapCacheRepository;
import com.avispl.symphony.dal.monitoring.zoom.state.CachedResponse;
import com.avispl.symphony.dal.monitoring.zoom.state.ZoomAccountState;

/**
 * ZoomSettingsControllerTest
 *
 * @author Mykola.Matsishin / Symphony Dev Team<br>
 * Created on 2026-12-04
 * @since 1.2.10
 */
class ZoomSettingsControllerTest {

    private final FakeZoomApi zoom = new FakeZoomApi();
    private final String roomId = UUID.randomUUID().toString();
    private ZoomAccountState state;

    @BeforeEach
    void setUp() {
        state = new ZoomAccountState(new InMemoryMapCacheRepository(), UUID.randomUUID().toString(), UUID.randomUUID().toString());
        state.write(ZoomAccountState.room(roomId, "settings"), new CachedResponse(1L, Long.MAX_VALUE, null));
        state.write(ZoomAccountState.account("meeting"), new CachedResponse(1L, Long.MAX_VALUE, null));
    }

    @Test
    void control_shouldPatchTheRoomSettingAndDropItsCache() throws Exception {
        new ZoomSettingsController(zoom, state).control(new ControllableProperty("RoomControlsMeetingSettings#UpcomingMeetingAlert", "0", roomId));

        assertEquals("PATCH rooms/" + roomId + "/settings?setting_type=meeting", zoom.requests().get(0));
        assertNull(state.read(ZoomAccountState.room(roomId, "settings"), CachedResponse.class));
        assertNotNull(state.read(ZoomAccountState.account("meeting"), CachedResponse.class));
    }

    @Test
    void control_shouldPatchTheAccountSettingAndDropItsCache_withoutADevice() throws Exception {
        new ZoomSettingsController(zoom, state).control(new ControllableProperty("AccountMeetingSettings#UpcomingMeetingAlert", "1", null));

        assertTrue(zoom.requests().get(0).startsWith("PATCH rooms/account_settings?setting_type=meeting"));
        assertNull(state.read(ZoomAccountState.account("meeting"), CachedResponse.class));
    }

    @Test
    void control_shouldRefuse_whenTheSettingIsUnknown() {
        ZoomSettingsController controller = new ZoomSettingsController(zoom, state);
        ControllableProperty unknown = new ControllableProperty("RoomControlsMeetingSettings#NoSuchSetting", "1", roomId);

        assertThrows(IllegalArgumentException.class, () -> controller.control(unknown));
        assertTrue(zoom.requests().isEmpty());
    }

    @Test
    void control_shouldRefuse_whenThePropertyIsNoSetting() {
        ZoomSettingsController controller = new ZoomSettingsController(zoom, state);
        ControllableProperty other = new ControllableProperty(UUID.randomUUID().toString(), "1", roomId);

        assertThrows(IllegalArgumentException.class, () -> controller.control(other));
        assertTrue(zoom.requests().isEmpty());
    }

    @Test
    void control_shouldRefuse_whenARoomSettingHasNoRoom() {
        ZoomSettingsController controller = new ZoomSettingsController(zoom, state);
        ControllableProperty noRoom = new ControllableProperty("RoomControlsMeetingSettings#UpcomingMeetingAlert", "1", null);

        assertThrows(IllegalArgumentException.class, () -> controller.control(noRoom));
        assertTrue(zoom.requests().isEmpty());
    }
}
