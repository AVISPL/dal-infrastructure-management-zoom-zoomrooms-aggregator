/* Copyright (c) 2026 AVI-SPL Inc. All Rights Reserved. */
package com.avispl.symphony.dal.monitoring.zoom.mapping;

import com.avispl.symphony.dal.monitoring.zoom.state.CachedResponse;
import com.avispl.symphony.dal.monitoring.zoom.state.InCallOverride;
import com.avispl.symphony.dal.monitoring.zoom.state.MetricsLimit;
import com.fasterxml.jackson.databind.JsonNode;

/**
 * RoomData
 * <p>
 * The cached Zoom responses about one room that {@link RoomMapper} turns into devices. Every part but {@link #room} may be {@code null}:
 * not collected (switched off, excluded) or not cached yet.
 *
 * @author Mykola.Matsishin / Symphony Dev Team<br>
 * Created on 2026-12-04
 * @since 1.2.10
 */
public final class RoomData {

    /** The room's entry of the rooms list. */
    JsonNode room;
    /** When the rooms list came. */
    long roomsAt;
    /** The room's entry of the rooms metrics. */
    JsonNode metric;
    /** When the rooms metrics came. */
    Long metricsAt;
    /** {@code users/{roomUserId}}. */
    CachedResponse user;
    /** {@code rooms/{roomId}/devices}: an array of the room's devices. */
    CachedResponse devices;
    /** {@code rooms/{roomId}/settings}: an object with the {@code meeting} and {@code alert} setting types. */
    CachedResponse settings;
    /** {@code metrics/zoomrooms/{roomId}}. */
    CachedResponse live;
    /** The room's inCall from a meeting webhook. */
    InCallOverride override;
    /** The Dashboard API budget, for the live meeting details threshold. */
    MetricsLimit metricsLimit;

    /**
     * @param room the room's entry of the rooms list
     * @param roomsAt when the rooms list came
     */
    public RoomData(JsonNode room, long roomsAt) {
        this.room = room;
        this.roomsAt = roomsAt;
    }

    /**
     * Retrieves {@code room}
     */
    public JsonNode roomJson() {
        return room;
    }

    /**
     * Retrieves {@code metricsAt}
     */
    public Long metricsAt() {
        return metricsAt;
    }

    /**
     * Retrieves {@code metricsLimit}
     */
    public MetricsLimit metricsLimit() {
        return metricsLimit;
    }

    /**
     * Retrieves {@code user}
     */
    public CachedResponse userResponse() {
        return user;
    }

    /**
     * Retrieves {@code devices}
     */
    public CachedResponse devicesResponse() {
        return devices;
    }

    /**
     * Retrieves {@code settings}
     */
    public CachedResponse settingsResponse() {
        return settings;
    }

    /**
     * Sets the room's metrics entry and when the metrics came.
     */
    public RoomData metric(JsonNode metric, Long metricsAt) {
        this.metric = metric;
        this.metricsAt = metricsAt;
        return this;
    }

    /**
     * Sets the room's user details response.
     */
    public RoomData user(CachedResponse user) {
        this.user = user;
        return this;
    }

    /**
     * Sets the room's devices response.
     */
    public RoomData devices(CachedResponse devices) {
        this.devices = devices;
        return this;
    }

    /**
     * Sets the room's settings response.
     */
    public RoomData settings(CachedResponse settings) {
        this.settings = settings;
        return this;
    }

    /**
     * Sets the room's live meeting response.
     */
    public RoomData live(CachedResponse live) {
        this.live = live;
        return this;
    }

    /**
     * Sets the room's webhook inCall.
     */
    public RoomData override(InCallOverride override) {
        this.override = override;
        return this;
    }

    /**
     * Sets the Dashboard API budget.
     */
    public RoomData metricsLimit(MetricsLimit metricsLimit) {
        this.metricsLimit = metricsLimit;
        return this;
    }
}
