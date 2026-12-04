/* Copyright (c) 2026 AVI-SPL Inc. All Rights Reserved. */
package com.avispl.symphony.dal.monitoring.zoom;

import java.time.Duration;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import com.avispl.symphony.api.dal.cloud.AdapterSettings;
import com.avispl.symphony.api.dal.cloud.SettingDescriptor;
import com.avispl.symphony.api.dal.cloud.SettingDescriptor.Type;

/**
 * ConnectionSettings
 * <p>
 * The settings of one Zoom account connection. Every cloud adapter keeps its own under this name: {@link #descriptors()} is the
 * connection form the host shows, {@link #from} reads the values the host passes back. Same names, meanings and lower bounds as the CommProxy adapter; the cooldowns default longer, because the
 * host polls about once a minute.
 *
 * @author Mykola.Matsishin / Symphony Dev Team<br>
 * Created on 2026-12-04
 * @since 1.2.10
 */
public class ConnectionSettings {

    /** Shortest cooldown a setting accepts, as in the CommProxy adapter. */
    static final long MIN_COOLDOWN_MS = 30_000L;

    /** Lowest metrics budget a live meeting details request may leave, as in the CommProxy adapter. */
    static final int MIN_LIVE_MEETING_THRESHOLD = 5000;

    private String host = "api.zoom.us";
    private int port = 443;
    private String protocol = "https";
    private String login;
    private String password;
    private String accountId;
    private String zoomOAuthHostname = "zoom.us";
    private String webhookSecretToken;
    private boolean includeRoomsMetrics = true;
    private boolean includeRoomDevices;
    private boolean includeRoomDevicesInCalls;
    private boolean displayLiveMeetingDetails;
    private boolean displayRoomSettings;
    private boolean displayAccountSettings;
    private Set<String> excludePropertyGroups = Set.of();
    private Set<String> zoomRoomLocations = Set.of();
    private String zoomRoomTypes;
    private int roomRequestPageSize = 300;
    private int roomMetricsPageSize = 300;
    private int locationRequestPageSize = 300;
    private int liveMeetingDetailsDailyRequestRateThreshold = MIN_LIVE_MEETING_THRESHOLD;
    private long deviceMetaDataRetrievalTimeout = Duration.ofMinutes(5).toMillis();
    private long metricsRetrievalTimeout = Duration.ofMinutes(1).toMillis();
    private long liveMeetingDetailsRetrievalTimeout = Duration.ofMinutes(1).toMillis();
    private long roomUserDetailsRetrievalTimeout = Duration.ofHours(1).toMillis();
    private long roomSettingsRetrievalTimeout = Duration.ofHours(1).toMillis();
    private long roomDevicesRetrievalTimeout = Duration.ofMinutes(10).toMillis();
    private int executorServiceThreadCount = 8;
    private int maxErrorLength = 300;
    private int maxErrorCount = 10;

    /** The defaults the form prefills: those of a fresh object, so the form and {@link #from} never disagree. */
    private static final ConnectionSettings DEFAULTS = new ConnectionSettings();

    private static final List<SettingDescriptor> DESCRIPTORS = List.of(
            SettingDescriptor.builder("accountId", "Zoom account ID").required()
                    .hint("Server-to-Server OAuth app \u2192 App credentials \u2192 Account ID.").build(),
            SettingDescriptor.builder("login", "Client ID").required().build(),
            SettingDescriptor.builder("password", "Client secret").type(Type.SECRET).required().build(),
            SettingDescriptor.builder("webhookSecretToken", "Webhook secret token").type(Type.SECRET).required()
                    .hint("Event Subscription \u2192 Secret Token. Zoom signs every webhook with it; unsigned requests are refused.").build(),
            SettingDescriptor.builder("host", "Zoom API host").required().defaultValue(DEFAULTS.host).endpoint().build(),
            SettingDescriptor.builder("protocol", "Protocol").type(Type.ENUM).options("https", "http").required()
                    .defaultValue(DEFAULTS.protocol).endpoint().advanced().build(),
            SettingDescriptor.builder("port", "Port").type(Type.INT).min(1).max(65535).required().defaultValue(String.valueOf(DEFAULTS.port))
                    .endpoint().advanced().build(),
            bool("includeRoomsMetrics", "Room metrics (status, camera, microphone)", DEFAULTS.includeRoomsMetrics)
                    .hint("Uses Zoom's dashboard API; turn off to save its daily limit and rely on webhooks for meetings.").build(),
            bool("includeRoomDevices", "Room devices (controllers, scheduling displays)", DEFAULTS.includeRoomDevices)
                    .hint("Devices of the rooms that are in Symphony: add the room first, then Discover devices offers its devices.").build(),
            bool("includeRoomDevicesInCalls", "Room devices follow the room's in-call status", DEFAULTS.includeRoomDevicesInCalls).advanced().build(),
            bool("displayLiveMeetingDetails", "Live meeting details", DEFAULTS.displayLiveMeetingDetails).advanced().build(),
            number("liveMeetingDetailsDailyRequestRateThreshold", "Daily limit for live meeting details requests", MIN_LIVE_MEETING_THRESHOLD,
                    DEFAULTS.liveMeetingDetailsDailyRequestRateThreshold)
                    .hint("Live meeting details stop while fewer dashboard requests than this remain for the day.").build(),
            bool("displayRoomSettings", "Room settings (meeting and alert, with controls)", DEFAULTS.displayRoomSettings).advanced().build(),
            bool("displayAccountSettings", "Account settings (meeting and alert, with controls)", DEFAULTS.displayAccountSettings).advanced().build(),
            SettingDescriptor.builder("excludePropertyGroups", "Leave out room property groups")
                    .hint("Comma-separated: RoomUserDetails, RoomControlSettings, RoomDevices.").advanced().build(),
            number("deviceMetaDataRetrievalTimeout", "Rooms list and account settings refresh, ms", MIN_COOLDOWN_MS,
                    DEFAULTS.deviceMetaDataRetrievalTimeout).build(),
            number("metricsRetrievalTimeout", "Room metrics refresh, ms", MIN_COOLDOWN_MS, DEFAULTS.metricsRetrievalTimeout).build(),
            number("liveMeetingDetailsRetrievalTimeout", "Live meeting details refresh, ms", 0, DEFAULTS.liveMeetingDetailsRetrievalTimeout).build(),
            number("roomUserDetailsRetrievalTimeout", "Room user details refresh, ms", MIN_COOLDOWN_MS,
                    DEFAULTS.roomUserDetailsRetrievalTimeout).build(),
            number("roomSettingsRetrievalTimeout", "Room settings refresh, ms", MIN_COOLDOWN_MS, DEFAULTS.roomSettingsRetrievalTimeout).build(),
            number("roomDevicesRetrievalTimeout", "Room devices refresh, ms", MIN_COOLDOWN_MS, DEFAULTS.roomDevicesRetrievalTimeout).build(),
            number("roomRequestPageSize", "Rooms and room devices page size", 1, DEFAULTS.roomRequestPageSize).max(300).build(),
            number("roomMetricsPageSize", "Room metrics page size", 1, DEFAULTS.roomMetricsPageSize).max(300).build(),
            number("locationRequestPageSize", "Locations page size", 1, DEFAULTS.locationRequestPageSize).max(300).build(),
            number("executorServiceThreadCount", "Parallel room requests", 1, DEFAULTS.executorServiceThreadCount)
                    .hint("Zoom allows about 20 requests a second on the Light and Medium limits.").build(),
            number("maxErrorLength", "Longest error shown", 1, DEFAULTS.maxErrorLength).build(),
            number("maxErrorCount", "Errors listed on the aggregator", 0, DEFAULTS.maxErrorCount).build(),
            SettingDescriptor.builder("zoomRoomLocations", "Only rooms in these locations")
                    .hint("Comma-separated location names; empty = all rooms.").advanced().build(),
            SettingDescriptor.builder("zoomRoomTypes", "Only these room types").hint("Comma-separated; empty = all.").advanced().build(),
            SettingDescriptor.builder("zoomOAuthHostname", "Zoom OAuth host").defaultValue(DEFAULTS.zoomOAuthHostname).endpoint().advanced().build());

    /**
     * The connection form, in the order it is shown.
     */
    public static List<SettingDescriptor> descriptors() {
        return DESCRIPTORS;
    }

    /**
     * The settings with the host's values; a missing value keeps its default, a value below its bound is raised to it.
     *
     * @throws IllegalArgumentException if a number or a flag does not parse; the message names the setting
     */
    public static ConnectionSettings from(AdapterSettings values) {
        ConnectionSettings settings = new ConnectionSettings();
        settings.setAccountId(values.getString("accountId"));
        settings.setLogin(values.getString("login"));
        settings.setPassword(values.getString("password"));
        settings.setWebhookSecretToken(values.getString("webhookSecretToken"));
        settings.setHost(values.getString("host", settings.host));
        settings.setProtocol(values.getString("protocol", settings.protocol));
        settings.setPort(values.getInt("port", settings.port));
        settings.setZoomOAuthHostname(values.getString("zoomOAuthHostname", settings.zoomOAuthHostname));
        settings.setIncludeRoomsMetrics(values.getBoolean("includeRoomsMetrics", settings.includeRoomsMetrics));
        settings.setIncludeRoomDevices(values.getBoolean("includeRoomDevices", settings.includeRoomDevices));
        settings.setIncludeRoomDevicesInCalls(values.getBoolean("includeRoomDevicesInCalls", settings.includeRoomDevicesInCalls));
        settings.setDisplayLiveMeetingDetails(values.getBoolean("displayLiveMeetingDetails", settings.displayLiveMeetingDetails));
        settings.setDisplayRoomSettings(values.getBoolean("displayRoomSettings", settings.displayRoomSettings));
        settings.setDisplayAccountSettings(values.getBoolean("displayAccountSettings", settings.displayAccountSettings));
        settings.setLiveMeetingDetailsDailyRequestRateThreshold(values.getInt("liveMeetingDetailsDailyRequestRateThreshold",
                settings.liveMeetingDetailsDailyRequestRateThreshold));
        settings.setExcludePropertyGroups(values.getString("excludePropertyGroups"));
        settings.setZoomRoomLocations(values.getString("zoomRoomLocations"));
        settings.setZoomRoomTypes(values.getString("zoomRoomTypes"));
        settings.setDeviceMetaDataRetrievalTimeout(values.getLong("deviceMetaDataRetrievalTimeout", settings.deviceMetaDataRetrievalTimeout));
        settings.setMetricsRetrievalTimeout(values.getLong("metricsRetrievalTimeout", settings.metricsRetrievalTimeout));
        settings.setLiveMeetingDetailsRetrievalTimeout(values.getLong("liveMeetingDetailsRetrievalTimeout",
                settings.liveMeetingDetailsRetrievalTimeout));
        settings.setRoomUserDetailsRetrievalTimeout(values.getLong("roomUserDetailsRetrievalTimeout", settings.roomUserDetailsRetrievalTimeout));
        settings.setRoomSettingsRetrievalTimeout(values.getLong("roomSettingsRetrievalTimeout", settings.roomSettingsRetrievalTimeout));
        settings.setRoomDevicesRetrievalTimeout(values.getLong("roomDevicesRetrievalTimeout", settings.roomDevicesRetrievalTimeout));
        settings.setRoomRequestPageSize(values.getInt("roomRequestPageSize", settings.roomRequestPageSize));
        settings.setRoomMetricsPageSize(values.getInt("roomMetricsPageSize", settings.roomMetricsPageSize));
        settings.setLocationRequestPageSize(values.getInt("locationRequestPageSize", settings.locationRequestPageSize));
        settings.setExecutorServiceThreadCount(values.getInt("executorServiceThreadCount", settings.executorServiceThreadCount));
        settings.setMaxErrorLength(values.getInt("maxErrorLength", settings.maxErrorLength));
        settings.setMaxErrorCount(values.getInt("maxErrorCount", settings.maxErrorCount));
        return settings;
    }

    private static SettingDescriptor.Builder bool(String name, String label, boolean defaultValue) {
        return SettingDescriptor.builder(name, label).type(Type.BOOL).defaultValue(String.valueOf(defaultValue));
    }

    /** An advanced int setting with a lower bound. */
    private static SettingDescriptor.Builder number(String name, String label, long min, long defaultValue) {
        return SettingDescriptor.builder(name, label).type(Type.INT).min(min).defaultValue(String.valueOf(defaultValue)).advanced();
    }

    /**
     * What makes the connection unusable before any request, {@code null} when nothing does.
     */
    public String missingCredentials() {
        if (isBlank(accountId)) {
            return "Unable to log in using OAuth: no accountId provided";
        }
        if (isBlank(login)) {
            return "Unable to log in using OAuth: no clientId provided";
        }
        if (isBlank(password)) {
            return "Unable to log in using OAuth: no clientSecret provided";
        }
        return null;
    }

    /**
     * Cuts an error message to {@code maxErrorLength}, with "..." when cut; "N/A" for none.
     */
    public String limitError(String message) {
        if (message == null) {
            return "N/A";
        }
        return message.length() > maxErrorLength ? message.substring(0, maxErrorLength) + "..." : message;
    }

    public static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }

    private static Set<String> csv(String value) {
        if (isBlank(value)) {
            return Collections.emptySet();
        }
        Set<String> entries = Arrays.stream(value.split(",")).map(String::trim).filter(entry -> !entry.isEmpty())
                .collect(Collectors.toCollection(LinkedHashSet::new));
        return Collections.unmodifiableSet(entries);
    }

    /**
     * Retrieves {@code host}
     */
    public String getHost() {
        return host;
    }

    /**
     * Sets {@code host}
     */
    public void setHost(String host) {
        this.host = host;
    }

    /**
     * Retrieves {@code port}
     */
    public int getPort() {
        return port;
    }

    /**
     * Sets {@code port}
     */
    public void setPort(int port) {
        this.port = port;
    }

    /**
     * Retrieves {@code protocol}
     */
    public String getProtocol() {
        return protocol;
    }

    /**
     * Sets {@code protocol}
     */
    public void setProtocol(String protocol) {
        this.protocol = protocol;
    }

    /**
     * Retrieves {@code login}: the OAuth app's client id.
     */
    public String getLogin() {
        return login;
    }

    /**
     * Sets {@code login}
     */
    public void setLogin(String login) {
        this.login = login;
    }

    /**
     * Retrieves {@code password}: the OAuth app's client secret.
     */
    public String getPassword() {
        return password;
    }

    /**
     * Sets {@code password}
     */
    public void setPassword(String password) {
        this.password = password;
    }

    /**
     * Retrieves {@code accountId}
     */
    public String getAccountId() {
        return accountId;
    }

    /**
     * Sets {@code accountId}
     */
    public void setAccountId(String accountId) {
        this.accountId = accountId;
    }

    /**
     * Retrieves {@code zoomOAuthHostname}
     */
    public String getZoomOAuthHostname() {
        return zoomOAuthHostname;
    }

    /**
     * Sets {@code zoomOAuthHostname}
     */
    public void setZoomOAuthHostname(String zoomOAuthHostname) {
        this.zoomOAuthHostname = zoomOAuthHostname;
    }

    /**
     * Retrieves {@code webhookSecretToken}
     */
    public String getWebhookSecretToken() {
        return webhookSecretToken;
    }

    /**
     * Sets {@code webhookSecretToken}
     */
    public void setWebhookSecretToken(String webhookSecretToken) {
        this.webhookSecretToken = webhookSecretToken;
    }

    /**
     * Retrieves {@code includeRoomsMetrics}
     */
    public boolean isIncludeRoomsMetrics() {
        return includeRoomsMetrics;
    }

    /**
     * Sets {@code includeRoomsMetrics}
     */
    public void setIncludeRoomsMetrics(boolean includeRoomsMetrics) {
        this.includeRoomsMetrics = includeRoomsMetrics;
    }

    /**
     * Retrieves {@code includeRoomDevices}
     */
    public boolean isIncludeRoomDevices() {
        return includeRoomDevices;
    }

    /**
     * Sets {@code includeRoomDevices}
     */
    public void setIncludeRoomDevices(boolean includeRoomDevices) {
        this.includeRoomDevices = includeRoomDevices;
    }

    /**
     * Retrieves {@code includeRoomDevicesInCalls}
     */
    public boolean isIncludeRoomDevicesInCalls() {
        return includeRoomDevicesInCalls;
    }

    /**
     * Sets {@code includeRoomDevicesInCalls}
     */
    public void setIncludeRoomDevicesInCalls(boolean includeRoomDevicesInCalls) {
        this.includeRoomDevicesInCalls = includeRoomDevicesInCalls;
    }

    /**
     * Retrieves {@code displayLiveMeetingDetails}
     */
    public boolean isDisplayLiveMeetingDetails() {
        return displayLiveMeetingDetails;
    }

    /**
     * Sets {@code displayLiveMeetingDetails}
     */
    public void setDisplayLiveMeetingDetails(boolean displayLiveMeetingDetails) {
        this.displayLiveMeetingDetails = displayLiveMeetingDetails;
    }

    /**
     * Retrieves {@code displayRoomSettings}
     */
    public boolean isDisplayRoomSettings() {
        return displayRoomSettings;
    }

    /**
     * Sets {@code displayRoomSettings}
     */
    public void setDisplayRoomSettings(boolean displayRoomSettings) {
        this.displayRoomSettings = displayRoomSettings;
    }

    /**
     * Retrieves {@code displayAccountSettings}
     */
    public boolean isDisplayAccountSettings() {
        return displayAccountSettings;
    }

    /**
     * Sets {@code displayAccountSettings}
     */
    public void setDisplayAccountSettings(boolean displayAccountSettings) {
        this.displayAccountSettings = displayAccountSettings;
    }

    /**
     * Retrieves {@code excludePropertyGroups} as CSV.
     */
    public String getExcludePropertyGroups() {
        return String.join(",", excludePropertyGroups);
    }

    /**
     * Sets {@code excludePropertyGroups}: CSV of RoomUserDetails, RoomControlSettings, RoomDevices.
     */
    public void setExcludePropertyGroups(String excludePropertyGroups) {
        this.excludePropertyGroups = csv(excludePropertyGroups);
    }

    /**
     * Whether a room property group is collected.
     */
    public boolean includes(String propertyGroup) {
        return !excludePropertyGroups.contains(propertyGroup);
    }

    /**
     * Retrieves {@code zoomRoomLocations} as CSV.
     */
    public String getZoomRoomLocations() {
        return String.join(",", zoomRoomLocations);
    }

    /**
     * Sets {@code zoomRoomLocations}: CSV of location names, each matched whole.
     */
    public void setZoomRoomLocations(String zoomRoomLocations) {
        this.zoomRoomLocations = csv(zoomRoomLocations);
    }

    /**
     * The location names to filter the rooms by; empty for every room.
     */
    public Set<String> locationNames() {
        return zoomRoomLocations;
    }

    /**
     * Retrieves {@code zoomRoomTypes}
     */
    public String getZoomRoomTypes() {
        return zoomRoomTypes;
    }

    /**
     * Sets {@code zoomRoomTypes}
     */
    public void setZoomRoomTypes(String zoomRoomTypes) {
        this.zoomRoomTypes = isBlank(zoomRoomTypes) ? null : zoomRoomTypes.trim();
    }

    /**
     * Retrieves {@code roomRequestPageSize}: the page size of the rooms list and of the room devices.
     */
    public int getRoomRequestPageSize() {
        return roomRequestPageSize;
    }

    /**
     * Sets {@code roomRequestPageSize}
     */
    public void setRoomRequestPageSize(int roomRequestPageSize) {
        this.roomRequestPageSize = roomRequestPageSize;
    }

    /**
     * Retrieves {@code roomMetricsPageSize}
     */
    public int getRoomMetricsPageSize() {
        return roomMetricsPageSize;
    }

    /**
     * Sets {@code roomMetricsPageSize}
     */
    public void setRoomMetricsPageSize(int roomMetricsPageSize) {
        this.roomMetricsPageSize = roomMetricsPageSize;
    }

    /**
     * Retrieves {@code locationRequestPageSize}
     */
    public int getLocationRequestPageSize() {
        return locationRequestPageSize;
    }

    /**
     * Sets {@code locationRequestPageSize}
     */
    public void setLocationRequestPageSize(int locationRequestPageSize) {
        this.locationRequestPageSize = locationRequestPageSize;
    }

    /**
     * Retrieves {@code liveMeetingDetailsDailyRequestRateThreshold}
     */
    public int getLiveMeetingDetailsDailyRequestRateThreshold() {
        return liveMeetingDetailsDailyRequestRateThreshold;
    }

    /**
     * Sets {@code liveMeetingDetailsDailyRequestRateThreshold}; never below 5000.
     */
    public void setLiveMeetingDetailsDailyRequestRateThreshold(int liveMeetingDetailsDailyRequestRateThreshold) {
        this.liveMeetingDetailsDailyRequestRateThreshold = Math.max(MIN_LIVE_MEETING_THRESHOLD, liveMeetingDetailsDailyRequestRateThreshold);
    }

    /**
     * Retrieves {@code deviceMetaDataRetrievalTimeout}: the cooldown of the rooms list and the account settings, millis.
     */
    public long getDeviceMetaDataRetrievalTimeout() {
        return deviceMetaDataRetrievalTimeout;
    }

    /**
     * Sets {@code deviceMetaDataRetrievalTimeout}; never below 30 s.
     */
    public void setDeviceMetaDataRetrievalTimeout(long deviceMetaDataRetrievalTimeout) {
        this.deviceMetaDataRetrievalTimeout = Math.max(MIN_COOLDOWN_MS, deviceMetaDataRetrievalTimeout);
    }

    /**
     * Retrieves {@code metricsRetrievalTimeout}, millis.
     */
    public long getMetricsRetrievalTimeout() {
        return metricsRetrievalTimeout;
    }

    /**
     * Sets {@code metricsRetrievalTimeout}; never below 30 s.
     */
    public void setMetricsRetrievalTimeout(long metricsRetrievalTimeout) {
        this.metricsRetrievalTimeout = Math.max(MIN_COOLDOWN_MS, metricsRetrievalTimeout);
    }

    /**
     * Retrieves {@code liveMeetingDetailsRetrievalTimeout}, millis.
     */
    public long getLiveMeetingDetailsRetrievalTimeout() {
        return liveMeetingDetailsRetrievalTimeout;
    }

    /**
     * Sets {@code liveMeetingDetailsRetrievalTimeout}; no lower bound, as in the CommProxy adapter.
     */
    public void setLiveMeetingDetailsRetrievalTimeout(long liveMeetingDetailsRetrievalTimeout) {
        this.liveMeetingDetailsRetrievalTimeout = liveMeetingDetailsRetrievalTimeout;
    }

    /**
     * Retrieves {@code roomUserDetailsRetrievalTimeout}, millis.
     */
    public long getRoomUserDetailsRetrievalTimeout() {
        return roomUserDetailsRetrievalTimeout;
    }

    /**
     * Sets {@code roomUserDetailsRetrievalTimeout}; never below 30 s.
     */
    public void setRoomUserDetailsRetrievalTimeout(long roomUserDetailsRetrievalTimeout) {
        this.roomUserDetailsRetrievalTimeout = Math.max(MIN_COOLDOWN_MS, roomUserDetailsRetrievalTimeout);
    }

    /**
     * Retrieves {@code roomSettingsRetrievalTimeout}, millis.
     */
    public long getRoomSettingsRetrievalTimeout() {
        return roomSettingsRetrievalTimeout;
    }

    /**
     * Sets {@code roomSettingsRetrievalTimeout}; never below 30 s.
     */
    public void setRoomSettingsRetrievalTimeout(long roomSettingsRetrievalTimeout) {
        this.roomSettingsRetrievalTimeout = Math.max(MIN_COOLDOWN_MS, roomSettingsRetrievalTimeout);
    }

    /**
     * Retrieves {@code roomDevicesRetrievalTimeout}, millis.
     */
    public long getRoomDevicesRetrievalTimeout() {
        return roomDevicesRetrievalTimeout;
    }

    /**
     * Sets {@code roomDevicesRetrievalTimeout}; never below 30 s.
     */
    public void setRoomDevicesRetrievalTimeout(long roomDevicesRetrievalTimeout) {
        this.roomDevicesRetrievalTimeout = Math.max(MIN_COOLDOWN_MS, roomDevicesRetrievalTimeout);
    }

    /**
     * Retrieves {@code executorServiceThreadCount}: parallel room requests of one poll.
     */
    public int getExecutorServiceThreadCount() {
        return executorServiceThreadCount;
    }

    /**
     * Sets {@code executorServiceThreadCount}; 0 or less means 8, as in the CommProxy adapter.
     */
    public void setExecutorServiceThreadCount(int executorServiceThreadCount) {
        this.executorServiceThreadCount = executorServiceThreadCount > 0 ? executorServiceThreadCount : 8;
    }

    /**
     * Retrieves {@code maxErrorLength}
     */
    public int getMaxErrorLength() {
        return maxErrorLength;
    }

    /**
     * Sets {@code maxErrorLength}
     */
    public void setMaxErrorLength(int maxErrorLength) {
        this.maxErrorLength = maxErrorLength;
    }

    /**
     * Retrieves {@code maxErrorCount}: errors listed in the aggregator's Errors group.
     */
    public int getMaxErrorCount() {
        return maxErrorCount;
    }

    /**
     * Sets {@code maxErrorCount}
     */
    public void setMaxErrorCount(int maxErrorCount) {
        this.maxErrorCount = maxErrorCount;
    }
}
