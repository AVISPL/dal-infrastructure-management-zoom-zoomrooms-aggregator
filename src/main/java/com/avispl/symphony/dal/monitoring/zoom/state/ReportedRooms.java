/* Copyright (c) 2026 AVI-SPL Inc. All Rights Reserved. */
package com.avispl.symphony.dal.monitoring.zoom.state;

import java.util.List;
import java.util.Map;

/**
 * ReportedRooms
 * <p>
 * What the account-level call last reported of each scoped room, under {@link ZoomAccountState#REPORTED}; written by that call only. It
 * maps a room again only when the room's entry changed, its report is due, a webhook asked about it, or what shapes every room's record
 * changed: the level crossed {@link BudgetBook#TOP_LEVEL} or {@code inputs} differ.
 *
 * @param top whether that call worked at {@link BudgetBook#TOP_LEVEL}, where the metrics do not count for completeness
 * @param inputs a hash of what else shapes every room's record and neither fingerprint sees: the connection's settings and whether live
 *         meeting details are requested and allowed
 * @param rooms room id to its last report; a room not complete then has none
 * @author Mykola.Matsishin / Symphony Dev Team<br>
 * Created on 2026-12-05
 * @since 0.1.0
 */
public record ReportedRooms(boolean top, int inputs, Map<String, Room> rooms) {

    public ReportedRooms {
        rooms = rooms == null ? Map.of() : Map.copyOf(rooms);
    }

    /**
     * @param fingerprint the room's account-level fingerprint at its last report
     * @param reportBy epoch millis by which the room is reported again, changed or not
     * @param roomDevices vendor ids of its room devices at its last report, listed while the room is not mapped
     */
    public record Room(int fingerprint, long reportBy, List<String> roomDevices) {

        public Room {
            roomDevices = roomDevices == null ? List.of() : List.copyOf(roomDevices);
        }
    }
}
