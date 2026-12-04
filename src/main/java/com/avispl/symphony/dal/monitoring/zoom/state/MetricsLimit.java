/* Copyright (c) 2026 AVI-SPL Inc. All Rights Reserved. */
package com.avispl.symphony.dal.monitoring.zoom.state;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;

/**
 * MetricsLimit
 * <p>
 * Zoom's Dashboard (metrics) API budget: the daily remainder it last reported and until when a 429 blocks it.
 *
 * @param remaining X-RateLimit-Remaining; {@code null} when unknown
 * @param blockedUntil epoch millis before which the metrics are not requested; 0 when not blocked
 * @author Mykola.Matsishin / Symphony Dev Team<br>
 * Created on 2026-12-04
 * @since 0.1.0
 */
public record MetricsLimit(Integer remaining, long blockedUntil) {

    /**
     * When the metrics may be requested again after a 429, as the CommProxy adapter decides: Retry-After in any of its forms (seconds,
     * ISO 8601, HTTP date); without it, the next 00:00 UTC when no daily requests remain; otherwise {@code null} (a per-minute limit).
     */
    public static Long retryAfter(String retryAfter, Integer remaining, long now) {
        if (retryAfter != null && !retryAfter.isBlank()) {
            String value = retryAfter.trim();
            try {
                if (value.matches("\\d+")) {
                    return now + Long.parseLong(value) * 1000;
                }
                if (Character.isDigit(value.charAt(0))) {
                    return OffsetDateTime.parse(value).toInstant().toEpochMilli();
                }
                return ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli();
            } catch (RuntimeException e) {
                return dailyReset(remaining);
            }
        }
        return dailyReset(remaining);
    }

    private static Long dailyReset(Integer remaining) {
        if (remaining != null && remaining <= 0) {
            return LocalDate.now(ZoneOffset.UTC).plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli();
        }
        return null;
    }

    /**
     * Whether at least {@code threshold} requests are known to remain for the day.
     */
    public boolean leaves(long threshold) {
        return remaining != null && remaining >= threshold;
    }

    /**
     * Whether a 429 still blocks the metrics at {@code now}.
     */
    public boolean isBlocked(long now) {
        return blockedUntil > now;
    }
}
