/* Copyright (c) 2026 AVI-SPL Inc. All Rights Reserved. */
package com.avispl.symphony.dal.monitoring.zoom.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

import javax.security.auth.login.FailedLoginException;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestTemplate;

import com.avispl.symphony.api.dal.error.CommandFailureException;
import com.avispl.symphony.dal.monitoring.zoom.ConnectionSettings;
import com.avispl.symphony.dal.monitoring.zoom.InMemoryMapCacheRepository;
import com.avispl.symphony.dal.monitoring.zoom.state.AccessToken;
import com.avispl.symphony.dal.monitoring.zoom.state.ZoomAccountState;
import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

/**
 * ZoomApiClientTest
 *
 * @author Mykola.Matsishin / Symphony Dev Team<br>
 * Created on 2026-12-04
 * @since 1.2.10
 */
class ZoomApiClientTest {

    private HttpServer server;
    private final Map<String, Deque<String[]>> answers = new ConcurrentHashMap<>();
    private final List<String> requests = new CopyOnWriteArrayList<>();
    private final List<String> bearers = new CopyOnWriteArrayList<>();
    private final InMemoryMapCacheRepository cache = new InMemoryMapCacheRepository();
    private ConnectionSettings settings;
    private ZoomAccountState state;
    private ZoomApiClient client;

    @BeforeEach
    void setUp() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::answer);
        server.start();
        settings = new ConnectionSettings();
        settings.setProtocol("http");
        settings.setHost("127.0.0.1");
        settings.setPort(server.getAddress().getPort());
        settings.setZoomOAuthHostname("127.0.0.1:" + server.getAddress().getPort());
        settings.setAccountId(UUID.randomUUID().toString());
        settings.setLogin(UUID.randomUUID().toString());
        settings.setPassword(UUID.randomUUID().toString());
        state = new ZoomAccountState(cache, settings.getAccountId(), settings.getLogin());
        client = new ZoomApiClient(settings, state);
        client.init();
    }

    @AfterEach
    void tearDown() {
        client.destroy();
        server.stop(0);
    }

    @Test
    void get_shouldRequestOneTokenAndShareItThroughTheCache_whenTwoClientsCallInTurn() throws Exception {
        String token = UUID.randomUUID().toString();
        answer("/oauth/token", 200, "{\"access_token\":\"" + token + "\",\"expires_in\":3600}");
        answer("/v2/users/u1", 200, "{\"id\":\"u1\"}");
        answer("/v2/users/u1", 200, "{\"id\":\"u1\"}");
        ZoomApiClient other = new ZoomApiClient(settings, new ZoomAccountState(cache, settings.getAccountId(), settings.getLogin()));
        other.init();

        client.get("users/u1");
        other.get("users/u1");
        other.destroy();

        assertEquals(1, requests.stream().filter(request -> request.startsWith("POST /oauth/token")).count());
        assertEquals(2, bearers.stream().filter(("Bearer " + token)::equals).count());
    }

    @Test
    void get_shouldReadTheBody_whenTheRestTemplateHasNoJackson2Converter() throws Exception {
        // the host runs Spring 7, whose RestTemplate converts JSON with Jackson 3 and cannot make a Jackson 2 JsonNode
        ZoomApiClient hosted = new ZoomApiClient(settings, state) {
            @Override
            protected synchronized RestTemplate obtainRestTemplate() {
                RestTemplate template = super.obtainRestTemplate();
                template.getMessageConverters().removeIf(converter -> converter.getClass().getSimpleName().contains("Jackson"));
                return template;
            }
        };
        hosted.init();
        givenToken();
        String id = UUID.randomUUID().toString();
        answer("/v2/rooms", 200, "{\"rooms\":[{\"id\":\"" + id + "\"}]}");

        JsonNode rooms = hosted.get("rooms");
        hosted.destroy();

        assertEquals(id, rooms.path("rooms").path(0).path("id").asText());
    }

    @Test
    void get_shouldRenewTheTokenOnce_whenZoomAnswers401() throws Exception {
        state.write(ZoomAccountState.TOKEN, AccessToken.issued("revoked", System.currentTimeMillis(), 3600));
        answer("/v2/rooms", 401, "{}");
        answer("/oauth/token", 200, "{\"access_token\":\"fresh\",\"expires_in\":3600}");
        answer("/v2/rooms", 200, "{\"rooms\":[]}");

        JsonNode rooms = client.get("rooms");

        assertTrue(rooms.has("rooms"));
        assertEquals("Bearer fresh", bearers.get(bearers.size() - 1));
        assertEquals("fresh", state.read(ZoomAccountState.TOKEN, AccessToken.class).value());
    }

    @Test
    void get_shouldFailTheLogin_whenZoomStillAnswers401AfterRenewal() {
        state.write(ZoomAccountState.TOKEN, AccessToken.issued("revoked", System.currentTimeMillis(), 3600));
        answer("/v2/rooms", 401, "{}");
        answer("/oauth/token", 200, "{\"access_token\":\"fresh\",\"expires_in\":3600}");
        answer("/v2/rooms", 401, "{}");

        assertThrows(FailedLoginException.class, () -> client.get("rooms"));
    }

    @Test
    void get_shouldFailTheLogin_whenTheTokenIsRefused() {
        answer("/oauth/token", 400, "{\"reason\":\"Invalid client_id or client_secret\"}");

        assertThrows(FailedLoginException.class, () -> client.get("rooms"));
    }

    @Test
    void get_shouldAnswerNothing_whenZoomAnswers404() throws Exception {
        givenToken();
        answer("/v2/users/gone", 404, "{}");

        assertNull(client.get("users/gone"));
    }

    @Test
    void get_shouldRetryAPerSecondLimit_whenNotMetrics() throws Exception {
        givenToken();
        answer("/v2/rooms", 429, "{}");
        answer("/v2/rooms", 200, "{\"rooms\":[]}");

        assertTrue(client.get("rooms").has("rooms"));
    }

    @Test
    void get_shouldNotRetryAndShouldRecordTheBlock_whenMetricsAnswer429() {
        givenToken();
        answer("/v2/metrics/zoomrooms", 429, "{}", "Retry-After", "120", "X-RateLimit-Remaining", "0");

        CommandFailureException failure = assertThrows(CommandFailureException.class, () -> client.get("metrics/zoomrooms?page_size=300"));

        assertEquals(429, failure.getStatusCode());
        assertEquals(1, requests.stream().filter(request -> request.contains("/v2/metrics")).count());
        assertEquals(0, client.metricsLimit().remaining().intValue());
        assertTrue(client.metricsLimit().isBlocked(System.currentTimeMillis() + 60_000));
    }

    @Test
    void get_shouldRecordTheDailyRemainder_whenMetricsAnswer() throws Exception {
        givenToken();
        answer("/v2/metrics/zoomrooms", 200, "{\"zoom_rooms\":[]}", "X-RateLimit-Remaining", "4321");

        client.get("metrics/zoomrooms?page_size=300");

        assertEquals(4321, client.metricsLimit().remaining().intValue());
    }

    @Test
    void getAll_shouldFollowTheNextPageToken() throws Exception {
        givenToken();
        answer("/v2/rooms", 200, "{\"rooms\":[{\"room_id\":\"a\"}],\"next_page_token\":\"p2\"}");
        answer("/v2/rooms", 200, "{\"rooms\":[{\"room_id\":\"b\"}],\"next_page_token\":\"\"}");

        List<JsonNode> rooms = client.getAll("rooms?page_size=1", "rooms");

        assertEquals(2, rooms.size());
        assertEquals("b", rooms.get(1).path("room_id").asText());
        assertTrue(requests.stream().anyMatch(request -> request.contains("next_page_token=p2")));
    }

    private void givenToken() {
        state.write(ZoomAccountState.TOKEN, AccessToken.issued(UUID.randomUUID().toString(), System.currentTimeMillis(), 3600));
    }

    private void answer(String path, int status, String body, String... headers) {
        String[] answer = new String[2 + headers.length];
        answer[0] = String.valueOf(status);
        answer[1] = body;
        System.arraycopy(headers, 0, answer, 2, headers.length);
        answers.computeIfAbsent(path, key -> new ArrayDeque<>()).add(answer);
    }

    private void answer(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        requests.add(exchange.getRequestMethod() + " " + exchange.getRequestURI());
        String bearer = exchange.getRequestHeaders().getFirst("Authorization");
        if (bearer != null && bearer.startsWith("Bearer")) {
            bearers.add(bearer);
        }
        Deque<String[]> queue = answers.get(path);
        String[] answer = queue == null || queue.isEmpty() ? new String[] {"500", "{}"} : queue.poll();
        for (int i = 2; i + 1 < answer.length; i += 2) {
            exchange.getResponseHeaders().add(answer[i], answer[i + 1]);
        }
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        byte[] bytes = answer[1].getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(Integer.parseInt(answer[0]), bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }
}
