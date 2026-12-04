/* Copyright (c) 2026 AVI-SPL Inc. All Rights Reserved. */
package com.avispl.symphony.dal.monitoring.zoom.mapping;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.avispl.symphony.api.dal.dto.control.AdvancedControllableProperty;
import com.avispl.symphony.api.dal.dto.monitor.ExtendedStatistics;
import com.avispl.symphony.dal.monitoring.zoom.ConnectionSettings;
import com.avispl.symphony.dal.monitoring.zoom.state.CachedResponse;
import com.avispl.symphony.dal.monitoring.zoom.state.MetricsLimit;

/**
 * AggregatorStatisticsMapper
 * <p>
 * The aggregator's own statistics, as the CommProxy adapter's {@code getMultipleStatistics()} reports them: account settings and their
 * controls, adapter version, cycle figures, the Errors group and the Dashboard API budget. AdapterUptime is left out: an adapter object
 * lives one call.
 *
 * @author Mykola.Matsishin / Symphony Dev Team<br>
 * Created on 2026-12-04
 * @since 1.2.10
 */
public final class AggregatorStatisticsMapper {

    /** Errors of the whole account, listed before the room errors. */
    public static final Set<String> GLOBAL_ERROR_KEYS = Set.of(PropertyNameConstants.LOGIN_ERROR_KEY,
            PropertyNameConstants.ROOMS_LIST_RETRIEVAL_ERROR_KEY, PropertyNameConstants.ROOMS_METRICS_RETRIEVAL_ERROR_KEY,
            PropertyNameConstants.ACCOUNT_SETTINGS_RETRIEVAL_ERROR_KEY);

    private AggregatorStatisticsMapper() {
    }

    /**
     * @param accountSettings the {@code meeting} and {@code alert} account settings responses; a missing one is left out
     * @param errors the poll's errors by key: error key or room id
     * @param monitoredDevices how many devices the poll reports
     */
    public static ExtendedStatistics map(ConnectionSettings settings, Map<String, CachedResponse> accountSettings, Map<String, String> errors,
            MetricsLimit metricsLimit, Duration cycle, Duration lastCycleDuration, int monitoredDevices) {
        Map<String, String> statistics = new HashMap<>();
        List<AdvancedControllableProperty> controls = new ArrayList<>();
        if (settings.isDisplayAccountSettings()) {
            applyAccountSettings(accountSettings.get("meeting"), "AccountMeetingSettings", statistics, controls);
            applyAccountSettings(accountSettings.get("alert"), "AccountAlertSettings", statistics, controls);
            controls.removeIf(control -> {
                String value = String.valueOf(control.getValue());
                if (control.getValue() == null || value.isEmpty()) {
                    statistics.remove(control.getName());
                    return true;
                }
                statistics.put(control.getName(), value);
                return false;
            });
        }
        statistics.put(PropertyNameConstants.ADAPTER_VERSION, ZoomMapping.version("mock.aggregator.version"));
        statistics.put(PropertyNameConstants.ADAPTER_BUILD_DATE, ZoomMapping.version("mock.aggregator.build.date"));
        statistics.put(PropertyNameConstants.MONITORING_CYCLE_INTERVAL, String.valueOf(Math.max(1, cycle.toMinutes())));
        reportErrors(statistics, errors, settings.getMaxErrorCount());
        if (metricsLimit != null && metricsLimit.remaining() != null) {
            statistics.put("DashboardMetricsDailyRateLimitRemaining", String.valueOf(metricsLimit.remaining()));
        }
        Map<String, String> dynamic = new HashMap<>();
        dynamic.put(PropertyNameConstants.MONITORING_CYCLE_DURATION, String.valueOf(Math.max(1, lastCycleDuration.getSeconds())));
        dynamic.put(PropertyNameConstants.MONITORED_DEVICES_TOTAL, String.valueOf(monitoredDevices));

        ExtendedStatistics extended = new ExtendedStatistics();
        extended.setStatistics(statistics);
        extended.setDynamicStatistics(dynamic);
        extended.setControllableProperties(controls);
        return extended;
    }

    private static void applyAccountSettings(CachedResponse response, String model, Map<String, String> statistics,
            List<AdvancedControllableProperty> controls) {
        if (response != null && response.body() != null) {
            ZoomMapping.processor().applyProperties(statistics, controls, response.body(), model);
        }
    }

    /**
     * Errors#Count with the total, then at most {@code maxErrorCount} errors: account errors first, then by key. Nothing without errors.
     */
    static void reportErrors(Map<String, String> statistics, Map<String, String> errors, int maxErrorCount) {
        if (errors.isEmpty()) {
            return;
        }
        statistics.put(PropertyNameConstants.ERRORS_GROUP + PropertyNameConstants.ERRORS_COUNT_KEY, String.valueOf(errors.size()));
        errors.entrySet().stream()
                .sorted(Comparator.<Map.Entry<String, String>>comparingInt(error -> GLOBAL_ERROR_KEYS.contains(error.getKey()) ? 0 : 1)
                        .thenComparing(Map.Entry::getKey))
                .limit(Math.max(0, maxErrorCount))
                .forEach(error -> statistics.put(PropertyNameConstants.ERRORS_GROUP + error.getKey(), error.getValue()));
    }
}
