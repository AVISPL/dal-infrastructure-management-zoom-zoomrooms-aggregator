/* Copyright (c) 2026 AVI-SPL Inc. All Rights Reserved. */
package com.avispl.symphony.dal.monitoring.zoom;

import java.io.InputStream;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import com.avispl.symphony.api.dal.cloud.SettingDescriptor;
import com.avispl.symphony.api.dal.cloud.SettingDescriptor.Type;

/**
 * ZoomCloudDescriptorTest
 * <p>
 * How the cloud host sees this adapter type: the descriptor (META-INF/symphony-dal/cloud-adapters/zoom.yml) names the class, the webhook
 * field and the setup steps; the class describes its settings.
 *
 * @author Mykola.Matsishin / Symphony Dev Team<br>
 * Created on 2026-12-04
 * @since 0.1.0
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

    private static JsonNode load() throws Exception {
        try (InputStream in = ZoomCloudDescriptorTest.class.getResourceAsStream(DESCRIPTOR)) {
            Assertions.assertNotNull(in, DESCRIPTOR + " missing");
            return new ObjectMapper(new YAMLFactory()).readTree(in);
        }
    }
}
