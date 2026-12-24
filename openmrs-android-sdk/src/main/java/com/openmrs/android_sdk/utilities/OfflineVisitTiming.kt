/*
 * This Source Code Form is subject to the terms of the Mozilla Public License,
 * v. 2.0. If a copy of the MPL was not distributed with this file, You can
 * obtain one at http://mozilla.org/MPL/2.0/. OpenMRS is also distributed under
 * the terms of the Healthcare Disclaimer located at http://openmrs.org/license.
 *
 * Copyright (C) OpenMRS Inc. OpenMRS is a registered trademark and the OpenMRS
 * graphic logo is a trademark of OpenMRS Inc.
 */
package com.openmrs.android_sdk.utilities

import org.joda.time.Duration
import org.joda.time.LocalDateTime
import java.util.Calendar
import java.util.TimeZone

/**
 * The timing rules for pushing a visit that was recorded offline. Pure functions over epoch
 * milliseconds, so they can be tested without a device or a server.
 *
 * The mobile app records only the Health Promotion form, offline. When such a visit is synced:
 * - it is closed at the time its form was submitted, or [NO_FORM_DURATION_MS] after it started
 *   when it has no form, never later than the moment of the sync;
 * - if the server rejects it because it overlaps another visit of the patient (one started on the
 *   web), it is moved to end [GAP_BEFORE_FIRST_VISIT_MS] before the patient's first visit of that
 *   day, keeping its real duration, and everything recorded in it moves by the same amount.
 *
 * Visits on the server are never edited: the mobile visit is the one that moves.
 */
object OfflineVisitTiming {

    /** How long a visit with no form is taken to have lasted. */
    const val NO_FORM_DURATION_MS = 30L * 60 * 1000

    /** The gap left between a moved mobile visit's end and the first visit of the day. */
    const val GAP_BEFORE_FIRST_VISIT_MS = 60L * 1000

    /** The clinic's time zone, which decides what "the same day" means. */
    const val CLINIC_TIME_ZONE_ID = "Asia/Gaza"

    @JvmStatic
    fun clinicTimeZone(): TimeZone = TimeZone.getTimeZone(CLINIC_TIME_ZONE_ID)

    /**
     * [timeMs] rounded down to the whole second. The server stores visit and encounter times to
     * the second, dropping the milliseconds, but checks an encounter against its visit's stored
     * times using the encounter's milliseconds: a form at 11:24:41.470 in a visit sent as ending
     * at 11:24:41.470 (stored as 11:24:41) is rejected as being after the visit's end. Sending
     * every time to the whole second avoids that.
     */
    @JvmStatic
    fun toWholeSecond(timeMs: Long): Long = timeMs - Math.floorMod(timeMs, 1000L)

    /**
     * An OpenMRS date-time string rounded down to the whole second (see [toWholeSecond]), or the
     * value unchanged if it does not parse.
     */
    @JvmStatic
    fun toWholeSecond(dateTime: String?): String? {
        val timeMs = DateUtils.convertTime(dateTime) ?: return dateTime
        return DateUtils.convertTime(toWholeSecond(timeMs), DateUtils.OPEN_MRS_REQUEST_FORMAT)
    }

    /**
     * When the visit ends: at its last form, or [NO_FORM_DURATION_MS] after its start if it has
     * none. Never before its start, and never after [nowMs] - the server rejects an end in the
     * future, and a visit synced within half an hour of starting would otherwise have one.
     */
    @JvmStatic
    fun stopTime(startMs: Long, lastFormMs: Long?, nowMs: Long): Long {
        val stop = lastFormMs ?: (startMs + NO_FORM_DURATION_MS)
        return stop.coerceAtMost(nowMs).coerceAtLeast(startMs)
    }

    /** Midnight at the start of the clinic-time-zone day that contains [timeMs]. */
    @JvmStatic
    fun dayStart(timeMs: Long, timeZone: TimeZone): Long {
        val calendar = Calendar.getInstance(timeZone).apply {
            timeInMillis = timeMs
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        return calendar.timeInMillis
    }

    /** Midnight at the end of the clinic-time-zone day that contains [timeMs]. */
    @JvmStatic
    fun dayEnd(timeMs: Long, timeZone: TimeZone): Long {
        val calendar = Calendar.getInstance(timeZone).apply {
            timeInMillis = dayStart(timeMs, timeZone)
            add(Calendar.DAY_OF_MONTH, 1)
        }
        return calendar.timeInMillis
    }

    /** A visit on the server, as start and (if it has ended) stop time in epoch milliseconds. */
    data class ServerVisit(val startMs: Long, val stopMs: Long?)

    /** Why a mobile visit could not be synced even after trying to move it. */
    enum class ConflictKind {
        /** Its start time is not a date-time the app can read. */
        UNREADABLE_START,

        /** The server says it overlaps, but the patient has no other visit that day to move it before. */
        NO_OTHER_VISIT_THAT_DAY,

        /** Moved before the first visit of the day, it would start the day before. */
        NO_ROOM_BEFORE_FIRST_VISIT,

        /** Moved before the first visit of the day, it still overlaps (e.g. a visit was just started on the web). */
        STILL_OVERLAPS
    }

    /** Where a rejected mobile visit goes, and how far everything in it moves. */
    sealed class Placement {
        data class Moved(val startMs: Long, val stopMs: Long, val shiftMs: Long) : Placement()

        /** It cannot be placed on the same day. */
        data class Conflict(val kind: ConflictKind) : Placement()
    }

    /**
     * Places a mobile visit that the server rejected as overlapping: it ends
     * [GAP_BEFORE_FIRST_VISIT_MS] before the first of the patient's visits that day and keeps its
     * real duration. Fails if the patient has no visit that day (the overlap is then not one this
     * rule can resolve), or if the moved visit would start before midnight.
     *
     * @param startMs the mobile visit's real start
     * @param stopMs the mobile visit's end, from [stopTime]
     * @param serverVisits the patient's visits on the server, of any day
     */
    @JvmStatic
    fun placeBeforeFirstVisit(
        startMs: Long,
        stopMs: Long,
        serverVisits: List<ServerVisit>,
        timeZone: TimeZone
    ): Placement {
        val dayStart = dayStart(startMs, timeZone)
        val dayEnd = dayEnd(startMs, timeZone)
        val firstStart = serverVisits
            .filter { it.startMs < dayEnd && (it.stopMs == null || it.stopMs >= dayStart) }
            .minOfOrNull { it.startMs }
            ?: return Placement.Conflict(ConflictKind.NO_OTHER_VISIT_THAT_DAY)

        val newStop = firstStart - GAP_BEFORE_FIRST_VISIT_MS
        val newStart = newStop - (stopMs - startMs)
        if (newStart < dayStart) {
            return Placement.Conflict(ConflictKind.NO_ROOM_BEFORE_FIRST_VISIT)
        }
        return Placement.Moved(newStart, newStop, newStart - startMs)
    }

    /**
     * Moves a date-time stored as the device's local time with no offset (an observation's
     * obsDatetime, e.g. "2026-11-25T13:00:25.321") by [shiftMs]. Returns it unchanged if it does
     * not parse, so a value in an unexpected format is never lost.
     */
    @JvmStatic
    fun shiftLocalDateTime(value: String?, shiftMs: Long): String? {
        if (value.isNullOrEmpty() || shiftMs == 0L) return value
        return try {
            LocalDateTime.parse(value).plus(Duration(shiftMs)).toString()
        } catch (e: IllegalArgumentException) {
            value
        }
    }
}
