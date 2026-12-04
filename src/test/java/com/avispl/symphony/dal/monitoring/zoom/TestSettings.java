/* Copyright (c) 2026 AVI-SPL Inc. All Rights Reserved. */
package com.avispl.symphony.dal.monitoring.zoom;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import com.avispl.symphony.api.dal.cloud.AdapterSettings;

/**
 * TestSettings
 * <p>
 * Connection settings for tests, built the way the host passes them: by name, the rest keeping their defaults.
 *
 * @author Mykola.Matsishin / Symphony Dev Team<br>
 * Created on 2026-12-04
 * @since 0.1.0
 */
public final class TestSettings {

    private TestSettings() {
    }

    /**
     * @param pairs name, value, name, value…
     */
    public static ConnectionSettings of(String... pairs) {
        Map<String, String> values = new HashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            values.put(pairs[i], pairs[i + 1]);
        }
        return new ConnectionSettings(new AdapterSettings(ConnectionSettings.descriptors(), values));
    }

    /**
     * {@link #of} with random OAuth credentials, so nothing stops a request before Zoom.
     */
    public static ConnectionSettings withCredentials(String... pairs) {
        String[] all = new String[pairs.length + 6];
        System.arraycopy(pairs, 0, all, 6, pairs.length);
        all[0] = "accountId";
        all[1] = UUID.randomUUID().toString();
        all[2] = "login";
        all[3] = UUID.randomUUID().toString();
        all[4] = "password";
        all[5] = UUID.randomUUID().toString();
        return of(all);
    }
}
