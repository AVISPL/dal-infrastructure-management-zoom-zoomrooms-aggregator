/* Copyright (c) 2026 AVI-SPL Inc. All Rights Reserved. */
package com.avispl.symphony.dal.monitoring.zoom;

import java.util.List;

import com.avispl.symphony.api.dal.cloud.AccountConnector;
import com.avispl.symphony.api.dal.cloud.AccountController;
import com.avispl.symphony.api.dal.cloud.AccountPoller;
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
import com.avispl.symphony.dal.monitoring.zoom.poll.ZoomAccountPoller;
import com.avispl.symphony.dal.monitoring.zoom.state.ZoomAccountState;
import com.avispl.symphony.dal.monitoring.zoom.webhook.ZoomWebhookReceiver;

/**
 * ZoomMonitoringAdapter
 * <p>
 * The Zoom Rooms adapter of the cloud monitoring service. The host builds one per call: {@link #open} with the settings and the account
 * cache, one call, {@link #close()}. Nothing outlives the object but what the cache keeps. The operations need a successful {@code open}:
 * the host gives nobody an adapter whose {@code open} failed.
 *
 * @author Mykola.Matsishin / Symphony Dev Team<br>
 * Created on 2026-12-04
 * @since 0.1.0
 */
public class ZoomMonitoringAdapter implements MonitoringAdapter, AccountPoller, WebhookReceiver, AccountConnector, AccountController {

    private ConnectionSettings settings;
    private ZoomAccountState state;
    private ZoomApiClient api;

    @Override
    public List<SettingDescriptor> describeSettings() {
        return ConnectionSettings.descriptors();
    }

    /**
     * @throws IllegalArgumentException for a setting that does not parse
     */
    @Override
    public void open(AdapterSettings values, MapCacheRepository<String, String> accountCache) throws Exception {
        settings = new ConnectionSettings(values);
        state = new ZoomAccountState(accountCache);
        // kept before init, so close() releases a client whose init failed
        api = new ZoomApiClient(settings, state);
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
        return new ZoomAccountPoller(settings, api, state).poll(scope);
    }

    @Override
    public WebhookReply receive(WebhookRequest request) {
        return new ZoomWebhookReceiver(settings, state).receive(request);
    }

    @Override
    public ConnectResult connect() {
        return new ZoomAccountConnector(settings, api, state).connect();
    }

    @Override
    public AdapterStatus status() {
        return new ZoomAccountConnector(settings, api, state).status();
    }

    /**
     * Fails for a property that is not a known account or room setting, a room setting without a device, and a refusal of Zoom.
     */
    @Override
    public ControlResult control(ControllableProperty property) {
        try {
            new ZoomSettingsController(api, state).control(property);
            return ControlResult.applied();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return ControlResult.failed("control interrupted");
        } catch (Exception e) {
            return ControlResult.failed(settings.limitError(e.getMessage()));
        }
    }
}
