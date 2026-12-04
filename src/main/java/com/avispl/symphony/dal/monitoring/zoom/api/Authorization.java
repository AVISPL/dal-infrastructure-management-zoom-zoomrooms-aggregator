/* Copyright (c) 2021 AVI-SPL Inc. All Rights Reserved. */
package com.avispl.symphony.dal.monitoring.zoom.api;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * Authorization
 * <p>
 * Zoom's Server-to-Server OAuth token response; the fields it does not name are ignored.
 *
 * @param accessToken the bearer token
 * @param expiresIn its lifetime, seconds; {@code null} when Zoom left it out
 * @author Maksym.Rossiytsev
 * @since 1.0.0
 */
public record Authorization(@JsonProperty("access_token") String accessToken, @JsonProperty("expires_in") Integer expiresIn) {
}
