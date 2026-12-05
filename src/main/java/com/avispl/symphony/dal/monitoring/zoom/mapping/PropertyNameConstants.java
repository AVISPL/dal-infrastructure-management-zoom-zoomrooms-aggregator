/* Copyright (c) 2021 AVI-SPL Inc. All Rights Reserved. */
package com.avispl.symphony.dal.monitoring.zoom.mapping;

/**
 * PropertyNameConstants
 * <p>
 * Property names and error keys the adapter reports or reads.
 *
 * @author Maksym.Rossiytsev
 * @since 1.0.0
 */
public final class PropertyNameConstants {

    private PropertyNameConstants() {
    }

    /** @since 1.2.2 */
    public static final String METRICS_DATA_DEVICE_UPTIME = "Metrics#Uptime";
    /** @since 1.2.2 */
    public static final String METRICS_DATA_DEVICE_UPTIME_MIN = "Metrics#Uptime(min)";
    /** @since 1.2.2 */
    public static final String ADAPTER_BUILD_DATE = "AdapterBuildDate";
    /** @since 1.2.2 */
    public static final String ADAPTER_VERSION = "AdapterVersion";
    public static final String MONITORING_CYCLE_DURATION = "LastMonitoringCycleDuration(sec)";
    public static final String MONITORED_DEVICES_TOTAL = "MonitoredDevicesTotal";
    public static final String MONITORING_CYCLE_INTERVAL = "MonitoringCycleInterval(min)";
    /** @since 1.0.1 */
    public static final String METRICS_DATA_RETRIEVED_TIME = "Metrics#DataRetrievedTime";
    /** @since 1.0.1 */
    public static final String LIVE_MEETING_DATA_RETRIEVED_TIME = "LiveMeeting#DataRetrievedTime";

    public static final String ROOM_CONTROLS_MEETING_SETTINGS_GROUP = "RoomControlsMeetingSettings#";
    public static final String ROOM_CONTROLS_ALERT_SETTINGS_GROUP = "RoomControlsAlertSettings#";
    public static final String ACCOUNT_CONTROLS_MEETING_SETTINGS_GROUP = "AccountMeetingSettings#";
    public static final String ACCOUNT_CONTROLS_ALERT_SETTINGS_GROUP = "AccountAlertSettings#";

    public static final String LOCATION_NAME = "Location#Name";
    public static final String LOCATION_ID = "Location#ID";

    public static final String DEVICE_TYPE_PROPERTY = "DeviceType";
    public static final String APP_VERSION_PROPERTY = "AppVersion";
    public static final String DEVICE_SYSTEM_PROPERTY = "DeviceSystem";
    public static final String DEVICE_STATUS_PROPERTY = "DeviceStatus";
    public static final String ROOM_DEVICES_TEMPLATE_PROPERTY = "RoomDevices%ss#%s";
    public static final String ONLINE_APP_VERSIONS_PROPERTY = "OnlineAppVersions";
    public static final String OFFLINE_APP_VERSIONS_PROPERTY = "OfflineAppVersions";
    public static final String ONLINE_DEVICE_SYSTEMS_PROPERTY = "OnlineDeviceSystems";
    public static final String OFFLINE_DEVICE_SYSTEMS_PROPERTY = "OfflineDeviceSystems";
    public static final String ONLINE_DEVICES_TOTAL_PROPERTY = "OnlineDevicesTotal";
    public static final String OFFLINE_DEVICES_TOTAL_PROPERTY = "OfflineDevicesTotal";

    public static final String LIVE_MEETING_GROUP_WARNING = "LiveMeeting#Warning";

    public static final String DASHBOARD_DAILY_REMAINING = "DashboardMetricsDailyRateLimitRemaining";
    public static final String DASHBOARD_REQUESTS_BY_OTHER_APPS = "DashboardMetricsRequestsByOtherApps(perMin)";
    public static final String DEGRADATION_LEVEL = "RateLimits#DegradationLevel";
    public static final String LIGHT_MODE = "RateLimits#LightMode";
    public static final String MEDIUM_MODE = "RateLimits#MediumMode";
    public static final String HEAVY_MODE = "RateLimits#HeavyMode";
    public static final String METRICS_PER_MINUTE_MODE = "RateLimits#MetricsPerMinuteMode";
    public static final String DASHBOARD_DAILY_MODE = "RateLimits#DashboardDailyMode";

    public static final String ROOM_STATUS_GROUP = "RoomStatus#";
    public static final String METRICS_ROOM_STATUS = "Metrics#RoomStatus";
    public static final String METRICS_ISSUES = "Metrics#Issues";

    public static final String ROOMS_LIST_RETRIEVAL_ERROR_KEY = "ZoomRoomsListRetrievalError";
    public static final String ROOMS_METRICS_RETRIEVAL_ERROR_KEY = "ZoomRoomsMetricsRetrievalError";
    public static final String LOGIN_ERROR_KEY = "LoginError";
    public static final String ACCOUNT_SETTINGS_RETRIEVAL_ERROR_KEY = "AccountSettingsRetrievalError";
    /** Prefix of the error statistics of the aggregator device. */
    public static final String ERRORS_GROUP = "Errors#";
    /** Errors group key with the total number of errors, including the ones not displayed. */
    public static final String ERRORS_COUNT_KEY = "Count";
}
