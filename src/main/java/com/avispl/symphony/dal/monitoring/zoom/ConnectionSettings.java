/* Copyright (c) 2026 AVI-SPL Inc. All Rights Reserved. */
package com.avispl.symphony.dal.monitoring.zoom;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import com.avispl.symphony.api.dal.cloud.AdapterSettings;
import com.avispl.symphony.api.dal.cloud.SettingDescriptor;
import com.avispl.symphony.api.dal.cloud.SettingDescriptor.Type;

/**
 * ConnectionSettings
 * <p>
 * The settings of one Zoom account connection. A setting is declared once, in {@link #descriptors()}: the form the host shows, the
 * default of a missing value and the lower bound a value is raised to all come from its descriptor. Same names, meanings and lower
 * bounds as the CommProxy adapter; the cooldowns default longer, because the host polls about once a minute.
 *
 * @author Mykola.Matsishin / Symphony Dev Team<br>
 * Created on 2026-12-04
 * @since 0.1.0
 */
public final class ConnectionSettings {

    /** Shortest cooldown a setting accepts, as in the CommProxy adapter. */
    static final long MIN_COOLDOWN_MS = 30_000L;

    /** Lowest metrics budget a live meeting details request may leave, as in the CommProxy adapter. */
    static final int MIN_LIVE_MEETING_THRESHOLD = 5000;

    private static final String USER_DETAILS_GROUP = "RoomUserDetails";
    private static final String ROOM_DEVICES_GROUP = "RoomDevices";
    private static final String CONTROL_SETTINGS_GROUP = "RoomControlSettings";

    private static final List<SettingDescriptor> DESCRIPTORS = List.of(
            SettingDescriptor.builder("accountId", "Zoom account ID").required()
                    .hint("Server-to-Server OAuth app → App credentials → Account ID.").build(),
            SettingDescriptor.builder("login", "Client ID").required().build(),
            SettingDescriptor.builder("password", "Client secret").type(Type.SECRET).required().build(),
            SettingDescriptor.builder("webhookSecretToken", "Webhook secret token").type(Type.SECRET).required()
                    .hint("Event Subscription → Secret Token. Zoom signs every webhook with it; unsigned requests are refused.").build(),
            SettingDescriptor.builder("host", "Zoom API host").required().defaultValue("api.zoom.us").endpoint().build(),
            SettingDescriptor.builder("protocol", "Protocol").type(Type.ENUM).options("https", "http").required().defaultValue("https").endpoint()
                    .advanced().build(),
            SettingDescriptor.builder("port", "Port").type(Type.INT).min(1).max(65535).required().defaultValue("443").endpoint().advanced().build(),
            bool("includeRoomsMetrics", "Room metrics (status, camera, microphone)", true)
                    .hint("Uses Zoom's dashboard API; turn off to save its daily limit and rely on webhooks for meetings.").build(),
            bool("includeRoomDevices", "Room devices (controllers, scheduling displays)", false)
                    .hint("Devices of the rooms that are in Symphony: add the room first, then Discover devices offers its devices.").build(),
            bool("includeRoomDevicesInCalls", "Room devices follow the room's in-call status", false).advanced().build(),
            bool("displayLiveMeetingDetails", "Live meeting details", false).advanced().build(),
            number("liveMeetingDetailsDailyRequestRateThreshold", "Daily limit for live meeting details requests", MIN_LIVE_MEETING_THRESHOLD,
                    MIN_LIVE_MEETING_THRESHOLD)
                    .hint("Live meeting details stop while fewer dashboard requests than this remain for the day.").build(),
            bool("displayRoomSettings", "Room settings (meeting and alert, with controls)", false).advanced().build(),
            bool("displayAccountSettings", "Account settings (meeting and alert, with controls)", false).advanced().build(),
            SettingDescriptor.builder("excludePropertyGroups", "Leave out room property groups")
                    .hint("Comma-separated: " + USER_DETAILS_GROUP + ", " + CONTROL_SETTINGS_GROUP + ", " + ROOM_DEVICES_GROUP + ".").advanced().build(),
            number("deviceMetaDataRetrievalTimeout", "Rooms list and account settings refresh, ms", MIN_COOLDOWN_MS,
                    Duration.ofMinutes(5).toMillis()).build(),
            number("metricsRetrievalTimeout", "Room metrics refresh, ms", MIN_COOLDOWN_MS, Duration.ofMinutes(1).toMillis()).build(),
            number("liveMeetingDetailsRetrievalTimeout", "Live meeting details refresh, ms", 0, Duration.ofMinutes(1).toMillis()).build(),
            number("roomUserDetailsRetrievalTimeout", "Room user details refresh, ms", MIN_COOLDOWN_MS, Duration.ofHours(1).toMillis()).build(),
            number("roomSettingsRetrievalTimeout", "Room settings refresh, ms", MIN_COOLDOWN_MS, Duration.ofHours(1).toMillis()).build(),
            number("roomDevicesRetrievalTimeout", "Room devices refresh, ms", MIN_COOLDOWN_MS, Duration.ofMinutes(10).toMillis()).build(),
            number("roomRequestPageSize", "Rooms and room devices page size", 1, 300).max(300).build(),
            number("roomMetricsPageSize", "Room metrics page size", 1, 300).max(300).build(),
            number("locationRequestPageSize", "Locations page size", 1, 300).max(300).build(),
            number("executorServiceThreadCount", "Parallel room requests", 1, 8)
                    .hint("Zoom allows about 20 requests a second on the Light and Medium limits.").build(),
            number("maxErrorLength", "Longest error shown", 1, 300).build(),
            number("maxErrorCount", "Errors listed on the aggregator", 0, 10).build(),
            SettingDescriptor.builder("zoomRoomLocations", "Only rooms in these locations")
                    .hint("Comma-separated location names; empty = all rooms.").advanced().build(),
            SettingDescriptor.builder("zoomRoomTypes", "Only these room types").hint("Comma-separated; empty = all.").advanced().build(),
            SettingDescriptor.builder("zoomOAuthHostname", "Zoom OAuth host").defaultValue("zoom.us").endpoint().advanced().build());

    private static final Map<String, SettingDescriptor> BY_NAME = DESCRIPTORS.stream()
            .collect(Collectors.toMap(SettingDescriptor::getName, Function.identity()));

    private final AdapterSettings values;
    private final Set<String> excludedGroups;
    private final Set<String> locationNames;

    /**
     * @param values the host's values; a missing one keeps its described default
     * @throws IllegalArgumentException if a number or a flag does not parse; the message names the setting
     */
    public ConnectionSettings(AdapterSettings values) {
        this.values = values;
        this.excludedGroups = values.getSet("excludePropertyGroups");
        this.locationNames = values.getSet("zoomRoomLocations");
        for (SettingDescriptor setting : DESCRIPTORS) {
            if (setting.getType() == Type.INT) {
                number(setting.getName());
            } else if (setting.getType() == Type.BOOL) {
                flag(setting.getName());
            }
        }
    }

    /**
     * The connection form, in the order it is shown.
     */
    public static List<SettingDescriptor> descriptors() {
        return DESCRIPTORS;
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
        if (getAccountId() == null) {
            return "Unable to log in using OAuth: no accountId provided";
        }
        if (getLogin() == null) {
            return "Unable to log in using OAuth: no clientId provided";
        }
        if (getPassword() == null) {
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
        int maxLength = (int) number("maxErrorLength");
        return message.length() > maxLength ? message.substring(0, maxLength) + "..." : message;
    }

    public String getHost() {
        return text("host");
    }

    public int getPort() {
        return (int) number("port");
    }

    public String getProtocol() {
        return text("protocol");
    }

    /**
     * The OAuth app's client id.
     */
    public String getLogin() {
        return text("login");
    }

    /**
     * The OAuth app's client secret.
     */
    public String getPassword() {
        return text("password");
    }

    public String getAccountId() {
        return text("accountId");
    }

    public String getZoomOAuthHostname() {
        return text("zoomOAuthHostname");
    }

    public String getWebhookSecretToken() {
        return text("webhookSecretToken");
    }

    public boolean isIncludeRoomsMetrics() {
        return flag("includeRoomsMetrics");
    }

    /**
     * Whether the room devices are reported as devices of their own.
     */
    public boolean isIncludeRoomDevices() {
        return flag("includeRoomDevices");
    }

    public boolean isIncludeRoomDevicesInCalls() {
        return flag("includeRoomDevicesInCalls");
    }

    public boolean isDisplayLiveMeetingDetails() {
        return flag("displayLiveMeetingDetails");
    }

    public boolean isDisplayAccountSettings() {
        return flag("displayAccountSettings");
    }

    /**
     * Whether a room's user details are requested and shown.
     */
    public boolean collectsUserDetails() {
        return !excludedGroups.contains(USER_DETAILS_GROUP);
    }

    /**
     * Whether a room shows the counts of its devices (the RoomDevices group).
     */
    public boolean showsRoomDevicesGroup() {
        return !excludedGroups.contains(ROOM_DEVICES_GROUP);
    }

    /**
     * Whether a room's devices are requested: for the RoomDevices group or to report them as devices.
     */
    public boolean collectsRoomDevices() {
        return showsRoomDevicesGroup() || isIncludeRoomDevices();
    }

    /**
     * Whether a room's meeting and alert settings are requested and shown, with their controls.
     */
    public boolean collectsRoomSettings() {
        return flag("displayRoomSettings") && !excludedGroups.contains(CONTROL_SETTINGS_GROUP);
    }

    /**
     * The location names to filter the rooms by, each matched whole; empty for every room.
     */
    public Set<String> locationNames() {
        return locationNames;
    }

    /**
     * The room types to filter the rooms by, as Zoom's {@code type} parameter takes them; {@code null} for every type.
     */
    public String getZoomRoomTypes() {
        return text("zoomRoomTypes");
    }

    /**
     * The page size of the rooms list and of the room devices.
     */
    public long getRoomRequestPageSize() {
        return number("roomRequestPageSize");
    }

    public long getRoomMetricsPageSize() {
        return number("roomMetricsPageSize");
    }

    public long getLocationRequestPageSize() {
        return number("locationRequestPageSize");
    }

    public long getLiveMeetingDetailsDailyRequestRateThreshold() {
        return number("liveMeetingDetailsDailyRequestRateThreshold");
    }

    /**
     * The cooldown of the rooms list and the account settings, millis.
     */
    public long getDeviceMetaDataRetrievalTimeout() {
        return number("deviceMetaDataRetrievalTimeout");
    }

    public long getMetricsRetrievalTimeout() {
        return number("metricsRetrievalTimeout");
    }

    public long getLiveMeetingDetailsRetrievalTimeout() {
        return number("liveMeetingDetailsRetrievalTimeout");
    }

    public long getRoomUserDetailsRetrievalTimeout() {
        return number("roomUserDetailsRetrievalTimeout");
    }

    public long getRoomSettingsRetrievalTimeout() {
        return number("roomSettingsRetrievalTimeout");
    }

    public long getRoomDevicesRetrievalTimeout() {
        return number("roomDevicesRetrievalTimeout");
    }

    /**
     * Parallel room requests of one poll.
     */
    public int getExecutorServiceThreadCount() {
        return (int) number("executorServiceThreadCount");
    }

    /**
     * Errors listed in the aggregator's Errors group.
     */
    public long getMaxErrorCount() {
        return number("maxErrorCount");
    }

    private String text(String name) {
        return values.getString(name, BY_NAME.get(name).getDefaultValue());
    }

    private boolean flag(String name) {
        return values.getBoolean(name, Boolean.parseBoolean(BY_NAME.get(name).getDefaultValue()));
    }

    /** The value, or the described default; raised to the described minimum. */
    private long number(String name) {
        SettingDescriptor setting = BY_NAME.get(name);
        long value = values.getLong(name, Long.parseLong(setting.getDefaultValue()));
        return setting.getMin() == null ? value : Math.max(setting.getMin(), value);
    }
}
