/* Copyright (c) 2026 AVI-SPL Inc. All Rights Reserved. */
package com.avispl.symphony.dal.monitoring.zoom;

import java.util.List;
import java.util.concurrent.Executor;

import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;

import com.avispl.symphony.api.dal.cloud.AccountConnector;
import com.avispl.symphony.api.dal.cloud.AccountController;
import com.avispl.symphony.api.dal.cloud.AccountPoller;
import com.avispl.symphony.api.dal.cloud.AdapterResources;
import com.avispl.symphony.api.dal.cloud.AdapterSettings;
import com.avispl.symphony.api.dal.cloud.AdapterStatus;
import com.avispl.symphony.api.dal.cloud.ConnectResult;
import com.avispl.symphony.api.dal.cloud.ControlResult;
import com.avispl.symphony.api.dal.cloud.MonitoringAdapter;
import com.avispl.symphony.api.dal.cloud.PollResult;
import com.avispl.symphony.api.dal.cloud.PollScope;
import com.avispl.symphony.api.dal.cloud.SettingDescriptor;
import com.avispl.symphony.api.dal.cloud.WebhookReceiver;
import com.avispl.symphony.api.dal.cloud.WebhookReply;
import com.avispl.symphony.api.dal.cloud.WebhookRequest;
import com.avispl.symphony.api.dal.dto.control.ControllableProperty;
import com.avispl.symphony.cache.api.repository.MapCacheRepository;
import com.avispl.symphony.dal.monitoring.zoom.api.ZoomApiClient;
import com.avispl.symphony.dal.monitoring.zoom.connect.ZoomAccountConnector;
import com.avispl.symphony.dal.monitoring.zoom.control.ZoomSettingsController;
import com.avispl.symphony.dal.monitoring.zoom.poll.Feeder;
import com.avispl.symphony.dal.monitoring.zoom.poll.RateLimiter;
import com.avispl.symphony.dal.monitoring.zoom.poll.ZoomAccountPoller;
import com.avispl.symphony.dal.monitoring.zoom.state.ZoomAccountState;
import com.avispl.symphony.dal.monitoring.zoom.webhook.ZoomWebhookReceiver;

/**
 * ZoomMonitoringAdapter
 * <p>
 * The Zoom Rooms adapter of the cloud monitoring service. The host builds one per call: {@link #open} with the settings, the account
 * cache and the host's resources, one call, {@link #close()}. Nothing outlives the object but what the cache keeps. The operations need a
 * successful {@code open}: the host gives nobody an adapter whose {@code open} failed. The per-room requests run on the host's work pool,
 * paced by Zoom's rate limits, and go through the host's HTTP client; the adapter has no threads or connections of its own.
 *
 * @author Mykola.Matsishin / Symphony Dev Team<br>
 * Created on 2026-12-04
 * @since 0.1.0
 */
public class ZoomMonitoringAdapter implements MonitoringAdapter, AccountPoller, WebhookReceiver, AccountConnector, AccountController {

    private ConnectionSettings settings;
    private ZoomAccountState state;
    private ZoomApiClient api;
    private Executor workPool;

    @Override
    public List<SettingDescriptor> describeSettings() {
        return ConnectionSettings.descriptors();
    }

    @Override
    public void open(AdapterSettings values, MapCacheRepository<String, String> accountCache, AdapterResources resources) throws Exception {
        settings = new ConnectionSettings(values);
        state = new ZoomAccountState(accountCache);
        workPool = resources.workPool();
        // kept before init, so close() releases a client whose init failed
        api = new ZoomApiClient(settings, state, resources.shared(CloseableHttpClient.class));
        api.init();
    }

    @Override
    public void close() {
        if (api != null) {
            api.destroy();
        }
        api = null;
    }

    @Override
    public PollResult poll(PollScope scope) {
        if (!scope.isAccountLevel()) {
            api.renewOnlyAfterRefusal();
        }
        return new ZoomAccountPoller(settings, api, state, workPool).poll(scope);
    }

    @Override
    public WebhookReply receive(WebhookRequest request) {
        return new ZoomWebhookReceiver(settings, state).receive(request);
    }

    @Override
    public ConnectResult connect() {
        return new ZoomAccountConnector(settings, api, state, workPool).connect();
    }

    @Override
    public AdapterStatus status() {
        return new ZoomAccountConnector(settings, api, state, workPool).status();
    }

    /**
     * Fails for a property that is not a known account or room setting, a room setting without a device, and a refusal of Zoom.
     */
    @Override
    public ControlResult control(ControllableProperty property) {
        try {
            new ZoomSettingsController(new Feeder(workPool, new RateLimiter(), api), state).control(property);
            return ControlResult.applied();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return ControlResult.failed("control interrupted");
        } catch (Exception e) {
            return ControlResult.failed(settings.limitError(e.getMessage()));
        }
    }
}
