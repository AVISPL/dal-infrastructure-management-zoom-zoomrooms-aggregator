/* Copyright (c) 2026 AVI-SPL Inc. All Rights Reserved. */
package com.avispl.symphony.dal.monitoring.zoom.mapping;

import java.util.Collections;
import java.util.Map;

import com.avispl.symphony.api.dal.dto.monitor.aggregator.AggregatedDevice;

/**
 * MappedDevice
 * <p>
 * A device built from cached Zoom responses, with when each of its values came from Zoom: property name, {@link #ONLINE} or
 * {@link #IN_CALL} to epoch millis. Creating it sets the device's timestamp to the newest of them.
 *
 * @param device the device
 * @param times when each value came, unmodifiable
 * @author Mykola.Matsishin / Symphony Dev Team<br>
 * Created on 2026-12-04
 * @since 1.2.10
 */
public record MappedDevice(AggregatedDevice device, Map<String, Long> times) {

    /** Time key of the device's online. */
    public static final String ONLINE = "online";

    /** Time key of the device's EndpointStatistics inCall. */
    public static final String IN_CALL = "inCall";

    public MappedDevice {
        times.values().stream().max(Long::compare).ifPresent(device::setTimestamp);
        times = Collections.unmodifiableMap(times);
    }
}
