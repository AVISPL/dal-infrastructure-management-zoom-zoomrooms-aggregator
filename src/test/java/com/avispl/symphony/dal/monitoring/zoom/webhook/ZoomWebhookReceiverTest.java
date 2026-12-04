/* Copyright (c) 2026 AVI-SPL Inc. All Rights Reserved. */
package com.avispl.symphony.dal.monitoring.zoom.webhook;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.avispl.symphony.api.dal.cloud.WebhookReply;
import com.avispl.symphony.api.dal.cloud.WebhookRequest;
import com.avispl.symphony.dal.monitoring.zoom.ConnectionSettings;
import com.avispl.symphony.dal.monitoring.zoom.InMemoryMapCacheRepository;
import com.avispl.symphony.dal.monitoring.zoom.state.CachedResponse;
import com.avispl.symphony.dal.monitoring.zoom.state.InCallOverride;
import com.avispl.symphony.dal.monitoring.zoom.state.ZoomAccountState;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * ZoomWebhookReceiverTest
 *
 * @author Mykola.Matsishin / Symphony Dev Team<br>
 * Created on 2026-12-04
 * @since 1.2.10
 */
class ZoomWebhookReceiverTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    private final InMemoryMapCacheRepository cache = new InMemoryMapCacheRepository();
    private final ConnectionSettings settings = new ConnectionSettings();
    private final String secret = UUID.randomUUID().toString();
    private final String roomId = UUID.randomUUID().toString();
    private final String userId = UUID.randomUUID().toString();
    private ZoomAccountState state;

    @BeforeEach
    void setUp() throws Exception {
        settings.setAccountId(UUID.randomUUID().toString());
        settings.setLogin(UUID.randomUUID().toString());
        settings.setWebhookSecretToken(secret);
        state = new ZoomAccountState(cache, settings.getAccountId(), settings.getLogin());
        state.write(ZoomAccountState.ROOMS, new CachedResponse(1L, Long.MAX_VALUE,
                JSON.readTree("[{\"room_id\":\"" + roomId + "\",\"id\":\"" + userId + "\"}]")));
    }

    @Test
    void receive_shouldRefuse_whenNoSecretIsConfigured() {
        settings.setWebhookSecretToken(null);

        assertEquals(401, receiver().receive(signed(meeting("meeting.started", userId, "m1", System.currentTimeMillis()))).getStatus());
    }

    @Test
    void receive_shouldRefuse_whenTheSignatureIsWrong() {
        Map<String, String> headers = new HashMap<>();
        headers.put("x-zm-request-timestamp", String.valueOf(System.currentTimeMillis() / 1000));
        headers.put("x-zm-signature", "v0=" + UUID.randomUUID());

        assertEquals(401, receiver().receive(new WebhookRequest(headers, "{}", new Date())).getStatus());
    }

    @Test
    void receive_shouldAnswerZoomsUrlChallenge_withTheHmacOfItsToken() throws Exception {
        String plainToken = UUID.randomUUID().toString();

        WebhookReply reply = receiver().receive(signed("{\"event\":\"endpoint.url_validation\",\"payload\":{\"plainToken\":\"" + plainToken + "\"}}"));

        assertEquals(200, reply.getStatus());
        assertEquals(ZoomWebhookSignature.hmacHex(secret, plainToken), JSON.readTree(reply.getBody()).path("encryptedToken").asText());
        assertTrue(reply.getPoll().isEmpty());
    }

    @Test
    void receive_shouldKeepTheRoomsInCallAndAskToPollIt_whenItsUserStartsAMeeting() {
        long at = System.currentTimeMillis() - 1_000;

        WebhookReply reply = receiver().receive(signed(meeting("meeting.started", userId, "m1", at)));

        assertEquals(202, reply.getStatus());
        assertEquals(Collections.singleton(roomId), reply.getPoll());
        InCallOverride override = state.read(ZoomAccountState.override(roomId), InCallOverride.class);
        assertTrue(override.inCall());
        assertEquals(at, override.at());
    }

    @Test
    void receive_shouldDropTheEvent_whenItIsOlderThanTheRoomsLastOne() {
        long at = System.currentTimeMillis();
        receiver().receive(signed(meeting("meeting.ended", userId, "m1", at)));

        WebhookReply reply = receiver().receive(signed(meeting("meeting.started", userId, "m1", at - 1_000)));

        assertTrue(reply.getPoll().isEmpty());
        assertFalse(state.read(ZoomAccountState.override(roomId), InCallOverride.class).inCall());
    }

    @Test
    void receive_shouldEndTheCallOfARoomThatJoinedTheMeeting_whenTheMeetingEnds() {
        long at = System.currentTimeMillis() - 2_000;
        receiver().receive(signed(participant("meeting.participant_joined", userId, "m9", at)));

        WebhookReply reply = receiver().receive(signed(meeting("meeting.ended", UUID.randomUUID().toString(), "m9", at + 1_000)));

        assertEquals(Collections.singleton(roomId), reply.getPoll());
        assertFalse(state.read(ZoomAccountState.override(roomId), InCallOverride.class).inCall());
        assertNull(state.read(ZoomAccountState.joined(roomId), Object.class));
    }

    @Test
    void receive_shouldAcceptAndPollNothing_whenTheMeetingIsNotHostedByAKnownRoom() {
        WebhookReply reply = receiver().receive(signed(meeting("meeting.started", UUID.randomUUID().toString(), "m1", System.currentTimeMillis())));

        assertEquals(202, reply.getStatus());
        assertTrue(reply.getPoll().isEmpty());
    }

    @Test
    void receive_shouldAskToPollTheRoom_whenAZoomRoomAlertNamesItByRoomOrUserId() {
        assertEquals(Collections.singleton(roomId), receiver().receive(signed(roomEvent("zoomroom.alert", roomId))).getPoll());
        assertEquals(Collections.singleton(roomId), receiver().receive(signed(roomEvent("zoomroom.updated", userId))).getPoll());
    }

    @Test
    void receive_shouldTellTheInventoryChanged_whenARoomIsCreated() {
        WebhookReply reply = receiver().receive(signed(roomEvent("zoomroom.created", UUID.randomUUID().toString())));

        assertTrue(reply.isInventoryChanged());
        assertTrue(reply.getPoll().isEmpty());
    }

    @Test
    void receive_shouldAcceptAndDrop_whenTheSignedBodyIsNotJson() {
        WebhookReply reply = receiver().receive(signed("not json"));

        assertEquals(202, reply.getStatus());
        assertTrue(reply.getPoll().isEmpty());
    }

    @Test
    void receive_shouldWriteOnlyItsOwnKeys() {
        receiver().receive(signed(participant("meeting.participant_joined", userId, "m1", System.currentTimeMillis())));

        assertTrue(cache.entries().keySet().stream().allMatch(key -> key.endsWith(":" + ZoomAccountState.ROOMS)
                || key.contains(":override:") || key.contains(":joined:")), cache.entries().keySet().toString());
    }

    private ZoomWebhookReceiver receiver() {
        return new ZoomWebhookReceiver(settings, new ZoomAccountState(cache, settings.getAccountId(), settings.getLogin()));
    }

    private WebhookRequest signed(String body) {
        String timestamp = String.valueOf(System.currentTimeMillis() / 1000);
        Map<String, String> headers = new HashMap<>();
        headers.put("X-Zm-Request-Timestamp", timestamp);
        headers.put("X-Zm-Signature", "v0=" + ZoomWebhookSignature.hmacHex(secret, "v0:" + timestamp + ":" + body));
        return new WebhookRequest(headers, body, new Date());
    }

    private static String meeting(String event, String hostId, String meetingId, long at) {
        return "{\"event\":\"" + event + "\",\"event_ts\":" + at + ",\"payload\":{\"object\":{\"id\":\"" + meetingId + "\",\"host_id\":\""
                + hostId + "\"}}}";
    }

    private static String participant(String event, String participantUserId, String meetingId, long at) {
        return "{\"event\":\"" + event + "\",\"event_ts\":" + at + ",\"payload\":{\"object\":{\"id\":\"" + meetingId + "\",\"host_id\":\"h\","
                + "\"participant\":{\"participant_user_id\":\"" + participantUserId + "\"}}}}";
    }

    private static String roomEvent(String event, String objectId) {
        return "{\"event\":\"" + event + "\",\"event_ts\":" + System.currentTimeMillis() + ",\"payload\":{\"object\":{\"id\":\"" + objectId + "\"}}}";
    }
}
