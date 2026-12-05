/* Copyright (c) 2026 AVI-SPL Inc. All Rights Reserved. */
package com.avispl.symphony.dal.monitoring.zoom.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadLocalRandom;

import javax.security.auth.login.FailedLoginException;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestTemplate;

import com.avispl.symphony.api.dal.error.CommandFailureException;
import com.avispl.symphony.dal.monitoring.zoom.ConnectionSettings;
import com.avispl.symphony.dal.monitoring.zoom.InMemoryMapCacheRepository;
import com.avispl.symphony.dal.monitoring.zoom.TestResources;
import com.avispl.symphony.dal.monitoring.zoom.TestSettings;
import com.avispl.symphony.dal.monitoring.zoom.state.AccessToken;
import com.avispl.symphony.dal.monitoring.zoom.state.ZoomAccountState;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

/**
 * ZoomApiClientTest
 *
 * @author Mykola.Matsishin / Symphony Dev Team<br>
 * Created on 2026-12-04
 * @since 0.1.0
 */
class ZoomApiClientTest {

    private HttpServer server;
    // one thread per request, as Zoom answers parallel requests in parallel
    private final ExecutorService serverThreads = Executors.newCachedThreadPool();
    private final Map<String, Deque<String[]>> answers = new ConcurrentHashMap<>();
    private final List<String> requests = new CopyOnWriteArrayList<>();
    private final List<String> bearers = new CopyOnWriteArrayList<>();
    private final InMemoryMapCacheRepository cache = new InMemoryMapCacheRepository();
    private final TestResources resources = new TestResources();
    private ConnectionSettings settings;
    private ZoomAccountState state;
    private ZoomApiClient client;

    @BeforeEach
    void setUp() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(serverThreads);
        server.createContext("/", this::answer);
        server.start();
        String port = String.valueOf(server.getAddress().getPort());
        settings = TestSettings.withCredentials("protocol", "http", "host", "127.0.0.1", "port", port, "zoomOAuthHostname", "127.0.0.1:" + port);
        state = new ZoomAccountState(cache);
        client = new ZoomApiClient(settings, state, resources.shared(CloseableHttpClient.class));
        client.init();
    }

    @AfterEach
    void tearDown() {
        client.destroy();
        server.stop(0);
        serverThreads.shutdownNow();
        resources.close();
    }

    @Test
    void get_shouldRequestOneTokenAndShareItThroughTheCache_whenTwoClientsCallInTurn() throws Exception {
        String token = UUID.randomUUID().toString();
        answer("/oauth/token", 200, "{\"access_token\":\"" + token + "\",\"expires_in\":3600}");
        answer("/v2/users/u1", 200, "{\"id\":\"u1\"}");
        answer("/v2/users/u1", 200, "{\"id\":\"u1\"}");
        ZoomApiClient other = new ZoomApiClient(settings, new ZoomAccountState(cache), resources.shared(CloseableHttpClient.class));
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
        ZoomApiClient hosted = new ZoomApiClient(settings, state, resources.shared(CloseableHttpClient.class)) {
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
    void get_shouldRefuseTheLoginAfterOneRequestWithoutRenewingTheToken_whenZoomAnswers401() {
        state.write(ZoomAccountState.TOKEN, AccessToken.issued("revoked", System.currentTimeMillis(), 3600));
        answer("/v2/rooms", 401, "{}");
        answer("/oauth/token", 200, "{\"access_token\":\"fresh\",\"expires_in\":3600}");
        answer("/v2/rooms", 200, "{\"rooms\":[]}");

        assertThrows(FailedLoginException.class, () -> client.get("rooms"));

        assertEquals(List.of("GET /v2/rooms"), requests, "the feeder renews the token, on the calling thread");
    }

    @Test
    void renewToken_shouldReplaceTheTokenTheClientHolds() throws Exception {
        state.write(ZoomAccountState.TOKEN, AccessToken.issued("revoked", System.currentTimeMillis(), 3600));
        String fresh = UUID.randomUUID().toString();
        answer("/oauth/token", 200, "{\"access_token\":\"" + fresh + "\",\"expires_in\":3600}");
        answer("/v2/rooms", 200, "{\"rooms\":[]}");
        client.token();

        client.renewToken();
        client.get("rooms");

        assertEquals(List.of("Bearer " + fresh), bearers);
        assertEquals(fresh, state.read(ZoomAccountState.TOKEN, AccessToken.class).value());
    }

    @Test
    void token_shouldKeepATokenPastHalfItsLife_whenTheClientRenewsOnlyAfterARefusal() throws Exception {
        String held = UUID.randomUUID().toString();
        state.write(ZoomAccountState.TOKEN, new AccessToken(held, System.currentTimeMillis() - 3_000_000, System.currentTimeMillis() + 600_000));
        answer("/oauth/token", 200, "{\"access_token\":\"" + UUID.randomUUID() + "\",\"expires_in\":3600}");
        answer("/v2/rooms", 200, "{\"rooms\":[]}");
        client.renewOnlyAfterRefusal();

        client.token();
        client.get("rooms");

        assertEquals(List.of("GET /v2/rooms"), requests, "no renewal for a token past half its life");
        assertEquals(List.of("Bearer " + held), bearers);
    }

    @Test
    void get_shouldKeepTheTokenInTheAccountCacheUntilItExpires() throws Exception {
        // never 1500 to 1509 s: the old fixed lifetime, five default cycles, is 1500 s
        int expiresIn = 1_600 + ThreadLocalRandom.current().nextInt(2_000);
        answer("/oauth/token", 200, "{\"access_token\":\"" + UUID.randomUUID() + "\",\"expires_in\":" + expiresIn + "}");
        answer("/v2/rooms", 200, "{\"rooms\":[]}");

        client.get("rooms");

        Duration lifetime = cache.lifetime(ZoomAccountState.TOKEN);
        assertTrue(lifetime.compareTo(Duration.ofSeconds(expiresIn)) <= 0 && lifetime.compareTo(Duration.ofSeconds(expiresIn - 10)) > 0,
                lifetime.toString());
    }

    @Test
    void get_shouldKeepTheTokenAMillisecond_whenItHasAlreadyExpired() throws Exception {
        answer("/oauth/token", 200, "{\"access_token\":\"" + UUID.randomUUID() + "\",\"expires_in\":0}");
        answer("/v2/rooms", 200, "{\"rooms\":[]}");

        client.get("rooms");

        assertEquals(Duration.ofMillis(1), cache.lifetime(ZoomAccountState.TOKEN));
    }

    @Test
    void destroy_shouldLeaveTheHostsHttpClientOpen_forTheNextCall() throws Exception {
        givenToken();
        answer("/v2/rooms", 200, "{\"rooms\":[]}");

        client.destroy();
        ZoomApiClient next = new ZoomApiClient(settings, state, resources.shared(CloseableHttpClient.class));
        next.init();

        assertTrue(next.get("rooms").has("rooms"));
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
    void get_shouldReturnAPerSecond429AfterOneRequest_whenZoomAnswersIt() {
        givenToken();
        answer("/v2/rooms", 429, "{}", "X-RateLimit-Type", "QPS");
        answer("/v2/rooms", 200, "{\"rooms\":[]}");

        RateLimitedException limited = assertThrows(RateLimitedException.class, () -> client.get("rooms"));

        assertTrue(limited.isPerSecond());
        assertEquals(ApiUsage.Category.MEDIUM, limited.getCategory());
        assertEquals(429, limited.getStatusCode());
        assertEquals(List.of("GET /v2/rooms"), requests);
    }

    @Test
    void get_shouldTellA429IsNotPerSecond_whenItsTypeIsADailyLimit() {
        givenToken();
        answer("/v2/users/u1", 429, "{}", "X-RateLimit-Type", "Daily-limit");

        RateLimitedException limited = assertThrows(RateLimitedException.class, () -> client.get("users/u1"));

        assertFalse(limited.isPerSecond());
        assertEquals(ApiUsage.Category.LIGHT, limited.getCategory());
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

        ArrayNode rooms = client.getAll("rooms?page_size=1", "rooms");

        assertEquals(2, rooms.size());
        assertEquals("b", rooms.get(1).path("room_id").asText());
        assertTrue(requests.stream().anyMatch(request -> request.contains("next_page_token=p2")));
    }

    @Test
    void usage_shouldCountTheRequestsByCategory() throws Exception {
        givenToken();
        String roomId = UUID.randomUUID().toString();
        answer("/v2/users/u1", 200, "{}");
        answer("/v2/users/u2", 200, "{}");
        answer("/v2/rooms/" + roomId + "/devices", 200, "{}");
        answer("/v2/metrics/zoomrooms", 200, "{}");
        answer("/v2/metrics/zoomrooms/" + roomId, 200, "{}");

        client.get("users/u1");
        client.get("users/u2");
        client.get("rooms/" + roomId + "/devices");
        client.get("metrics/zoomrooms?page_size=300");
        client.get("metrics/zoomrooms/" + roomId);

        ApiUsage usage = client.usage();
        assertEquals(2, usage.requests(ApiUsage.Category.LIGHT));
        assertEquals(1, usage.requests(ApiUsage.Category.MEDIUM));
        assertEquals(1, usage.requests(ApiUsage.Category.RESOURCE_INTENSIVE));
        assertEquals(1, usage.requests(ApiUsage.Category.HEAVY));
        assertEquals(0, usage.requests(ApiUsage.Category.TOKEN));
    }

    @Test
    void usage_shouldCountA429_whenZoomAnswersIt() throws Exception {
        givenToken();
        answer("/v2/rooms", 429, "{}");

        assertThrows(RateLimitedException.class, () -> client.get("rooms"));

        ApiUsage.CategoryUsage medium = client.usage().categories().get(ApiUsage.Category.MEDIUM);
        assertEquals(1, medium.requests());
        assertEquals(1, medium.rateLimited());
    }

    @Test
    void usage_shouldKeepTheRateLimitHeadersOfTheLastResponse_forItsCategory() throws Exception {
        givenToken();
        String remaining = String.valueOf(System.nanoTime() % 60_000);
        answer("/v2/metrics/zoomrooms", 200, "{}", "X-RateLimit-Remaining", "1");
        answer("/v2/metrics/zoomrooms", 200, "{}", "X-RateLimit-Category", "Resource-intensive", "X-RateLimit-Type", "Daily-limit",
                "X-RateLimit-Limit", "60000", "X-RateLimit-Remaining", remaining);
        answer("/v2/rooms", 200, "{}");

        client.get("metrics/zoomrooms?page_size=300");
        client.get("metrics/zoomrooms?page_size=300");
        client.get("rooms");

        ApiUsage usage = client.usage();
        assertEquals(new ApiUsage.RateLimitHeaders("Resource-intensive", "Daily-limit", "60000", remaining, null),
                usage.categories().get(ApiUsage.Category.RESOURCE_INTENSIVE).headers());
        assertEquals(new ApiUsage.RateLimitHeaders(null, null, null, null, null), usage.categories().get(ApiUsage.Category.MEDIUM).headers());
    }

    @Test
    void usage_shouldKeepEachHeaderAlreadySeen_whenALaterResponseOfTheCategoryLacksIt() throws Exception {
        givenToken();
        String remaining = String.valueOf(System.nanoTime() % 60_000);
        answer("/v2/rooms", 200, "{}", "X-RateLimit-Category", "Medium", "X-RateLimit-Type", "QPS", "X-RateLimit-Limit", "30",
                "X-RateLimit-Remaining", "29");
        answer("/v2/rooms", 200, "{}", "X-RateLimit-Remaining", remaining);
        answer("/v2/rooms", 200, "{}");

        client.get("rooms");
        client.get("rooms");
        client.get("rooms");

        assertEquals(new ApiUsage.RateLimitHeaders("Medium", "QPS", "30", remaining, null),
                client.usage().categories().get(ApiUsage.Category.MEDIUM).headers());
    }

    @Test
    void usage_shouldKeepTheLowestDashboardRemainder_whenAHigherOneArrivesLast() throws Exception {
        // parallel live-meeting responses arrive in any order: Zoom counted 998 before 999 here
        givenToken();
        answer("/v2/metrics/zoomrooms", 200, "{}", "X-RateLimit-Remaining", "1000");
        answer("/v2/metrics/zoomrooms/r1", 200, "{}", "X-RateLimit-Remaining", "998");
        answer("/v2/metrics/zoomrooms/r2", 200, "{}", "X-RateLimit-Remaining", "999");
        answer("/v2/users/u1", 200, "{}", "X-RateLimit-Remaining", "5");

        client.get("metrics/zoomrooms?page_size=300");
        client.get("metrics/zoomrooms/r1");
        client.get("metrics/zoomrooms/r2");
        client.get("users/u1");

        assertEquals(998, client.usage().lowestDashboardRemaining().intValue(), "only Dashboard responses count");
    }

    @Test
    void usage_shouldCountTheTokenRequestAsToken_notAsMedium() throws Exception {
        answer("/oauth/token", 200, "{\"access_token\":\"" + UUID.randomUUID() + "\",\"expires_in\":3600}");
        answer("/v2/rooms", 200, "{\"rooms\":[]}");

        client.get("rooms");

        ApiUsage usage = client.usage();
        assertEquals(1, usage.requests(ApiUsage.Category.TOKEN));
        assertEquals(1, usage.requests(ApiUsage.Category.MEDIUM));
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
