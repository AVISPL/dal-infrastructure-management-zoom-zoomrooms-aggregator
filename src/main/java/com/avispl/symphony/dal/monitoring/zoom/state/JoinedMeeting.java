/* Copyright (c) 2026 AVI-SPL Inc. All Rights Reserved. */
package com.avispl.symphony.dal.monitoring.zoom.state;

/**
 * JoinedMeeting
 * <p>
 * A meeting a room joined as a participant (someone else hosts it): its {@code meeting.ended} ends the room's call too.
 *
 * @param meetingId the meeting's id
 * @param at epoch millis of the join event
 * @author Mykola.Matsishin / Symphony Dev Team<br>
 * Created on 2026-12-04
 * @since 1.2.10
 */
public record JoinedMeeting(String meetingId, long at) {
}
