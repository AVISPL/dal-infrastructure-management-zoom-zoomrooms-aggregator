/* Copyright (c) 2026 AVI-SPL Inc. All Rights Reserved. */
package com.avispl.symphony.dal.monitoring.zoom.api;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.concurrent.Callable;
import java.util.concurrent.TimeUnit;

import javax.security.auth.login.FailedLoginException;

import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.core5.util.Timeout;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.http.client.HttpComponentsClientHttpRequestFactory;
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
import com.fasterxml.jackson.databind.node.ArrayNode;

/**
 * ZoomApiClient
 * <p>
 * {@link ZoomApi} over {@link RestCommunicator}: Server-to-Server OAuth with the token shared through the account cache, one renewal on a
 * 401, retries of a per-second 429 (never of a metrics 429: that is a daily or per-minute limit), pagination, and the Dashboard API budget
 * read from the metrics responses. Same rules as the CommProxy adapter.
 *
 * @author Mykola.Matsishin / Symphony Dev Team<br>
 * Created on 2026-12-04
 * @since 0.1.0
 */
public class ZoomApiClient extends RestCommunicator implements ZoomApi {

    static final int ATTEMPTS = 10;
    static final long RETRY_PAUSE_MS = 200L;
    private static final String OAUTH_PATH = "oauth/token";
    private static final String RATE_LIMIT_REMAINING = "X-RateLimit-Remaining";
    private static final ObjectMapper JSON = new ObjectMapper();

    private final ConnectionSettings settings;
    private final ZoomAccountState state;
    private final ClientHttpRequestInterceptor metricsBudget = (request, body, execution) -> {
        var response = execution.execute(request, body);
        if (request.getURI().getPath().contains("metrics")) {
            recordMetricsLimit(response.getHeaders().getFirst(RATE_LIMIT_REMAINING), response.getStatusCode().value(),
                    response.getHeaders().getFirst(HttpHeaders.RETRY_AFTER));
        }
        return response;
    };
    private AccessToken token;
    private volatile MetricsLimit metricsLimit;
    private CloseableHttpClient httpClient;
    private RestTemplate restTemplate;

    /**
     * Call {@code init()} before the first request and {@code destroy()} when done.
     */
    public ZoomApiClient(ConnectionSettings settings, ZoomAccountState state) {
        this.settings = settings;
        this.state = state;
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
    public ArrayNode getAll(String path, String itemsField) throws Exception {
        ArrayNode items = JSON.createArrayNode();
        String nextPageToken = null;
        do {
            JsonNode page = get(nextPageToken == null ? path : path + "&next_page_token=" + nextPageToken);
            if (page == null) {
                break;
            }
            page.path(itemsField).forEach(items::add);
            nextPageToken = page.path("next_page_token").asText(null);
        } while (nextPageToken != null && !nextPageToken.isEmpty());
        return items;
    }

    @Override
    public void patch(String path, Object body) throws Exception {
        request(path, () -> doPatch(path, body, String.class));
    }

    /**
     * One request by the client's rules: the token is renewed once on a 401, a per-second 429 is retried (never a metrics one), a broken
     * pooled connection is replaced. A 401 or 403 that remains is a refused login.
     */
    private String request(String path, Callable<String> call) throws Exception {
        boolean renewed = false;
        for (int attempt = 1; ; attempt++) {
            try {
                return call.call();
            } catch (FailedLoginException e) {
                // RestCommunicator turns a 401 into this
                if (renewed) {
                    throw e;
                }
                renewed = true;
                renewToken();
                continue;
            } catch (CommandFailureException e) {
                int code = e.getStatusCode();
                if (code == 401 || code == 403) {
                    throw unauthorized(path, e);
                }
                if (code != 429 || path.contains("metrics") || attempt >= ATTEMPTS) {
                    throw e;
                }
            } catch (IllegalStateException e) {
                // a broken pooled connection: start a new one, as the CommProxy adapter does
                if (attempt >= ATTEMPTS) {
                    throw e;
                }
                disconnect();
                connect();
            }
            TimeUnit.MILLISECONDS.sleep(RETRY_PAUSE_MS);
        }
    }

    @Override
    public MetricsLimit metricsLimit() {
        return metricsLimit;
    }

    @Override
    protected void authenticate() {
        // the bearer token is added per request, see putExtraRequestHeaders
    }

    @Override
    protected void internalDestroy() {
        try {
            if (httpClient != null) {
                httpClient.close();
            }
        } catch (IOException e) {
            logger.warn("Zoom HTTP client did not close cleanly", e);
        } finally {
            httpClient = null;
            restTemplate = null;
            super.internalDestroy();
        }
    }

    /**
     * A RestTemplate on an HTTP client without automatic retries. RestCommunicator's own client keeps HttpClient 5's default strategy,
     * which waits out a 429's Retry-After inside the request: for Zoom's daily metrics limit that is until midnight UTC. Retries are this
     * class's business.
     */
    @Override
    protected synchronized RestTemplate obtainRestTemplate() {
        if (restTemplate == null) {
            Timeout timeout = Timeout.ofMilliseconds(getTimeout());
            httpClient = HttpClients.custom().disableAutomaticRetries()
                    .setDefaultRequestConfig(RequestConfig.custom().setConnectionRequestTimeout(timeout).setResponseTimeout(timeout).build())
                    .build();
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

    private synchronized String bearer() throws Exception {
        if (token == null) {
            token = state.read(ZoomAccountState.TOKEN, AccessToken.class);
        }
        if (token == null || !token.isFresh(System.currentTimeMillis())) {
            renewToken();
        }
        return token.value();
    }

    private synchronized void renewToken() throws Exception {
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
        state.write(ZoomAccountState.TOKEN, token);
    }

    private void recordMetricsLimit(String remainingHeader, int status, String retryAfter) {
        MetricsLimit last = metricsLimit;
        Integer remaining = last == null ? null : last.remaining();
        if (remainingHeader != null) {
            try {
                remaining = Integer.valueOf(remainingHeader.trim());
            } catch (NumberFormatException e) {
                // an unreadable header leaves the last known remainder
            }
        }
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
