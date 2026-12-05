/* Copyright (c) 2026 AVI-SPL Inc. All Rights Reserved. */
package com.avispl.symphony.dal.monitoring.zoom.api;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.EnumMap;
import java.util.Map;
import java.util.concurrent.Callable;

import javax.security.auth.login.FailedLoginException;

import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.http.client.HttpComponentsClientHttpRequestFactory;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.RestTemplate;

import com.avispl.symphony.api.dal.error.CommandFailureException;
import com.avispl.symphony.api.dal.error.ResourceNotReachableException;
import com.avispl.symphony.dal.communicator.RestCommunicator;
import com.avispl.symphony.dal.monitoring.zoom.ConnectionSettings;
import com.avispl.symphony.dal.monitoring.zoom.state.AccessToken;
import com.avispl.symphony.dal.monitoring.zoom.state.MetricsLimit;
import com.avispl.symphony.dal.monitoring.zoom.state.ZoomAccountState;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * ZoomApiClient
 * <p>
 * {@link ZoomApi} over {@link RestCommunicator}: Server-to-Server OAuth with the token shared through the account cache, and the Dashboard API
 * budget read from the metrics responses. A request is sent once: a 429 and a refused login come back as they are, the feeder decides what
 * comes next. It counts what it sends, see {@link #usage()}. Requests go through the host's shared HTTP client, which this class never
 * closes.
 *
 * @author Mykola.Matsishin / Symphony Dev Team<br>
 * Created on 2026-12-04
 * @since 0.1.0
 */
public class ZoomApiClient extends RestCommunicator implements ZoomApi {

    private static final String OAUTH_PATH = "oauth/token";
    private static final String RATE_LIMIT_REMAINING = "X-RateLimit-Remaining";
    private static final String RATE_LIMIT_TYPE = "X-RateLimit-Type";
    private static final ObjectMapper JSON = new ObjectMapper();

    private final ConnectionSettings settings;
    private final ZoomAccountState state;
    private final ClientHttpRequestInterceptor metricsBudget = (request, body, execution) -> {
        long started = System.nanoTime();
        ClientHttpResponse response = null;
        try {
            response = execution.execute(request, body);
        } finally {
            recordUsage(ApiUsage.Category.of(request.getURI().getPath()), System.nanoTime() - started, response);
        }
        if (request.getURI().getPath().contains("metrics")) {
            recordMetricsLimit(response.getHeaders().getFirst(RATE_LIMIT_REMAINING), response.getStatusCode().value(),
                    response.getHeaders().getFirst(HttpHeaders.RETRY_AFTER));
        }
        return response;
    };
    private AccessToken token;
    /** Whether a token held is kept until Zoom refuses it, rather than renewed half-way through its life; set before the first request. */
    private boolean renewOnlyAfterRefusal;
    private volatile MetricsLimit metricsLimit;
    // written by every thread that sends a request; usage and networkNanos are guarded by usage, not by this object, whose lock a token
    // renewal holds for the length of its request
    private final Map<ApiUsage.Category, ApiUsage.CategoryUsage> usage = new EnumMap<>(ApiUsage.Category.class);
    private long networkNanos;
    private Integer lowestDashboardRemaining;
    private final CloseableHttpClient httpClient;
    private RestTemplate restTemplate;

    /**
     * Call {@code init()} before the first request and {@code destroy()} when done.
     *
     * @param httpClient the host's shared client, see {@link #obtainRestTemplate()}; {@code null} fails
     */
    public ZoomApiClient(ConnectionSettings settings, ZoomAccountState state, CloseableHttpClient httpClient) {
        if (httpClient == null) {
            // an adapter-owned client is what the host's shared one replaces
            throw new IllegalStateException("The host lends no shared CloseableHttpClient; the Zoom adapter sends requests only through it");
        }
        this.settings = settings;
        this.state = state;
        this.httpClient = httpClient;
        setHost(settings.getString("host"));
        setPort(settings.getInt("port"));
        setProtocol(settings.getString("protocol"));
        setLogin(settings.getString("login"));
        setPassword(settings.getString("password"));
        setBaseUri("v2");
    }

    @Override
    public JsonNode get(String path) throws Exception {
        try {
            // the body as text, parsed here: the host's RestTemplate may convert JSON with Jackson 3, which cannot make this JsonNode
            String body = request(path, () -> doGet(path, String.class));
            return body == null || body.isEmpty() ? null : JSON.readTree(body);
        } catch (CommandFailureException e) {
            if (e.getStatusCode() == 404) {
                return null;
            }
            throw e;
        }
    }

    @Override
    public void patch(String path, Object body) throws Exception {
        request(path, () -> doPatch(path, body, String.class));
    }

    /**
     * One request, sent once: a 401 or 403 is a refused login, a 429 a {@link RateLimitedException}.
     */
    private String request(String path, Callable<String> call) throws Exception {
        try {
            return call.call();
        } catch (CommandFailureException e) {
            int code = e.getStatusCode();
            if (code == 401 || code == 403) {
                throw unauthorized(path, e);
            }
            if (code == 429) {
                throw new RateLimitedException(e, ApiUsage.Category.of(path), perSecond(e));
            }
            throw e;
        }
    }

    private static boolean perSecond(CommandFailureException e) {
        return e.getCause() instanceof HttpStatusCodeException http && http.getResponseHeaders() != null
                && "QPS".equalsIgnoreCase(http.getResponseHeaders().getFirst(RATE_LIMIT_TYPE));
    }

    @Override
    public MetricsLimit metricsLimit() {
        return metricsLimit;
    }

    /**
     * Counted when the request goes through the HTTP client, the OAuth token request included; the network time ends when the response
     * headers arrive, before the body is read.
     */
    @Override
    public ApiUsage usage() {
        synchronized (usage) {
            return new ApiUsage(usage, networkNanos / 1_000_000, lowestDashboardRemaining);
        }
    }

    @Override
    protected void authenticate() {
        // the bearer token is added per request, see putExtraRequestHeaders
    }

    /**
     * A RestTemplate on the host's shared client, whose automatic retries are off. RestCommunicator's own client keeps HttpClient 5's
     * default strategy, which waits out a 429's Retry-After inside the request: for Zoom's daily metrics limit that is until midnight UTC.
     * Whether to ask again is the feeder's business.
     */
    @Override
    protected synchronized RestTemplate obtainRestTemplate() {
        if (restTemplate == null) {
            restTemplate = new RestTemplate(new HttpComponentsClientHttpRequestFactory(httpClient));
            restTemplate.getInterceptors().add(metricsBudget);
        }
        return restTemplate;
    }

    @Override
    protected HttpHeaders putExtraRequestHeaders(HttpMethod httpMethod, String uri, HttpHeaders headers) throws Exception {
        headers.add("Content-Type", "application/json");
        if (uri.contains(OAUTH_PATH)) {
            String pair = settings.getString("login") + ":" + settings.getString("password");
            headers.add("Authorization", "Basic " + Base64.getEncoder().encodeToString(pair.getBytes(StandardCharsets.UTF_8)));
        } else {
            headers.add("Authorization", "Bearer " + bearer());
        }
        return super.putExtraRequestHeaders(httpMethod, uri, headers);
    }

    /**
     * The token held. A token held is never renewed here: requests run on the host's work pool, and the token is the calling thread's to
     * renew. One obtained by {@link #token()} stays valid for the rest of the call, as it is fresh for the first half of its life, unless
     * the call renews {@link #renewOnlyAfterRefusal() only after a refusal}: then the refusal of an expired one renews it.
     */
    private synchronized String bearer() throws Exception {
        if (token == null) {
            // a request made without token() first is on the calling thread
            token();
        }
        return token.value();
    }

    @Override
    public synchronized void token() throws Exception {
        if (token == null) {
            token = state.read(ZoomAccountState.TOKEN, AccessToken.class);
        }
        if (token == null || !renewOnlyAfterRefusal && !token.isFresh(System.currentTimeMillis())) {
            renewToken();
        }
    }

    /**
     * Keeps a held token, even past half its life, until Zoom refuses it: a batch call leaves the renewal to the account-level call, which
     * runs first in every tick, so the token key keeps one writer except after a refusal.
     */
    public synchronized void renewOnlyAfterRefusal() {
        renewOnlyAfterRefusal = true;
    }

    @Override
    public synchronized void renewToken() throws Exception {
        String missing = settings.missingCredentials();
        if (missing != null) {
            throw new FailedLoginException(missing);
        }
        String url = String.format("%s://%s/%s?grant_type=account_credentials&account_id=%s", settings.getString("protocol"),
                settings.getString("zoomOAuthHostname"), OAUTH_PATH, settings.getString("accountId"));
        long issuedAt = System.currentTimeMillis();
        Authorization response;
        try {
            response = doPost(url, null, Authorization.class);
        } catch (ResourceNotReachableException e) {
            throw e;
        } catch (Exception e) {
            String code = e instanceof CommandFailureException failure ? " with code " + failure.getStatusCode() : "";
            FailedLoginException failed = new FailedLoginException("Authorization failed" + code + ": " + e.getMessage());
            failed.initCause(e);
            throw failed;
        }
        if (response == null || response.accessToken() == null || response.accessToken().isEmpty()) {
            throw new FailedLoginException(String.format("Failed to retrieve an OAuth access token for account with id %s. Please check client "
                    + "data or OAuth application settings.", settings.getString("accountId")));
        }
        token = AccessToken.issued(response.accessToken(), issuedAt, response.expiresIn() == null ? 3600 : response.expiresIn());
        // the cache refuses a lifetime that is not positive
        state.write(ZoomAccountState.TOKEN, token, Duration.ofMillis(Math.max(1, token.expiresAt() - System.currentTimeMillis())));
    }

    /**
     * @param response {@code null} when no response came
     */
    private void recordUsage(ApiUsage.Category category, long nanos, ClientHttpResponse response) throws IOException {
        int rateLimited = response != null && response.getStatusCode().value() == 429 ? 1 : 0;
        ApiUsage.RateLimitHeaders headers = null;
        if (response != null) {
            HttpHeaders received = response.getHeaders();
            headers = new ApiUsage.RateLimitHeaders(received.getFirst("X-RateLimit-Category"), received.getFirst(RATE_LIMIT_TYPE),
                    received.getFirst("X-RateLimit-Limit"), received.getFirst(RATE_LIMIT_REMAINING), received.getFirst(HttpHeaders.RETRY_AFTER));
        }
        Integer remaining = headers == null ? null : remaining(headers.remaining());
        boolean dashboard = category == ApiUsage.Category.HEAVY || category == ApiUsage.Category.RESOURCE_INTENSIVE;
        synchronized (usage) {
            networkNanos += nanos;
            ApiUsage.CategoryUsage last = usage.get(category);
            usage.put(category, last == null ? new ApiUsage.CategoryUsage(1, rateLimited, headers)
                    : new ApiUsage.CategoryUsage(last.requests() + 1, last.rateLimited() + rateLimited,
                            headers == null ? last.headers() : headers.over(last.headers())));
            // parallel responses arrive in any order: the lowest remainder is the latest Zoom counted
            if (dashboard && remaining != null && (lowestDashboardRemaining == null || remaining < lowestDashboardRemaining)) {
                lowestDashboardRemaining = remaining;
            }
        }
    }

    /**
     * X-RateLimit-Remaining as a number, {@code null} when absent or unreadable.
     */
    private static Integer remaining(String header) {
        if (header == null) {
            return null;
        }
        try {
            return Integer.valueOf(header.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private void recordMetricsLimit(String remainingHeader, int status, String retryAfter) {
        MetricsLimit last = metricsLimit;
        Integer told = remaining(remainingHeader);
        // an absent or unreadable header leaves the last known remainder
        Integer remaining = told != null ? told : last == null ? null : last.remaining();
        long blockedUntil = last == null ? 0 : last.blockedUntil();
        if (status == 429) {
            Long until = MetricsLimit.retryAfter(retryAfter, remaining, System.currentTimeMillis());
            if (until != null) {
                blockedUntil = until;
            }
        }
        metricsLimit = new MetricsLimit(remaining, blockedUntil);
    }

    private static FailedLoginException unauthorized(String path, CommandFailureException cause) {
        FailedLoginException failed = new FailedLoginException(String.format("Unauthorized to perform the request %s: %s", path,
                cause.getLocalizedMessage()));
        failed.initCause(cause);
        return failed;
    }
}
