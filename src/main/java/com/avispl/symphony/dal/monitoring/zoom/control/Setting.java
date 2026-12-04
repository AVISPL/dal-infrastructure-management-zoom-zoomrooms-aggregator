/* Copyright (c) 2021 AVI-SPL Inc. All Rights Reserved. */
package com.avispl.symphony.dal.monitoring.zoom.control;

/**
 * Setting
 * <p>
 * A {@link ZoomRoomsSetting} split into the parts of Zoom's settings API: {@code settingType:parentNode:settingName}, e.g.
 * {@code meeting:zoom_rooms:upcoming_meeting_alert}.
 *
 * @param settingType the {@code setting_type} query parameter
 * @param parentNode the object of the PATCH body that holds the setting
 * @param settingName the setting's field
 * @author Maksym.Rossiytsev
 * @since 1.0.0
 */
public record Setting(String settingType, String parentNode, String settingName) {

    /**
     * The setting of a {@code settingType:parentNode:settingName} string; {@code null} with fewer than three parts.
     */
    public static Setting fromString(String settingString) {
        String[] values = settingString.split(":");
        return values.length < 3 ? null : new Setting(values[0], values[1], values[2]);
    }
}
