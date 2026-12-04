/* Copyright (c) 2026 AVI-SPL Inc. All Rights Reserved. */
package com.avispl.symphony.dal.monitoring.zoom.webhook;

import java.time.Instant;
import java.time.format.DateTimeParseException;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * ZoomWebhookEvent
 * <p>
 * One Zoom webhook delivery, parsed.
 * <p>
 * Format as documented by Zoom (meeting.ended is the same, with the same {@code object} fields):
 *
 * <pre>
 * {"event":"meeting.started","event_ts":1626230691572,"payload":{"account_id":"...","object":{"id":"1234567890",
 *  "uuid":"...","host_id":"...","topic":"My Meeting","type":8,"start_time":"2021-07-13T21:44:51Z",
 *  "timezone":"America/Los_Angeles","duration":60}}}
 * </pre>
 *
 * The event names no room: the adapter matches {@code object.host_id} against the rooms' user ids, so only meetings
 * hosted by a room's own user are attributed to that room.
 * <p>
 * Zoom Room events ({@code zoomroom.alert}, {@code zoomroom.delayed_alert}, {@code zoomroom.created}, {@code .updated}, {@code .deleted}) name
 * the room in {@code object.id}:
 *
 * <pre>
 * {"event":"zoomroom.alert","event_ts":1626230691572,"payload":{"account_id":"...","object":{"id":"...","room_name":"Board Room",
 *  "issue":"Zoom room is offline","alert_time":"2021-07-13T21:44:50Z","component":"Zoom Room","alert_kind":"Triggered"}}}
 * </pre>
 * <p>
 * {@code endpoint.url_validation} (Zoom's URL challenge) is recognised; {@link ZoomWebhookReceiver} answers it in the reply to Zoom's POST.
 * <p>
 * Bodies are untrusted internet input: parsed as a plain JSON tree only (no type information, no binding to classes).
 *
 * @param type what the event is about
 * @param rawType Zoom's {@code event} name
 * @param hostId {@code object.host_id}: the meeting host's user id, or {@code null}
 * @param objectId {@code object.id}: the meeting id of meeting events, the room's id (its room id or its user id) of zoomroom events
 * @param participantUserId {@code object.participant}'s user id for participant events, or {@code null}
 * @param occurredAt vendor event time, or {@code null} when absent / unparseable
 * @param plainToken {@code payload.plainToken} of the URL challenge, empty for other events
 * @author Symphony Dev Team
 * @since 0.1.0
 */
public record ZoomWebhookEvent(Type type, String rawType, String hostId, String objectId, String participantUserId, Instant occurredAt,
        String plainToken) {

    public enum Type {
        MEETING_STARTED, MEETING_ENDED, PARTICIPANT_JOINED, PARTICIPANT_LEFT, URL_VALIDATION,
        /** zoomroom.alert or zoomroom.delayed_alert: the same payload, the delayed one five minutes later */
        ROOM_ALERT, ROOM_CREATED, ROOM_UPDATED, ROOM_DELETED, UNKNOWN
    }

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /**
     * @param body raw delivery body
     * @return the parsed event
     * @throws IllegalArgumentException if the body is not a JSON object
     */
    public static ZoomWebhookEvent parse(String body) {
        JsonNode root;
        try {
            root = MAPPER.readTree(body == null ? "" : body);
        } catch (Exception e) {
            throw new IllegalArgumentException("not JSON: " + e.getMessage(), e);
        }
        if (root == null || !root.isObject()) {
            throw new IllegalArgumentException("not a JSON object");
        }
        String rawType = text(root, "event");
        Type type = switch (rawType) {
            case "meeting.started" -> Type.MEETING_STARTED;
            case "meeting.ended" -> Type.MEETING_ENDED;
            case "meeting.participant_joined" -> Type.PARTICIPANT_JOINED;
            case "meeting.participant_left" -> Type.PARTICIPANT_LEFT;
            case "endpoint.url_validation" -> Type.URL_VALIDATION;
            case "zoomroom.alert", "zoomroom.delayed_alert" -> Type.ROOM_ALERT;
            case "zoomroom.created" -> Type.ROOM_CREATED;
            case "zoomroom.updated" -> Type.ROOM_UPDATED;
            case "zoomroom.deleted" -> Type.ROOM_DELETED;
            case null, default -> Type.UNKNOWN;
        };
        JsonNode object = root.path("payload").path("object");

        JsonNode eventTs = root.get("event_ts");
        Instant occurredAt = eventTs != null && eventTs.isNumber() && eventTs.canConvertToLong() ? Instant.ofEpochMilli(eventTs.asLong())
                : instant(text(object, type == Type.MEETING_ENDED ? "end_time" : "start_time"));
        JsonNode participant = object.path("participant");
        // shortcut: participant_user_id, else id, per Zoom's docs; confirm against a live event which one carries the room's user id
        String participantUserId = text(participant, "participant_user_id");
        if (participantUserId == null || participantUserId.isEmpty()) {
            participantUserId = text(participant, "id");
        }
        return new ZoomWebhookEvent(type, rawType, text(object, "host_id"), text(object, "id"), participantUserId, occurredAt,
                root.path("payload").path("plainToken").asText());
    }

    /**
     * The meeting's id: {@code object.id} of a meeting event.
     */
    public String meetingId() {
        return objectId;
    }

    private static String text(JsonNode node, String field) {
        JsonNode v = node == null ? null : node.get(field);
        return v == null || v.isNull() || !v.isValueNode() ? null : v.asText();
    }

    private static Instant instant(String iso) {
        if (iso == null) {
            return null;
        }
        try {
            return Instant.parse(iso);
        } catch (DateTimeParseException e) {
            return null;
        }
    }
}
