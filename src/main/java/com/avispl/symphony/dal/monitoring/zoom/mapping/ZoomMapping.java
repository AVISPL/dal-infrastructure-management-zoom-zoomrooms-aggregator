/* Copyright (c) 2026 AVI-SPL Inc. All Rights Reserved. */
package com.avispl.symphony.dal.monitoring.zoom.mapping;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.Properties;

import com.avispl.symphony.api.dal.dto.control.AdvancedControllableProperty;
import com.avispl.symphony.dal.aggregator.parser.AggregatedDeviceProcessor;
import com.avispl.symphony.dal.aggregator.parser.PropertiesMappingParser;

/**
 * ZoomMapping
 * <p>
 * What the mappers share and load once per JVM: the property mapping of {@code mapping/model-mapping.yml} (the same file the CommProxy
 * adapter uses) and the adapter's version.
 *
 * @author Mykola.Matsishin / Symphony Dev Team<br>
 * Created on 2026-12-04
 * @since 0.1.0
 */
public final class ZoomMapping {

    /** The CommProxy adapter's date format of the DataRetrievedTime properties. */
    static final DateTimeFormatter RETRIEVED_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss'Z'").withZone(ZoneOffset.UTC);

    private static final AggregatedDeviceProcessor PROCESSOR;
    private static final Properties VERSION = new Properties();

    static {
        try (InputStream version = ZoomMapping.class.getResourceAsStream("/version.properties")) {
            PROCESSOR = new AggregatedDeviceProcessor(new PropertiesMappingParser().loadYML("mapping/model-mapping.yml", ZoomMapping.class));
            if (version != null) {
                VERSION.load(version);
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Zoom mapping cannot be loaded", e);
        }
    }

    private ZoomMapping() {
    }

    /**
     * The shared processor; it only holds the parsed mapping, so it is safe to share.
     */
    public static AggregatedDeviceProcessor processor() {
        return PROCESSOR;
    }

    /**
     * Drops the controls Zoom returned no value for, each with its property; a kept control's property shows the control's value.
     */
    static void dropUnsetControls(List<AdvancedControllableProperty> controls, Map<String, String> properties) {
        controls.removeIf(control -> {
            String value = String.valueOf(control.getValue());
            if (control.getValue() == null || value.isEmpty()) {
                properties.remove(control.getName());
                return true;
            }
            properties.put(control.getName(), value);
            return false;
        });
    }

    /**
     * A version.properties value, {@code null} if missing.
     */
    public static String version(String key) {
        return VERSION.getProperty(key);
    }

    /**
     * An epoch millis time as the DataRetrievedTime properties show it.
     */
    public static String retrievedTime(long epochMillis) {
        return RETRIEVED_TIME.format(Instant.ofEpochMilli(epochMillis));
    }
}
