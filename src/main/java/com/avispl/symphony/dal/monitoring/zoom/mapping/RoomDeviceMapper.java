/* Copyright (c) 2026 AVI-SPL Inc. All Rights Reserved. */
package com.avispl.symphony.dal.monitoring.zoom.mapping;

import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.avispl.symphony.api.dal.dto.monitor.aggregator.AggregatedDevice;
import com.fasterxml.jackson.databind.JsonNode;

/**
 * RoomDeviceMapper
 * <p>
 * A room device (a Zoom Rooms computer, controller, scheduling display…) as a separate Symphony device, the way the CommProxy adapter
 * builds it from {@code rooms/{roomId}/devices}.
 *
 * @author Mykola.Matsishin / Symphony Dev Team<br>
 * Created on 2026-12-04
 * @since 1.2.10
 */
public final class RoomDeviceMapper {

    /** Room device property holding the id of its room. */
    public static final String ZOOM_ROOM_ID_PROPERTY = "ZoomRoomId";

    private RoomDeviceMapper() {
    }

    /**
     * The device of one entry of {@code rooms/{roomId}/devices}; {@code null} if the entry has no id.
     */
    public static AggregatedDevice map(String roomId, JsonNode node) {
        String deviceId = node.at(PropertyNameConstants.ID_PATH).asText();
        if (deviceId.isEmpty()) {
            return null;
        }
        AggregatedDevice device = new AggregatedDevice();
        device.setDeviceId(deviceId);
        String serialNumber = node.at(PropertyNameConstants.SERIAL_NUMBER_PATH).asText();
        String hostname = node.at(PropertyNameConstants.HOSTNAME_PATH).asText();
        String roomName = node.at(PropertyNameConstants.ROOM_NAME_PATH).asText();
        device.setDeviceName(String.format(PropertyNameConstants.ROOM_DEVICE_NAME_PATTERN, roomName, hostname.isEmpty() ? serialNumber : hostname));
        device.setSerialNumber(serialNumber);
        device.setDeviceModel(node.at(PropertyNameConstants.MODEL_PATH).asText());

        String type = capitalizeFirst(node.at(PropertyNameConstants.TYPE_PATH).asText());
        String manufacturer = capitalizeFirst(node.at(PropertyNameConstants.MANUFACTURER_PATH).asText());
        applyCatalog(device, type.isEmpty() ? "Computer" : type, manufacturer.isEmpty() ? "Other" : manufacturer);

        device.setDeviceOnline(DeviceStatus.isOnline(node.at(PropertyNameConstants.STATUS_PATH).asText()));
        List<String> macAddresses = new ArrayList<>();
        for (JsonNode macAddress : node.at(PropertyNameConstants.MAC_ADDRESS_PATH)) {
            macAddresses.add(formatMacAddress(macAddress.asText()));
        }
        device.setMacAddresses(macAddresses);

        Map<String, String> properties = new HashMap<>();
        properties.put(PropertyNameConstants.DEVICE_SYSTEM_KEY, node.at(PropertyNameConstants.SYSTEM_PATH).asText());
        properties.put(PropertyNameConstants.DEVICE_APP_VERSION_KEY, node.at(PropertyNameConstants.APP_VERSION_PATH).asText());
        properties.put(PropertyNameConstants.DEVICE_FIRMWARE_KEY, node.at(PropertyNameConstants.FIRMWARE_PATH).asText());
        properties.put(PropertyNameConstants.DEVICE_IP_ADDRESS_KEY, node.at(PropertyNameConstants.IP_ADDRESS_PATH).asText());
        properties.put(PropertyNameConstants.DEVICE_DEVICE_TYPE_KEY, node.at(PropertyNameConstants.TYPE_PATH).asText());
        properties.put("UpdateTime", String.valueOf(new Date()));
        properties.put(ZOOM_ROOM_ID_PROPERTY, roomId);
        device.setProperties(properties);
        return device;
    }

    /**
     * Symphony catalog type, category and make for Zoom's device_type and device_manufacturer.
     */
    static void applyCatalog(AggregatedDevice device, String type, String manufacturer) {
        device.setDeviceMake(manufacturer);
        device.setType(type);
        switch (type) {
            case "Zoom Rooms Computer" -> {
                device.setType("Computer");
                device.setCategory("Zoom Rooms");
            }
            case "Controller", "AV Controllers" -> {
                device.setType("AV Devices");
                device.setCategory("AV Controllers");
            }
            case "Scheduling Display" -> {
                if (manufacturer.equalsIgnoreCase("Crestron")) {
                    device.setType("AV Devices");
                    device.setCategory("Touch Screens");
                } else {
                    device.setCategory(type);
                }
            }
            default -> device.setCategory(type);
        }
    }

    /**
     * Any MAC address notation as 00:00:00:00:00:00.
     */
    static String formatMacAddress(String macAddress) {
        String digits = macAddress.replaceAll("[^a-zA-Z0-9]", "");
        StringBuilder formatted = new StringBuilder();
        for (int i = 0; i < 6; i++) {
            if (i != 5) {
                formatted.append(digits, i * 2, (i + 1) * 2).append(":");
            } else {
                formatted.append(digits.substring(i * 2));
            }
        }
        return formatted.toString();
    }

    private static String capitalizeFirst(String value) {
        return value.isEmpty() ? value : value.substring(0, 1).toUpperCase() + value.substring(1);
    }
}
