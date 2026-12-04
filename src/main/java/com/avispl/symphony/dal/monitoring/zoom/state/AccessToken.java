/* Copyright (c) 2026 AVI-SPL Inc. All Rights Reserved. */
package com.avispl.symphony.dal.monitoring.zoom.state;

/**
 * AccessToken
 * <p>
 * A Zoom Server-to-Server OAuth token as the account cache keeps it: with absolute times, so it means the same on every node.
 *
 * @param value the bearer token
 * @param issuedAt epoch millis it was issued
 * @param expiresAt epoch millis it expires
 * @author Mykola.Matsishin / Symphony Dev Team<br>
 * Created on 2026-12-04
 * @since 1.2.10
 */
public record AccessToken(String value, long issuedAt, long expiresAt) {

    /**
     * A token issued at {@code issuedAt} that lives {@code expiresInSeconds}, as Zoom gave it.
     */
    public static AccessToken issued(String value, long issuedAt, long expiresInSeconds) {
        return new AccessToken(value, issuedAt, issuedAt + expiresInSeconds * 1000);
    }

    /**
     * Whether it is still worth using at {@code now}: renewed after half its lifetime.
     */
    public boolean isFresh(long now) {
        return value != null && now < issuedAt + (expiresAt - issuedAt) / 2;
    }
}
