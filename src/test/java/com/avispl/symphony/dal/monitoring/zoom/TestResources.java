/* Copyright (c) 2026 AVI-SPL Inc. All Rights Reserved. */
package com.avispl.symphony.dal.monitoring.zoom;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClients;

import com.avispl.symphony.api.dal.cloud.AdapterResources;

/**
 * TestResources
 * <p>
 * What the host lends an adapter, for tests: a small work pool and an HTTP client without automatic retries, both closed by the test.
 *
 * @author Mykola.Matsishin / Symphony Dev Team<br>
 * Created on 2026-12-05
 * @since 0.1.0
 */
public final class TestResources implements AdapterResources, AutoCloseable {

    private final ExecutorService workPool = Executors.newFixedThreadPool(4);
    private final CloseableHttpClient httpClient = HttpClients.custom().disableAutomaticRetries().build();

    @Override
    public Executor workPool() {
        return workPool;
    }

    @Override
    public <T> T shared(Class<T> type) {
        return type.isInstance(httpClient) ? type.cast(httpClient) : null;
    }

    @Override
    public void close() {
        workPool.shutdownNow();
        try {
            httpClient.close();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
