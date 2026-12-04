/* Copyright (c) 2026 AVI-SPL Inc. All Rights Reserved. */
package com.avispl.symphony.dal.monitoring.zoom.control;

import java.util.Map;

import com.avispl.symphony.api.dal.dto.control.ControllableProperty;
import com.avispl.symphony.dal.monitoring.zoom.api.ZoomApi;
import com.avispl.symphony.dal.monitoring.zoom.mapping.PropertyNameConstants;
import com.avispl.symphony.dal.monitoring.zoom.state.ZoomAccountState;

/**
 * ZoomSettingsController
 * <p>
 * The account and room settings controls: a PATCH of the setting in Zoom, then the cached settings are dropped so the next poll shows the
 * new value. Dropping is the only write to a poll's key that is not the poll's own; it is safe, the poll only requests the settings again.
 *
 * @author Mykola.Matsishin / Symphony Dev Team<br>
 * Created on 2026-12-04
 * @since 0.1.0
 */
public class ZoomSettingsController {

    private final ZoomApi api;
    private final ZoomAccountState state;

    public ZoomSettingsController(ZoomApi api, ZoomAccountState state) {
        this.api = api;
        this.state = state;
    }

    /**
     * Sets one account or room setting.
     *
     * @throws IllegalArgumentException if the property is not a known setting, or a room setting comes without the room's id
     */
    public void control(ControllableProperty property) throws Exception {
        String name = property.getProperty();
        if (name == null || name.isEmpty()) {
            throw new IllegalArgumentException("Controllable property has no name");
        }
        if (name.startsWith(PropertyNameConstants.ACCOUNT_CONTROLS_MEETING_SETTINGS_GROUP)
                || name.startsWith(PropertyNameConstants.ACCOUNT_CONTROLS_ALERT_SETTINGS_GROUP)) {
            ZoomRoomsSetting setting = settingOf(name);
            api.patch("rooms/account_settings?setting_type=" + setting.settingType(), patch(setting, normalize(property.getValue())));
            state.evict(ZoomAccountState.account(setting.settingType()));
            return;
        }
        if (!name.startsWith(PropertyNameConstants.ROOM_CONTROLS_MEETING_SETTINGS_GROUP)
                && !name.startsWith(PropertyNameConstants.ROOM_CONTROLS_ALERT_SETTINGS_GROUP)) {
            throw new IllegalArgumentException("Unsupported control property: " + name);
        }
        String roomId = property.getDeviceId();
        if (roomId == null || roomId.isEmpty()) {
            throw new IllegalArgumentException("Room setting " + name + " needs the room's id");
        }
        ZoomRoomsSetting setting = settingOf(name);
        // BatteryPercentage is a Numeric control, every other setting a Switch
        String value = name.endsWith(ZoomRoomsSetting.BatteryPercentage.name()) ? String.valueOf(property.getValue())
                : normalize(property.getValue());
        api.patch("rooms/" + roomId + "/settings?setting_type=" + setting.settingType(), patch(setting, value));
        state.evict(ZoomAccountState.room(roomId, ZoomAccountState.SETTINGS));
    }

    private static ZoomRoomsSetting settingOf(String property) {
        try {
            return ZoomRoomsSetting.valueOf(property.substring(property.indexOf('#') + 1));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Unsupported control property: " + property, e);
        }
    }

    /**
     * {"parentNode": {"settingName": value}}
     */
    private static Map<String, Map<String, String>> patch(ZoomRoomsSetting setting, String value) {
        return Map.of(setting.parentNode(), Map.of(setting.settingName(), value));
    }

    /**
     * A Switch value as Zoom wants it: "0" is false, anything else true.
     */
    private static String normalize(Object value) {
        return "0".equals(String.valueOf(value)) ? "false" : "true";
    }
}
