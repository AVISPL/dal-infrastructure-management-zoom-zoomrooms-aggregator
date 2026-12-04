/* Copyright (c) 2021 AVI-SPL Inc. All Rights Reserved. */
package com.avispl.symphony.dal.monitoring.zoom.mapping;

import java.util.HashMap;
import java.util.Map;

/**
 * RoomStatusProcessor
 * <p>
 * Turns the issues Zoom lists for a room into one status per component.
 *
 * @author Maksym.Rossiytsev
 * @since 1.0.0
 */
public final class RoomStatusProcessor {

    private static final String ZOOM_ROOM = "ZoomRoom";

    private static final Map<String, String> DEFAULTS = Map.ofEntries(
            Map.entry("RoomController", "CONNECTED"),
            Map.entry("SelectedCamera", "CONNECTED"),
            Map.entry("SelectedMicrophone", "CONNECTED"),
            Map.entry("SelectedSpeaker", "CONNECTED"),
            Map.entry(ZOOM_ROOM, "ONLINE"),
            Map.entry("CPU", "OK"),
            Map.entry("Bandwidth", "OK"),
            Map.entry("ZoomRoomsComputerBatteryLevel", "OK"),
            Map.entry("ZoomRoomsComputerBatteryStatus", "OK"),
            Map.entry("ZoomRoomsComputerConnection", "OK"),
            Map.entry("ControllerBatteryLevel", "OK"),
            Map.entry("ControllerBatteryStatus", "OK"),
            Map.entry("ControllerConnection", "OK"),
            Map.entry("SchedulingDisplayBatteryLevel", "OK"),
            Map.entry("SchedulingDisplayBatteryStatus", "OK"),
            Map.entry("SchedulingDisplayConnection", "OK"));

    /** Issue, lower case, to component:status. */
    private static final Map<String, String> KNOWN_ISSUES = Map.ofEntries(
            Map.entry("room controller disconnected", "RoomController:DISCONNECTED"),
            Map.entry("room controller connected", "RoomController:CONNECTED"),
            Map.entry("selected camera has disconnected", "SelectedCamera:DISCONNECTED"),
            Map.entry("selected camera is reconnected", "SelectedCamera:CONNECTED"),
            Map.entry("selected microphone has disconnected", "SelectedMicrophone:DISCONNECTED"),
            Map.entry("selected microphone is reconnected", "SelectedMicrophone:CONNECTED"),
            Map.entry("selected speaker has disconnected", "SelectedSpeaker:DISCONNECTED"),
            Map.entry("selected speaker is reconnected", "SelectedSpeaker:CONNECTED"),
            Map.entry("zoom room is offline", "ZoomRoom:OFFLINE"),
            Map.entry("zoom room is online", "ZoomRoom:ONLINE"),
            Map.entry("high cpu usage is detected", "CPU:HIGH"),
            Map.entry("low bandwidth network is detected", "Bandwidth:LOW"),
            Map.entry("zoom rooms computer battery is low", "ZoomRoomsComputerBatteryLevel:LOW"),
            Map.entry("controller battery is low", "ControllerBatteryLevel:LOW"),
            Map.entry("scheduling display battery is low", "SchedulingDisplayBatteryLevel:LOW"),
            Map.entry("zoom rooms computer battery is normal", "ZoomRoomsComputerBatteryLevel:OK"),
            Map.entry("controller battery is normal", "ControllerBatteryLevel:OK"),
            Map.entry("scheduling display battery is normal", "SchedulingDisplayBatteryLevel:OK"),
            Map.entry("zoom rooms computer disconnected", "ZoomRoomsComputerConnection:DISCONNECTED"),
            Map.entry("controller disconnected", "ControllerConnection:DISCONNECTED"),
            Map.entry("scheduling display disconnected", "SchedulingDisplayConnection:DISCONNECTED"),
            Map.entry("zoom rooms computer is not charging", "ZoomRoomsComputerBatteryStatus:NOT_CHARGING"),
            Map.entry("controller is not charging", "ControllerBatteryStatus:NOT_CHARGING"),
            Map.entry("scheduling display is not charging", "SchedulingDisplayBatteryStatus:NOT_CHARGING"));

    private RoomStatusProcessor() {
    }

    /**
     * Every component's status: the defaults, overridden by the known issues. When the room is offline every other component is N/A.
     *
     * @param issuesLine Zoom's {@code issues}: a comma-separated list, possibly in JSON array brackets and quotes
     */
    public static Map<String, String> processIssuesList(String issuesLine) {
        Map<String, String> issues = new HashMap<>(DEFAULTS);
        if (issuesLine == null || issuesLine.isEmpty()) {
            return issues;
        }
        String preparedLine = issuesLine.replace("[", "").replace("]", "").replace("\"", "");
        for (String value : preparedLine.split(",")) {
            String status = KNOWN_ISSUES.get(value.trim().toLowerCase());
            if (status != null) {
                String[] statusDetails = status.split(":");
                issues.put(statusDetails[0], statusDetails[1]);
            }
        }
        if ("OFFLINE".equals(issues.get(ZOOM_ROOM))) {
            issues.replaceAll((key, value) -> ZOOM_ROOM.equals(key) ? value : "N/A");
        }
        return issues;
    }
}
