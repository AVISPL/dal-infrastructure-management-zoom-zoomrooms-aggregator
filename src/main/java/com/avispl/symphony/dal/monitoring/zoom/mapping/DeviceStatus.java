/* Copyright (c) 2023 AVI-SPL Inc. All Rights Reserved. */
package com.avispl.symphony.dal.monitoring.zoom.mapping;

import java.util.Arrays;
import java.util.Objects;

/**
 * DeviceStatus
 * <p>
 * The status of a room or a room device, as Zoom reports it.
 *
 * @author Symphony Dev Team
 * @since 1.2.2
 */
public enum DeviceStatus {
    OFFLINE("Offline"),
    ONLINE("Online"),
    AVAILABLE("Available"),
    IN_MEETING("InMeeting"),
    UNDER_CONSTRUCTION("UnderConstruction");

    private final String value;

    DeviceStatus(String value) {
        this.value = value;
    }

    /**
     * The status of Zoom's value; {@link #OFFLINE} for an unknown one.
     */
    public static DeviceStatus ofString(String value) {
        return Arrays.stream(values()).filter(status -> Objects.equals(value, status.value)).findFirst().orElse(OFFLINE);
    }

    /**
     * Whether Zoom's value means online: anything but offline and under construction.
     */
    public static boolean isOnline(String value) {
        DeviceStatus status = ofString(value);
        return status != OFFLINE && status != UNDER_CONSTRUCTION;
    }

    /**
     * Whether Zoom's value means in a meeting.
     */
    public static boolean isInCall(String value) {
        return ofString(value) == IN_MEETING;
    }
}
