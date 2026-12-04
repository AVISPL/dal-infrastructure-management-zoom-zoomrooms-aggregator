/* Copyright (c) 2026 AVI-SPL Inc. All Rights Reserved. */
package com.avispl.symphony.dal.monitoring.zoom.webhook;

import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;

import com.avispl.symphony.api.dal.cloud.WebhookReply;
import com.avispl.symphony.api.dal.cloud.WebhookRequest;
import com.avispl.symphony.dal.monitoring.zoom.ConnectionSettings;
import com.avispl.symphony.dal.monitoring.zoom.state.CachedResponse;
import com.avispl.symphony.dal.monitoring.zoom.state.InCallOverride;
import com.avispl.symphony.dal.monitoring.zoom.state.JoinedMeeting;
import com.avispl.symphony.dal.monitoring.zoom.state.ZoomAccountState;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * ZoomWebhookReceiver
 * <p>
 * Judges one Zoom webhook request and notes what it tells, for the next poll of the rooms it names. A request not signed with the
 * webhook secret token (or too old) is refused; {@code endpoint.url_validation} is answered with the HMAC of its plainToken. Rooms are
 * found through the cached rooms list (a meeting's room by its user id, a zoomroom event's by its room id or user id); an event about
 * no known room is accepted and dropped.
 * <ul>
 * <li>meeting.started / ended, participant_joined / left: the room's inCall, timed by the event, is kept for the room's next poll; an
 * event older than the room's kept one is dropped (out-of-order delivery);</li>
 * <li>zoomroom.alert / delayed_alert / updated: the room is polled;</li>
 * <li>zoomroom.created / deleted: the inventory changed; a deleted known room is polled too.</li>
 * </ul>
 * Writes only the {@code override:} and {@code joined:} keys of the account cache; a redelivered event writes the same values again.
 *
 * @author Mykola.Matsishin / Symphony Dev Team<br>
 * Created on 2026-12-04
 * @since 1.2.10
 */
public class ZoomWebhookReceiver {

    private static final Log logger = LogFactory.getLog(ZoomWebhookReceiver.class);
    private static final ObjectMapper JSON = new ObjectMapper();

    private final ConnectionSettings settings;
    private final ZoomAccountState state;

    public ZoomWebhookReceiver(ConnectionSettings settings, ZoomAccountState state) {
        this.settings = settings;
        this.state = state;
    }

    /**
     * Never throws: a request that cannot be judged gets 500.
     */
    public WebhookReply receive(WebhookRequest request) {
        try {
            return judge(request);
        } catch (Exception e) {
            logger.error("Zoom webhook request could not be judged", e);
            return WebhookReply.reject(500, "the adapter could not judge the request");
        }
    }

    private WebhookReply judge(WebhookRequest request) throws Exception {
        String secret = settings.getWebhookSecretToken();
        if (ConnectionSettings.isBlank(secret)) {
            return WebhookReply.reject(401, "no webhook secret token configured");
        }
        if (!ZoomWebhookSignature.valid(secret, request.getHeaders().get("x-zm-request-timestamp"), request.getBody(),
                request.getHeaders().get("x-zm-signature"), Instant.now())) {
            return WebhookReply.reject(401, "invalid or stale x-zm-signature");
        }
        ZoomWebhookEvent event;
        try {
            event = ZoomWebhookEvent.parse(request.getBody());
        } catch (IllegalArgumentException e) {
            // it would never parse on redelivery either: accepted, so Zoom stops sending it
            logger.warn("Zoom webhook request skipped: " + e.getMessage());
            return WebhookReply.accept();
        }
        if (event.getType() == ZoomWebhookEvent.Type.URL_VALIDATION) {
            String plainToken = JSON.readTree(request.getBody()).path("payload").path("plainToken").asText();
            ObjectNode answer = JSON.createObjectNode();
            answer.put("plainToken", plainToken);
            answer.put("encryptedToken", ZoomWebhookSignature.hmacHex(secret, plainToken));
            return WebhookReply.answer(200, "application/json", answer.toString());
        }
        long at = event.getOccurredAt() != null ? event.getOccurredAt().toEpochMilli()
                : request.getReceivedAt() != null ? request.getReceivedAt().getTime() : System.currentTimeMillis();
        Rooms rooms = new Rooms(state.read(ZoomAccountState.ROOMS, CachedResponse.class));
        Set<String> poll = new LinkedHashSet<>();
        boolean inventoryChanged = false;
        switch (event.getType()) {
            case MEETING_STARTED -> inCall(rooms.byUser(event.getHostId()), true, at, poll);
            case MEETING_ENDED -> {
                inCall(rooms.byUser(event.getHostId()), false, at, poll);
                endJoinedMeeting(rooms, event.getMeetingId(), at, poll);
            }
            case PARTICIPANT_JOINED -> participant(rooms.byUser(event.getParticipantUserId()), event.getMeetingId(), true, at, poll);
            case PARTICIPANT_LEFT -> participant(rooms.byUser(event.getParticipantUserId()), event.getMeetingId(), false, at, poll);
            case ROOM_ALERT, ROOM_UPDATED -> addRoom(rooms.byRoomOrUser(event.getObjectId()), poll);
            case ROOM_CREATED -> inventoryChanged = true;
            case ROOM_DELETED -> {
                inventoryChanged = true;
                addRoom(rooms.byRoomOrUser(event.getObjectId()), poll);
            }
            default -> logger.info("Zoom webhook event " + event.getRawType() + " ignored");
        }
        return WebhookReply.accept(poll, inventoryChanged);
    }

    private void participant(String roomId, String meetingId, boolean joined, long at, Set<String> poll) {
        if (roomId == null) {
            return;
        }
        if (joined && meetingId != null) {
            state.write(ZoomAccountState.joined(roomId), new JoinedMeeting(meetingId, at));
        } else {
            state.evict(ZoomAccountState.joined(roomId));
        }
        inCall(roomId, joined, at, poll);
    }

    /**
     * Ends the call of every room that joined the meeting that just ended.
     */
    private void endJoinedMeeting(Rooms rooms, String meetingId, long at, Set<String> poll) {
        if (meetingId == null) {
            return;
        }
        for (String roomId : rooms.ids()) {
            JoinedMeeting joined = state.read(ZoomAccountState.joined(roomId), JoinedMeeting.class);
            if (joined != null && meetingId.equals(joined.meetingId())) {
                state.evict(ZoomAccountState.joined(roomId));
                inCall(roomId, false, at, poll);
            }
        }
    }

    private void inCall(String roomId, boolean inCall, long at, Set<String> poll) {
        if (roomId == null) {
            return;
        }
        String key = ZoomAccountState.override(roomId);
        InCallOverride current = state.read(key, InCallOverride.class);
        if (current != null && current.at() > at) {
            logger.info(String.format("Zoom webhook event for room %s is older than the room's last event, skipped", roomId));
            return;
        }
        state.write(key, new InCallOverride(inCall, at));
        poll.add(roomId);
    }

    private static void addRoom(String roomId, Set<String> poll) {
        if (roomId != null) {
            poll.add(roomId);
        }
    }

    /**
     * The cached rooms list as lookups; empty until a poll has listed the rooms.
     */
    private static final class Rooms {

        private final Map<String, String> roomByUser = new HashMap<>();

        Rooms(CachedResponse rooms) {
            if (rooms != null && rooms.body() != null) {
                for (JsonNode room : rooms.body()) {
                    roomByUser.put(room.path("id").asText(), room.path("room_id").asText());
                }
            }
        }

        String byUser(String userId) {
            return userId == null ? null : roomByUser.get(userId);
        }

        String byRoomOrUser(String id) {
            if (id == null) {
                return null;
            }
            return roomByUser.containsValue(id) ? id : roomByUser.get(id);
        }

        Iterable<String> ids() {
            return roomByUser.values();
        }
    }
}
