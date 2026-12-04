/* Copyright (c) 2026 AVI-SPL Inc. All Rights Reserved. */
package com.avispl.symphony.dal.monitoring.zoom.poll;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.avispl.symphony.dal.monitoring.zoom.ConnectionSettings;
import com.avispl.symphony.dal.monitoring.zoom.api.ZoomApi;
import com.avispl.symphony.dal.monitoring.zoom.mapping.PropertyNameConstants;
import com.avispl.symphony.dal.monitoring.zoom.mapping.ZoomMapping;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;

/**
 * RoomsQuery
 * <p>
 * The account's rooms as Zoom lists them, with the configured filters: location names (each matched whole; none found means no rooms)
 * and room types. And a room's devices.
 *
 * @author Mykola.Matsishin / Symphony Dev Team<br>
 * Created on 2026-12-04
 * @since 0.1.0
 */
public final class RoomsQuery {

    private RoomsQuery() {
    }

    /**
     * Every room entry of {@code rooms}, in Zoom's order.
     */
    public static ArrayNode list(ConnectionSettings settings, ZoomApi api) throws Exception {
        ArrayNode rooms = JsonNodeFactory.instance.arrayNode();
        for (String location : locationIds(settings, api)) {
            for (JsonNode room : api.getAll(roomsPath(settings, location), "rooms")) {
                if (room.hasNonNull("room_id")) {
                    rooms.add(room);
                }
            }
        }
        return rooms;
    }

    /**
     * Every entry of {@code rooms/{roomId}/devices}.
     */
    public static ArrayNode devices(ConnectionSettings settings, ZoomApi api, String roomId) throws Exception {
        return api.getAll("rooms/" + roomId + "/devices?page_size=" + settings.getLong("roomRequestPageSize"), "devices");
    }

    /**
     * The location ids to list rooms by: {@code null} alone for every room.
     */
    private static List<String> locationIds(ConnectionSettings settings, ZoomApi api) throws Exception {
        List<String> ids = new ArrayList<>();
        Set<String> locationNames = settings.getSet("zoomRoomLocations");
        if (locationNames.isEmpty()) {
            ids.add(null);
            return ids;
        }
        for (JsonNode location : api.getAll("rooms/locations?page_size=" + settings.getLong("locationRequestPageSize"), "locations")) {
            Map<String, String> properties = new HashMap<>();
            ZoomMapping.processor().applyProperties(properties, location, "RoomLocation");
            if (locationNames.contains(properties.get(PropertyNameConstants.LOCATION_NAME))) {
                ids.add(properties.get(PropertyNameConstants.LOCATION_ID));
            }
        }
        return ids;
    }

    private static String roomsPath(ConnectionSettings settings, String locationId) {
        StringBuilder path = new StringBuilder("rooms?page_size=").append(settings.getLong("roomRequestPageSize"));
        String roomTypes = settings.getString("zoomRoomTypes");
        if (roomTypes != null) {
            path.append("&type=").append(roomTypes);
        }
        if (locationId != null) {
            path.append("&location_id=").append(locationId);
        }
        return path.toString();
    }
}
