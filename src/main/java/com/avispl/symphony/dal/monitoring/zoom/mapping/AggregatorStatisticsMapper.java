/* Copyright (c) 2026 AVI-SPL Inc. All Rights Reserved. */
package com.avispl.symphony.dal.monitoring.zoom.mapping;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import com.avispl.symphony.api.dal.dto.control.AdvancedControllableProperty;
import com.avispl.symphony.api.dal.dto.monitor.ExtendedStatistics;
import com.avispl.symphony.dal.monitoring.zoom.ConnectionSettings;
import com.avispl.symphony.dal.monitoring.zoom.state.BudgetBook;
import com.avispl.symphony.dal.monitoring.zoom.state.BudgetBook.Bucket;
import com.avispl.symphony.dal.monitoring.zoom.state.CachedResponse;

/**
 * AggregatorStatisticsMapper
 * <p>
 * The aggregator's own statistics, as the CommProxy adapter's {@code getMultipleStatistics()} reports them: account settings and their
 * controls, adapter version, cycle figures, the Errors group, and the rate-limit budget through {@link #applyBudget}.
 * AdapterUptime is left out: an adapter object lives one call.
 *
 * @author Mykola.Matsishin / Symphony Dev Team<br>
 * Created on 2026-12-04
 * @since 0.1.0
 */
public final class AggregatorStatisticsMapper {

    /** Errors of the whole account, listed before the room errors. */
    public static final Set<String> GLOBAL_ERROR_KEYS = Set.of(PropertyNameConstants.LOGIN_ERROR_KEY,
            PropertyNameConstants.ROOMS_LIST_RETRIEVAL_ERROR_KEY, PropertyNameConstants.ROOMS_METRICS_RETRIEVAL_ERROR_KEY,
            PropertyNameConstants.ACCOUNT_SETTINGS_RETRIEVAL_ERROR_KEY);

    private static final Map<Bucket, String> MODES = Map.of(Bucket.LIGHT, PropertyNameConstants.LIGHT_MODE, Bucket.MEDIUM,
            PropertyNameConstants.MEDIUM_MODE, Bucket.HEAVY, PropertyNameConstants.HEAVY_MODE, Bucket.RI_MINUTE,
            PropertyNameConstants.METRICS_PER_MINUTE_MODE, Bucket.DASHBOARD_DAY, PropertyNameConstants.DASHBOARD_DAILY_MODE);

    private AggregatorStatisticsMapper() {
    }

    /**
     * @param accountSettings the {@code meeting} and {@code alert} account settings responses; a missing one is left out
     * @param errors the poll's errors by key: error key or room id
     * @param monitoredDevices how many devices the poll reports
     */
    public static ExtendedStatistics map(ConnectionSettings settings, Map<String, CachedResponse> accountSettings, Map<String, String> errors,
            Duration cycle, Duration lastCycleDuration, int monitoredDevices) {
        Map<String, String> statistics = new HashMap<>();
        List<AdvancedControllableProperty> controls = new ArrayList<>();
        if (settings.getBoolean("displayAccountSettings")) {
            applyAccountSettings(accountSettings.get("meeting"), "AccountMeetingSettings", statistics, controls);
            applyAccountSettings(accountSettings.get("alert"), "AccountAlertSettings", statistics, controls);
            ZoomMapping.dropUnsetControls(controls, statistics);
        }
        statistics.put(PropertyNameConstants.ADAPTER_VERSION, ZoomMapping.version("mock.aggregator.version"));
        statistics.put(PropertyNameConstants.ADAPTER_BUILD_DATE, ZoomMapping.version("mock.aggregator.build.date"));
        statistics.put(PropertyNameConstants.MONITORING_CYCLE_INTERVAL, String.valueOf(Math.max(1, cycle.toMinutes())));
        reportErrors(statistics, errors, settings.getLong("maxErrorCount"));
        Map<String, String> dynamic = new HashMap<>();
        dynamic.put(PropertyNameConstants.MONITORING_CYCLE_DURATION, String.valueOf(Math.max(1, lastCycleDuration.getSeconds())));
        dynamic.put(PropertyNameConstants.MONITORED_DEVICES_TOTAL, String.valueOf(monitoredDevices));

        ExtendedStatistics extended = new ExtendedStatistics();
        extended.setStatistics(statistics);
        extended.setDynamicStatistics(dynamic);
        extended.setControllableProperties(controls);
        return extended;
    }

    /**
     * The rate-limit budget: the degradation level, each bucket's mode, the Dashboard's daily remainder and the estimate of what other
     * applications spend of it, those two left out while unknown.
     */
    public static void applyBudget(Map<String, String> statistics, BudgetBook book) {
        Integer remaining = book.bucket(Bucket.DASHBOARD_DAY).remaining();
        if (remaining != null) {
            statistics.put(PropertyNameConstants.DASHBOARD_DAILY_REMAINING, String.valueOf(remaining));
        }
        if (book.othersPerMinute() != null) {
            statistics.put(PropertyNameConstants.DASHBOARD_REQUESTS_BY_OTHER_APPS, String.format(Locale.ROOT, "%.1f", book.othersPerMinute()));
        }
        statistics.put(PropertyNameConstants.DEGRADATION_LEVEL, String.valueOf(book.level()));
        MODES.forEach((bucket, name) -> statistics.put(name, book.bucket(bucket).mode().name()));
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
    static void reportErrors(Map<String, String> statistics, Map<String, String> errors, long maxErrorCount) {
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
