/* Copyright (c) 2026 AVI-SPL Inc. All Rights Reserved. */
package com.avispl.symphony.dal.monitoring.zoom;

import java.time.Duration;
import java.util.List;
import java.util.Set;

import com.avispl.symphony.api.dal.cloud.AdapterSettings;
import com.avispl.symphony.api.dal.cloud.SettingDescriptor;
import com.avispl.symphony.api.dal.cloud.SettingDescriptor.Type;

/**
 * ConnectionSettings
 * <p>
 * The Zoom connection's form and what Zoom's settings mean together. {@link #descriptors()} is the form the host shows; a value is read
 * by its setting's name ({@link #getLong}, {@link #getBoolean}…), with the default and the bounds of its descriptor, as
 * {@link AdapterSettings} gives it. What takes more than one setting to answer has a method here. Same names, meanings and lower bounds
 * as the CommProxy adapter; the cooldowns default longer, because the host polls about once a minute.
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
            number("deviceMetaDataRetrievalTimeout", "Rooms list refresh, ms", MIN_COOLDOWN_MS, Duration.ofMinutes(1).toMillis()).build(),
            number("metricsRetrievalTimeout", "Room metrics refresh, ms", MIN_COOLDOWN_MS, Duration.ofMinutes(5).toMillis()).build(),
            number("liveMeetingDetailsRetrievalTimeout", "Live meeting details refresh, ms", 0, Duration.ofMinutes(1).toMillis()).build(),
            number("roomUserDetailsRetrievalTimeout", "Room user details refresh, ms", MIN_COOLDOWN_MS, Duration.ofHours(1).toMillis()).build(),
            number("roomSettingsRetrievalTimeout", "Room and account settings refresh, ms", MIN_COOLDOWN_MS, Duration.ofHours(1).toMillis()).build(),
            number("roomDevicesRetrievalTimeout", "Room devices refresh, ms", MIN_COOLDOWN_MS, Duration.ofMinutes(10).toMillis()).build(),
            number("roomRequestPageSize", "Rooms and room devices page size", 1, 300).max(300).build(),
            number("roomMetricsPageSize", "Room metrics page size", 1, 300).max(300).build(),
            number("locationRequestPageSize", "Locations page size", 1, 300).max(300).build(),
            number("maxErrorLength", "Longest error shown", 1, 300).build(),
            number("maxErrorCount", "Errors listed on the aggregator", 0, 10).build(),
            SettingDescriptor.builder("zoomRoomLocations", "Only rooms in these locations")
                    .hint("Comma-separated location names; empty = all rooms.").advanced().build(),
            SettingDescriptor.builder("zoomRoomTypes", "Only these room types").hint("Comma-separated; empty = all.").advanced().build(),
            SettingDescriptor.builder("zoomOAuthHostname", "Zoom OAuth host").defaultValue("zoom.us").endpoint().advanced().build());

    private final AdapterSettings values;
    private final Set<String> excludedGroups;

    public ConnectionSettings(AdapterSettings values) {
        this.values = values;
        this.excludedGroups = values.getSet("excludePropertyGroups");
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

    public String getString(String name) {
        return values.getString(name);
    }

    /**
     * A hash of the values of every setting but the secrets.
     */
    public int fingerprint() {
        return DESCRIPTORS.stream().filter(descriptor -> descriptor.getType() != Type.SECRET)
                .map(descriptor -> descriptor.getName() + "=" + values.getString(descriptor.getName())).toList().hashCode();
    }

    public long getLong(String name) {
        return values.getLong(name);
    }

    public int getInt(String name) {
        return values.getInt(name);
    }

    public boolean getBoolean(String name) {
        return values.getBoolean(name);
    }

    public Set<String> getSet(String name) {
        return values.getSet(name);
    }

    public boolean isIncludeRoomsMetrics() {
        return getBoolean("includeRoomsMetrics");
    }

    /**
     * Whether the room devices are reported as devices of their own.
     */
    public boolean isIncludeRoomDevices() {
        return getBoolean("includeRoomDevices");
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
        return getBoolean("displayRoomSettings") && !excludedGroups.contains(CONTROL_SETTINGS_GROUP);
    }

    /**
     * What makes the connection unusable before any request, {@code null} when nothing does.
     */
    public String missingCredentials() {
        if (getString("accountId") == null) {
            return "Unable to log in using OAuth: no accountId provided";
        }
        if (getString("login") == null) {
            return "Unable to log in using OAuth: no clientId provided";
        }
        if (getString("password") == null) {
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
        int maxLength = getInt("maxErrorLength");
        return message.length() > maxLength ? message.substring(0, maxLength) + "..." : message;
    }
}
