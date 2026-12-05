/* Copyright (c) 2026 AVI-SPL Inc. All Rights Reserved. */
package com.avispl.symphony.dal.monitoring.zoom.api;

import com.avispl.symphony.api.dal.error.CommandFailureException;

/**
 * RateLimitedException
 * <p>
 * Zoom answered 429. Only a per-second limit ({@code X-RateLimit-Type: QPS}) is worth asking again within the call; a daily or per-minute
 * one is not. A {@link CommandFailureException} with status 429, so code that checks the status keeps working.
 *
 * @author Mykola.Matsishin / Symphony Dev Team<br>
 * Created on 2026-12-05
 * @since 0.1.0
 */
public class RateLimitedException extends CommandFailureException {

    private static final long serialVersionUID = 1L;

    private final ApiUsage.Category category;
    private final boolean perSecond;

    /**
     * @param cause the 429 as the HTTP layer reported it
     * @param category the category of the refused request
     */
    public RateLimitedException(CommandFailureException cause, ApiUsage.Category category, boolean perSecond) {
        super(cause.getAddress(), cause.getRequest(), cause.getResponse(), 429, cause);
        this.category = category;
        this.perSecond = perSecond;
    }

    /**
     * Retrieves {@code category}
     */
    public ApiUsage.Category getCategory() {
        return category;
    }

    /**
     * Retrieves {@code perSecond}
     */
    public boolean isPerSecond() {
        return perSecond;
    }
}
