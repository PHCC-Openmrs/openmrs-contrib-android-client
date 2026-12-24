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

import com.openmrs.android_sdk.utilities.OfflineVisitTiming.ConflictKind
import com.openmrs.android_sdk.utilities.OfflineVisitTiming.Placement
import com.openmrs.android_sdk.utilities.OfflineVisitTiming.ServerVisit
import org.junit.Assert.assertEquals
import org.junit.Test
import java.text.SimpleDateFormat
import java.util.TimeZone

class OfflineVisitTimingTest {

    private val gaza: TimeZone = OfflineVisitTiming.clinicTimeZone()

    /** Epoch millis of a Gaza wall-clock time on 25 Nov 2026 (UTC+2 in winter). */
    private fun at(hhmm: String): Long =
        SimpleDateFormat("yyyy-MM-dd HH:mm").apply { timeZone = gaza }.parse("2026-11-25 $hhmm")!!.time

    private val minute = 60_000L

    @Test
    fun `a visit with a form ends at the form`() {
        assertEquals(at("13:10"), OfflineVisitTiming.stopTime(at("13:00"), at("13:10"), at("16:00")))
    }

    @Test
    fun `a visit without a form ends 30 minutes after it started`() {
        assertEquals(at("13:30"), OfflineVisitTiming.stopTime(at("13:00"), null, at("16:00")))
    }

    @Test
    fun `a visit synced within 30 minutes of starting does not end in the future`() {
        assertEquals(at("13:12"), OfflineVisitTiming.stopTime(at("13:00"), null, at("13:12")))
    }

    @Test
    fun `a form timed before its visit does not end the visit before it starts`() {
        assertEquals(at("13:00"), OfflineVisitTiming.stopTime(at("13:00"), at("12:55"), at("16:00")))
    }

    @Test
    fun `an overlapping visit goes before the first visit of the day and keeps its duration`() {
        // The example agreed with the clinic: web visits 9:00-9:20 (closed) and 11:00-open; the
        // mobile visit 13:00-13:30 is saved as 8:29-8:59.
        val placement = OfflineVisitTiming.placeBeforeFirstVisit(
            at("13:00"), at("13:30"),
            listOf(ServerVisit(at("11:00"), null), ServerVisit(at("09:00"), at("09:20"))),
            gaza
        )
        assertEquals(Placement.Moved(at("08:29"), at("08:59"), at("08:29") - at("13:00")), placement)
    }

    @Test
    fun `a web visit started after the mobile one still decides the placement`() {
        // Mobile 13:24-13:30, web visit started 13:28: the mobile visit ends a minute before it.
        val placement = OfflineVisitTiming.placeBeforeFirstVisit(
            at("13:24"), at("13:30"), listOf(ServerVisit(at("13:28"), null)), gaza
        ) as Placement.Moved
        assertEquals(at("13:27"), placement.stopMs)
        assertEquals(at("13:21"), placement.startMs)
    }

    @Test
    fun `visits of other days are not the first visit of the day`() {
        val dayBefore = at("09:00") - 24 * 60 * minute
        val placement = OfflineVisitTiming.placeBeforeFirstVisit(
            at("13:00"), at("13:10"),
            listOf(ServerVisit(dayBefore, dayBefore + 20 * minute), ServerVisit(at("10:00"), at("10:30"))),
            gaza
        ) as Placement.Moved
        assertEquals(at("09:59"), placement.stopMs)
    }

    @Test
    fun `no other visit that day is a conflict`() {
        val dayBefore = at("09:00") - 24 * 60 * minute
        assertEquals(
            Placement.Conflict(ConflictKind.NO_OTHER_VISIT_THAT_DAY),
            OfflineVisitTiming.placeBeforeFirstVisit(
                at("13:00"), at("13:10"), listOf(ServerVisit(dayBefore, dayBefore + minute)), gaza
            )
        )
    }

    @Test
    fun `a visit that would start the day before is a conflict`() {
        assertEquals(
            Placement.Conflict(ConflictKind.NO_ROOM_BEFORE_FIRST_VISIT),
            OfflineVisitTiming.placeBeforeFirstVisit(
                at("13:00"), at("13:30"), listOf(ServerVisit(at("00:20"), at("00:40"))), gaza
            )
        )
    }

    @Test
    fun `observation times move with the visit`() {
        assertEquals(
            "2026-11-25T08:59:25.321",
            OfflineVisitTiming.shiftLocalDateTime("2026-11-25T13:30:25.321", -(4 * 60 + 31) * minute)
        )
    }

    @Test
    fun `an observation time that does not parse is kept as it is`() {
        assertEquals("not a date", OfflineVisitTiming.shiftLocalDateTime("not a date", -minute))
    }

    @Test
    fun `times are rounded down to the whole second`() {
        assertEquals(at("13:00"), OfflineVisitTiming.toWholeSecond(at("13:00") + 999))
        assertEquals(at("13:00"), OfflineVisitTiming.toWholeSecond(at("13:00")))
        assertEquals(-1000L, OfflineVisitTiming.toWholeSecond(-1L))
    }
}
