/* Copyright (c) 2026 AVI-SPL Inc. All Rights Reserved. */
package com.avispl.symphony.dal.monitoring.zoom;

import java.beans.Introspector;
import java.beans.PropertyDescriptor;
import java.io.InputStream;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import com.avispl.symphony.api.dal.cloud.AdapterSettings;
import com.avispl.symphony.api.dal.cloud.SettingDescriptor;
import com.avispl.symphony.api.dal.cloud.SettingDescriptor.Type;

/**
 * ZoomCloudDescriptorTest
 * <p>
 * How the cloud host sees this adapter type: the descriptor (META-INF/symphony-dal/cloud-adapters/zoom.yml) names the class, the webhook
 * field and the setup steps; the class describes its settings and reads every one it describes.
 *
 * @author Mykola.Matsishin / Symphony Dev Team<br>
 * Created on 2026-12-04
 * @since 1.2.10
 */
public class ZoomCloudDescriptorTest {

    private static final String DESCRIPTOR = "/META-INF/symphony-dal/cloud-adapters/zoom.yml";

    @Test
    public void descriptor_shouldNameTheClassWatchInCall_andLeaveTheSettingsToTheClass() throws Exception {
        JsonNode descriptor = load();

        Assertions.assertEquals(ZoomMonitoringAdapter.class.getName(), descriptor.path("class-name").asText());
        Assertions.assertEquals("inCall", descriptor.path("webhook-watch").get(0).asText());
        Assertions.assertTrue(descriptor.path("setup-steps").size() > 0);
        Assertions.assertTrue(descriptor.path("settings").isMissingNode(), "settings are described by the class now");
    }

    @Test
    public void describeSettings_shouldReachZoomSettings_forEverySetting() throws Exception {
        Map<String, Object> defaults = snapshot(new ConnectionSettings());

        for (SettingDescriptor setting : new ZoomMonitoringAdapter().describeSettings()) {
            ConnectionSettings applied = ConnectionSettings.from(new AdapterSettings(Collections.singletonMap(setting.getName(), otherThanDefault(setting))));

            Assertions.assertNotEquals(defaults, snapshot(applied), "setting " + setting.getName() + " does not reach ConnectionSettings");
        }
    }

    @Test
    public void describeSettings_shouldPrefillTheDefaultsZoomSettingsKeeps() throws Exception {
        Map<String, String> prefilled = new ZoomMonitoringAdapter().describeSettings().stream().filter(setting -> setting.getDefaultValue() != null)
                .collect(Collectors.toMap(SettingDescriptor::getName, SettingDescriptor::getDefaultValue));

        Assertions.assertEquals(snapshot(new ConnectionSettings()), snapshot(ConnectionSettings.from(new AdapterSettings(prefilled))));
    }

    @Test
    public void describeSettings_shouldKeepTheSecretsSecret_andRequireTheCredentials() {
        Map<String, SettingDescriptor> settings = described();

        Assertions.assertEquals(Type.SECRET, settings.get("webhookSecretToken").getType());
        Assertions.assertEquals(Type.SECRET, settings.get("password").getType());
        Assertions.assertTrue(settings.get("accountId").isRequired());
        Assertions.assertTrue(settings.get("login").isRequired());
    }

    @Test
    public void describeSettings_shouldRequireHttpsOn443() {
        Map<String, SettingDescriptor> settings = described();

        // Zoom answers a POST to http://zoom.us/oauth/token with a redirect that ends in 405
        Assertions.assertTrue(settings.get("protocol").isRequired());
        Assertions.assertEquals("https", settings.get("protocol").getDefaultValue());
        Assertions.assertTrue(settings.get("port").isRequired());
        Assertions.assertEquals("443", settings.get("port").getDefaultValue());
    }

    private static Map<String, SettingDescriptor> described() {
        List<SettingDescriptor> settings = new ZoomMonitoringAdapter().describeSettings();
        return settings.stream().collect(Collectors.toMap(SettingDescriptor::getName, setting -> setting));
    }

    private static String otherThanDefault(SettingDescriptor setting) {
        switch (setting.getType()) {
            case BOOL:
                return String.valueOf(!Boolean.parseBoolean(setting.getDefaultValue()));
            case INT:
                long value = setting.getDefaultValue() == null ? 1 : Long.parseLong(setting.getDefaultValue());
                return String.valueOf(setting.getMax() != null && value >= setting.getMax() ? setting.getMax() - 1 : value + 1);
            case ENUM:
                return setting.getOptions().stream().filter(option -> !option.equals(setting.getDefaultValue())).findFirst().orElseThrow();
            default:
                return "other-" + setting.getName();
        }
    }

    /** Every getter of the settings, by property name: what the adapter works with. */
    private static Map<String, Object> snapshot(ConnectionSettings settings) throws Exception {
        Map<String, Object> values = new TreeMap<>();
        for (PropertyDescriptor property : Introspector.getBeanInfo(ConnectionSettings.class, Object.class).getPropertyDescriptors()) {
            if (property.getReadMethod() != null) {
                values.put(property.getName(), property.getReadMethod().invoke(settings));
            }
        }
        return values;
    }

    private static JsonNode load() throws Exception {
        try (InputStream in = ZoomCloudDescriptorTest.class.getResourceAsStream(DESCRIPTOR)) {
            Assertions.assertNotNull(in, DESCRIPTOR + " missing");
            return new ObjectMapper(new YAMLFactory()).readTree(in);
        }
    }
}
