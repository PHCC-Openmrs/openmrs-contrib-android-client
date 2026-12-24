/*
 * This Source Code Form is subject to the terms of the Mozilla Public License,
 * v. 2.0. If a copy of the MPL was not distributed with this file, You can
 * obtain one at http://mozilla.org/MPL/2.0/. OpenMRS is also distributed under
 * the terms of the Healthcare Disclaimer located at http://openmrs.org/license.
 *
 * Copyright (C) OpenMRS Inc. OpenMRS is a registered trademark and the OpenMRS
 * graphic logo is a trademark of OpenMRS Inc.
 */
package com.openmrs.android_sdk.library.api.repository

import android.content.Context
import com.google.gson.GsonBuilder
import com.openmrs.android_sdk.library.OpenmrsAndroid
import com.openmrs.android_sdk.library.api.RestApi
import com.openmrs.android_sdk.library.dao.LocationRoomDAO
import com.openmrs.android_sdk.library.dao.EncounterRoomDAO
import com.openmrs.android_sdk.library.dao.VisitRoomDAO
import com.openmrs.android_sdk.library.dao.EncounterTypeRoomDAO
import com.openmrs.android_sdk.library.dao.ObservationRoomDAO
import com.openmrs.android_sdk.library.dao.PatientRoomDAO
import com.openmrs.android_sdk.library.dao.ProgramEnrollmentRoomDAO
import com.openmrs.android_sdk.library.dao.VisitDAO
import com.openmrs.android_sdk.library.dao.EncounterCreateRoomDAO
import com.openmrs.android_sdk.library.databases.entities.LocationEntity
import com.openmrs.android_sdk.library.models.Encountercreate
import com.openmrs.android_sdk.library.models.Obscreate
import com.openmrs.android_sdk.library.models.VisitType
import com.openmrs.android_sdk.utilities.OfflineVisitTiming
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.openmrs.android_sdk.library.databases.AppDatabase
import com.openmrs.android_sdk.library.models.Observation
import com.openmrs.android_sdk.library.models.Patient
import com.openmrs.android_sdk.library.models.Resource
import com.openmrs.android_sdk.library.models.Visit
import com.openmrs.android_sdk.library.models.VisitAttribute
import com.openmrs.android_sdk.utilities.DateUtils
import com.openmrs.android_sdk.utilities.NetworkUtils
import com.openmrs.android_sdk.utilities.ObservationDeserializer
import com.openmrs.android_sdk.utilities.ResourceSerializer
import com.openmrs.android_sdk.utilities.VisitAttributeDeserializer
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import io.mockk.clearAllMocks
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.slot
import io.mockk.verify
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.buffer
import okio.source
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import rx.Observable
import javax.inject.Inject

@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class)
class VisitRepositoryTest {

    lateinit var mockWebServer: MockWebServer
    lateinit var visitApi: RestApi

    @get:Rule
    var hiltRule = HiltAndroidRule(this)

    val context: Context = mockk(relaxed = true)
    val appContext: Context = mockk(relaxed = true)
    val appDatabase: AppDatabase = mockk()
    val locationRoomDAO: LocationRoomDAO = mockk()
    val encounterRoomDAO: EncounterRoomDAO = mockk()
    val visitRoomDAO: VisitRoomDAO = mockk()
    val encounterTypeRoomDAO: EncounterTypeRoomDAO = mockk()
    val observationRoomDAO: ObservationRoomDAO = mockk()
    // VisitRepository now reaches ProgramEnrollmentRepository, whose PatientDAO resolves this in
    // its constructor - so the Hilt graph touches it before any test body runs.
    val patientRoomDAO: PatientRoomDAO = mockk(relaxed = true)
    val programEnrollmentRoomDAO: ProgramEnrollmentRoomDAO = mockk(relaxed = true)

    @Before
    fun init() {
        every { context.getApplicationContext() } returns appContext
        mockkStatic(OpenmrsAndroid::class)
        every { OpenmrsAndroid.getInstance() } returns context
        every { OpenmrsAndroid.getVisitTypeUUID() } returns "fakeUuid"
        every { OpenmrsAndroid.getLocation() } returns "fakeLocation"
        // A successful visit push calls SyncedPatientCleanupUtil, whose isEnabled() reads shared
        // preferences outside its own try/catch - unstubbed, it throws and the push is silently
        // treated as failed. Relaxed prefs report the feature as off, which is the default.
        every { OpenmrsAndroid.getOpenMRSSharedPreferences() } returns mockk(relaxed = true)
        mockkStatic(AppDatabase::class)
        every { AppDatabase.getDatabase(appContext) } returns appDatabase
        every { appDatabase.locationRoomDAO() } returns locationRoomDAO
        every { appDatabase.encounterRoomDAO() } returns encounterRoomDAO
        every { appDatabase.visitRoomDAO() } returns visitRoomDAO
        every { appDatabase.encounterTypeRoomDAO() } returns encounterTypeRoomDAO
        every { appDatabase.observationRoomDAO() } returns observationRoomDAO
        every { appDatabase.patientRoomDAO() } returns patientRoomDAO
        every { appDatabase.programEnrollmentRoomDAO() } returns programEnrollmentRoomDAO

        mockWebServer = MockWebServer()
        mockWebServer.start()

        val gsonBuilder = GsonBuilder()
        val myGson = gsonBuilder
            .excludeFieldsWithoutExposeAnnotation()
            .registerTypeHierarchyAdapter(Resource::class.java, ResourceSerializer())
            .registerTypeHierarchyAdapter(Observation::class.java, ObservationDeserializer())
            .registerTypeHierarchyAdapter(VisitAttribute::class.java, VisitAttributeDeserializer())
            .create()

        val retrofit = Retrofit.Builder()
            .baseUrl(mockWebServer.url("/"))
            .addConverterFactory(GsonConverterFactory.create(myGson))
            .build()

        visitApi = retrofit.create(RestApi::class.java)
        hiltRule.inject()
    }

    @After
    fun tearDown() {
        clearAllMocks()
        mockWebServer.shutdown()
    }

    @Inject
    lateinit var visitRepository: VisitRepository

    @Test
    fun `syncVisitsData success return visits`(){
        enqueueMockResponse("mocked_responses/VisitRepository/VisitsGet-success.json")

        visitRepository.restApi = visitApi
        visitRepository.visitDAO = mockk(relaxed = true)

        val patient: Patient = mockk(relaxed = true)
        every { patient.uuid} returns "c0cbe231-deb8-4cfa-89b4-8fb4570685fc"

        val visit = visitRepository.syncVisitsData(patient).toBlocking().first().get(0)

        assertEquals(visit.uuid, "36475629-6652-44e9-a42b-c2b3b7438f72")
    }

    @Test
    fun `getVisit success return visit`(){
        enqueueMockResponse("mocked_responses/VisitRepository/GetVisit.json")

        visitRepository.restApi = visitApi
        visitRepository.visitDAO = mockk(relaxed = true)

        val visitUuid = "36475629-6652-44e9-a42b-c2b3b7438f72"

        val visit = visitRepository.getVisit(visitUuid).toBlocking().first()

        assertEquals(visit.uuid, "46fa593e-b656-484e-9095-517c4ae8f193")
    }

    @Test
    fun `startVisit success return visit`(){
        enqueueMockResponse("mocked_responses/VisitRepository/GetVisit.json")

        visitRepository.restApi = visitApi
        visitRepository.locationDAO = mockk(relaxed = true)
        val visitDAO: VisitDAO = mockk(relaxed = true)
        every { visitDAO.saveOrUpdate(any(), any()) } returns Observable.just(55L)
        // startVisit persists through saveNewVisitLocally and unboxes the result to a long, so a
        // relaxed default would surface as Object-cannot-be-cast-to-Long.
        every { visitDAO.saveNewVisitLocally(any(), any()) } returns Observable.just(55L)
        every { visitDAO.setClientUuid(any(), any()) } returns true
        visitRepository.visitDAO = visitDAO

        val patient: Patient = mockk(relaxed = true)
        // startVisit only pushes to the server when online and the patient already has a server
        // uuid; without both, it returns the local visit and the response assertions below fail.
        every { patient.isSynced } returns true
        mockkStatic(NetworkUtils::class)
        every { NetworkUtils.isOnline() } returns true

        mockkStatic(DateUtils::class)
        every { DateUtils.convertTime(System.currentTimeMillis(), DateUtils.OPEN_MRS_REQUEST_FORMAT) } returns "fakeTime"

        val visit = visitRepository.startVisit(patient).toBlocking().first()

        assertEquals(visit.uuid, "46fa593e-b656-484e-9095-517c4ae8f193")
        assertEquals(visit.display, "Facility Visit @ Amani Hospital - 31/07/2023 17:45")
    }

    /**
     * A visit pushed the moment it is started, and rejected because the patient already has a
     * visit on the server at that time, stays on the device - VisitService places it on the next
     * sync. No other visit is touched: closing the web visit is what used to need queue privileges
     * and leave visits that ended before they started.
     */
    @Test
    fun `startVisit leaves a rejected visit on the device and touches no other visit`() {
        mockWebServer.enqueue(MockResponse().setResponseCode(400).setBody(OVERLAP_ERROR))

        visitRepository.restApi = visitApi
        visitRepository.locationDAO = mockk(relaxed = true)
        val visitDAO: VisitDAO = mockk(relaxed = true)
        every { visitDAO.saveNewVisitLocally(any(), any()) } returns Observable.just(55L)
        every { visitDAO.setClientUuid(any(), any()) } returns true
        visitRepository.visitDAO = visitDAO
        visitRepository.programEnrollmentRepository = mockk(relaxed = true)

        val patient: Patient = mockk(relaxed = true)
        every { patient.isSynced } returns true
        mockkStatic(NetworkUtils::class)
        every { NetworkUtils.isOnline() } returns true

        val visit = visitRepository.startVisit(patient, null, "2026-11-25T13:00:00.000+0200", emptyList()).toBlocking().first()

        assertEquals(1, mockWebServer.requestCount)
        assertNull(visit.uuid)
        verify(exactly = 0) { visitDAO.saveOrUpdate(any(), any()) }
    }

    @Test
    fun `syncOfflineVisit with no overlap closes the visit at its form and ties the form to it`() {
        enqueueMockResponse("mocked_responses/VisitRepository/GetVisit.json")
        val setup = offlineVisitSetup(start = "2026-11-25T13:00:00.000+0200", formAt = "2026-11-25T13:10:00.000+0200",
            obsAt = "2026-11-25T13:10:00.000")

        val result = visitRepository.syncOfflineVisit(setup.visit, setup.patient)

        assertEquals(OfflineVisitSyncResult.Status.SYNCED, result.status)
        val sent = sentVisit()
        assertEquals(millis("2026-11-25T13:00:00.000+0200"), millis(sent["startDatetime"].asString))
        assertEquals(millis("2026-11-25T13:10:00.000+0200"), millis(sent["stopDatetime"].asString))

        assertEquals("46fa593e-b656-484e-9095-517c4ae8f193", setup.form.visit)
        assertEquals(millis("2026-11-25T13:10:00.000+0200"), millis(setup.form.encounterDatetime))
        assertEquals("2026-11-25T13:10:00.000", setup.form.observations[0].obsDatetime)
        verify { setup.encounterCreateRoomDAO.updateExistingEncounter(setup.form) }
        verify { setup.enrollments.alignEnrollmentsWithVisit(7L, any(), any()) }
    }

    /**
     * The server stores times to the second. A visit sent as ending at 11:24:41.470, the form's
     * time, is stored as ending at 11:24:41, and the form at 11:24:41.470 was then rejected as
     * being after the visit's end. Everything goes to the whole second.
     */
    @Test
    fun `syncOfflineVisit sends the visit and its form to the whole second`() {
        enqueueMockResponse("mocked_responses/VisitRepository/GetVisit.json")
        val setup = offlineVisitSetup(start = "2026-12-24T11:24:20.631+0530", formAt = "2026-12-24T11:24:41.470+0530",
            obsAt = "2026-12-24T11:24:41.471")

        visitRepository.syncOfflineVisit(setup.visit, setup.patient)

        val sent = sentVisit()
        assertEquals(millis("2026-12-24T11:24:20.000+0530"), millis(sent["startDatetime"].asString))
        assertEquals(millis("2026-12-24T11:24:41.000+0530"), millis(sent["stopDatetime"].asString))
        assertEquals(millis("2026-12-24T11:24:41.000+0530"), millis(setup.form.encounterDatetime))
    }

    @Test
    fun `syncOfflineVisit with no form closes the visit 30 minutes after it started`() {
        enqueueMockResponse("mocked_responses/VisitRepository/GetVisit.json")
        val setup = offlineVisitSetup(start = "2026-11-25T13:00:00.000+0200", formAt = null, obsAt = null)

        visitRepository.syncOfflineVisit(setup.visit, setup.patient)

        assertEquals(millis("2026-11-25T13:30:00.000+0200"), millis(sentVisit()["stopDatetime"].asString))
    }

    /**
     * The example agreed with the clinic: web visits 9:00-9:20 (closed) and 11:00-open, mobile
     * visit 13:00-13:30 recorded offline. It is saved as 8:29-8:59, and its form and enrollments
     * move with it; the web visits are left alone.
     */
    @Test
    fun `syncOfflineVisit moves an overlapping visit before the first visit of the day`() {
        mockWebServer.enqueue(MockResponse().setResponseCode(400).setBody(OVERLAP_ERROR))
        mockWebServer.enqueue(MockResponse().setResponseCode(200).setBody(serverVisits(
            "2026-11-25T09:00:00.000+0200" to "2026-11-25T09:20:00.000+0200",
            "2026-11-25T11:00:00.000+0200" to null
        )))
        enqueueMockResponse("mocked_responses/VisitRepository/GetVisit.json")
        val setup = offlineVisitSetup(start = "2026-11-25T13:00:00.000+0200", formAt = "2026-11-25T13:30:00.000+0200",
            obsAt = "2026-11-25T13:30:00.000")

        val result = visitRepository.syncOfflineVisit(setup.visit, setup.patient)

        assertEquals(OfflineVisitSyncResult.Status.MOVED, result.status)
        assertEquals(3, mockWebServer.requestCount)
        mockWebServer.takeRequest() // the rejected create
        val lookup = mockWebServer.takeRequest()
        assertEquals("GET", lookup.method)
        val moved = sentVisit()
        assertEquals(millis("2026-11-25T08:29:00.000+0200"), millis(moved["startDatetime"].asString))
        assertEquals(millis("2026-11-25T08:59:00.000+0200"), millis(moved["stopDatetime"].asString))

        assertEquals(millis("2026-11-25T08:59:00.000+0200"), millis(setup.form.encounterDatetime))
        // obsDatetime is the device's local time with no offset; it moves by the same 4h31m.
        assertEquals(
            org.joda.time.LocalDateTime.parse("2026-11-25T13:30:00.000").minusMinutes(4 * 60 + 31).toString(),
            setup.form.observations[0].obsDatetime
        )
        val enrolled = slot<String>()
        val completed = slot<String>()
        verify { setup.enrollments.alignEnrollmentsWithVisit(7L, capture(enrolled), capture(completed)) }
        assertEquals(millis("2026-11-25T08:29:00.000+0200"), millis(enrolled.captured))
        assertEquals(millis("2026-11-25T08:59:00.000+0200"), millis(completed.captured))
    }

    @Test
    fun `syncOfflineVisit reports a conflict when the moved visit still overlaps`() {
        mockWebServer.enqueue(MockResponse().setResponseCode(400).setBody(OVERLAP_ERROR))
        mockWebServer.enqueue(MockResponse().setResponseCode(200).setBody(serverVisits(
            "2026-11-25T11:00:00.000+0200" to null
        )))
        mockWebServer.enqueue(MockResponse().setResponseCode(400).setBody(OVERLAP_ERROR))
        val setup = offlineVisitSetup(start = "2026-11-25T13:00:00.000+0200", formAt = null, obsAt = null)

        val result = visitRepository.syncOfflineVisit(setup.visit, setup.patient)

        assertEquals(OfflineVisitSyncResult.Status.CONFLICT, result.status)
        assertEquals(OfflineVisitTiming.ConflictKind.STILL_OVERLAPS, result.conflictKind)
        assertEquals(3, mockWebServer.requestCount)
        verify(exactly = 0) { setup.visitDAO.saveOrUpdate(any(), any()) }
    }

    @Test
    fun `syncOfflineVisit reports a conflict when there is no room before the first visit`() {
        mockWebServer.enqueue(MockResponse().setResponseCode(400).setBody(OVERLAP_ERROR))
        mockWebServer.enqueue(MockResponse().setResponseCode(200).setBody(serverVisits(
            "2026-11-25T00:10:00.000+0200" to "2026-11-25T00:20:00.000+0200"
        )))
        val setup = offlineVisitSetup(start = "2026-11-25T13:00:00.000+0200", formAt = null, obsAt = null)

        val result = visitRepository.syncOfflineVisit(setup.visit, setup.patient)

        assertEquals(OfflineVisitTiming.ConflictKind.NO_ROOM_BEFORE_FIRST_VISIT, result.conflictKind)
        assertEquals(2, mockWebServer.requestCount)
    }

    @Test
    fun `syncOfflineVisit leaves the visit for the next sync on any other error`() {
        mockWebServer.enqueue(MockResponse().setResponseCode(500).setBody("Internal Server Error"))
        mockWebServer.enqueue(MockResponse().setResponseCode(200).setBody(serverVisits()))
        val setup = offlineVisitSetup(start = "2026-11-25T13:00:00.000+0200", formAt = null, obsAt = null)

        val result = visitRepository.syncOfflineVisit(setup.visit, setup.patient)

        assertEquals(OfflineVisitSyncResult.Status.PENDING, result.status)
        assertEquals(2, mockWebServer.requestCount)
        // The uuid is only lent to the request: locally the visit must still read as unsynced.
        assertNull(setup.visit.uuid)
        verify(exactly = 0) { setup.visitDAO.saveOrUpdate(any(), any()) }
    }

    @Test
    fun `syncOfflineVisit leaves the visit for the next sync when the server cannot be reached for the lookup either`() {
        mockWebServer.enqueue(MockResponse().setResponseCode(500).setBody("Internal Server Error"))
        mockWebServer.enqueue(MockResponse().setResponseCode(500).setBody("Internal Server Error"))
        val setup = offlineVisitSetup(start = "2026-11-25T13:00:00.000+0200", formAt = null, obsAt = null)

        val result = visitRepository.syncOfflineVisit(setup.visit, setup.patient)

        assertEquals(OfflineVisitSyncResult.Status.PENDING, result.status)
        assertEquals("Internal Server Error", result.detail)
    }

    @Test
    fun `syncOfflineVisit records the visit's own uuid on the device before sending it under that uuid`() {
        enqueueMockResponse("mocked_responses/VisitRepository/GetVisit.json")
        val setup = offlineVisitSetup(start = "2026-11-25T13:00:00.000+0200", formAt = null, obsAt = null)

        visitRepository.syncOfflineVisit(setup.visit, setup.patient)

        val recorded = slot<String>()
        verify { setup.visitDAO.setClientUuid(7L, capture(recorded)) }
        assertEquals(recorded.captured, sentVisit()["uuid"].asString)
    }

    @Test
    fun `syncOfflineVisit sends a visit again under the uuid it was first given`() {
        enqueueMockResponse("mocked_responses/VisitRepository/GetVisit.json")
        val setup = offlineVisitSetup(start = "2026-11-25T13:00:00.000+0200", formAt = null, obsAt = null)
        setup.visit.clientUuid = OWN_UUID

        visitRepository.syncOfflineVisit(setup.visit, setup.patient)

        assertEquals(OWN_UUID, sentVisit()["uuid"].asString)
        verify(exactly = 0) { setup.visitDAO.setClientUuid(any(), any()) }
    }

    @Test
    fun `syncOfflineVisit does not send a visit whose uuid could not be recorded`() {
        val setup = offlineVisitSetup(start = "2026-11-25T13:00:00.000+0200", formAt = null, obsAt = null)
        every { setup.visitDAO.setClientUuid(any(), any()) } returns false

        val result = visitRepository.syncOfflineVisit(setup.visit, setup.patient)

        assertEquals(OfflineVisitSyncResult.Status.PENDING, result.status)
        assertEquals(0, mockWebServer.requestCount)
    }

    /**
     * An earlier sync moved the visit to 8:29-8:59 and the server saved it, but the reply never
     * arrived. Sent again it is rejected as an overlap; it must be recognised by its uuid and taken
     * as it is on the server, not moved and saved a second time.
     */
    @Test
    fun `syncOfflineVisit takes its own visit already on the server instead of creating a duplicate`() {
        mockWebServer.enqueue(MockResponse().setResponseCode(400).setBody(OVERLAP_ERROR))
        mockWebServer.enqueue(MockResponse().setResponseCode(200).setBody(serverVisitsWithUuids(
            Triple(OWN_UUID, "2026-11-25T08:29:00.000+0200", "2026-11-25T08:59:00.000+0200"),
            Triple("web-visit", "2026-11-25T09:00:00.000+0200", "2026-11-25T09:20:00.000+0200"),
            Triple("web-visit-2", "2026-11-25T11:00:00.000+0200", null)
        )))
        val setup = offlineVisitSetup(start = "2026-11-25T13:00:00.000+0200", formAt = "2026-11-25T13:30:00.000+0200",
            obsAt = "2026-11-25T13:30:00.000")
        setup.visit.clientUuid = OWN_UUID

        val result = visitRepository.syncOfflineVisit(setup.visit, setup.patient)

        assertEquals(OfflineVisitSyncResult.Status.MOVED, result.status)
        assertEquals(2, mockWebServer.requestCount) // the rejected create and the lookup - no second create
        assertEquals(OWN_UUID, setup.form.visit)
        assertEquals(millis("2026-11-25T08:59:00.000+0200"), millis(setup.form.encounterDatetime))
        assertEquals(
            org.joda.time.LocalDateTime.parse("2026-11-25T13:30:00.000").minusMinutes(4 * 60 + 31).toString(),
            setup.form.observations[0].obsDatetime
        )
        val enrolled = slot<String>()
        val completed = slot<String>()
        verify { setup.enrollments.alignEnrollmentsWithVisit(7L, capture(enrolled), capture(completed)) }
        assertEquals(millis("2026-11-25T08:29:00.000+0200"), millis(enrolled.captured))
        assertEquals(millis("2026-11-25T08:59:00.000+0200"), millis(completed.captured))
        val saved = slot<Visit>()
        verify { setup.visitDAO.saveOrUpdate(capture(saved), 1L) }
        assertEquals(OWN_UUID, saved.captured.uuid)
        assertEquals(7L, saved.captured.id)
    }

    /** The server answers a create under a uuid it already has with a duplicate-key error. */
    @Test
    fun `syncOfflineVisit takes its own visit already on the server when rejected as a duplicate`() {
        mockWebServer.enqueue(MockResponse().setResponseCode(500).setBody(
            """{"error":{"message":"[could not execute statement => Duplicate entry '$OWN_UUID' for key 'uuid']"}}"""))
        mockWebServer.enqueue(MockResponse().setResponseCode(200).setBody(serverVisitsWithUuids(
            Triple(OWN_UUID, "2026-11-25T13:00:00.000+0200", "2026-11-25T13:10:00.000+0200")
        )))
        val setup = offlineVisitSetup(start = "2026-11-25T13:00:00.000+0200", formAt = "2026-11-25T13:10:00.000+0200",
            obsAt = "2026-11-25T13:10:00.000")
        setup.visit.clientUuid = OWN_UUID

        val result = visitRepository.syncOfflineVisit(setup.visit, setup.patient)

        assertEquals(OfflineVisitSyncResult.Status.SYNCED, result.status)
        assertEquals(2, mockWebServer.requestCount)
        assertEquals(OWN_UUID, setup.form.visit)
        assertEquals(millis("2026-11-25T13:10:00.000+0200"), millis(setup.form.encounterDatetime))
        assertEquals("2026-11-25T13:10:00.000", setup.form.observations[0].obsDatetime)
    }

    /**
     * A web visit started at exactly the same second, even with the same end, is still someone
     * else's visit: only the uuid identifies the device's own, so this one is moved as usual.
     */
    @Test
    fun `syncOfflineVisit never takes a web visit at the same times for its own`() {
        mockWebServer.enqueue(MockResponse().setResponseCode(400).setBody(OVERLAP_ERROR))
        mockWebServer.enqueue(MockResponse().setResponseCode(200).setBody(serverVisitsWithUuids(
            Triple("web-visit", "2026-11-25T13:00:00.000+0200", "2026-11-25T13:30:00.000+0200")
        )))
        enqueueMockResponse("mocked_responses/VisitRepository/GetVisit.json")
        val setup = offlineVisitSetup(start = "2026-11-25T13:00:00.000+0200", formAt = "2026-11-25T13:30:00.000+0200",
            obsAt = "2026-11-25T13:30:00.000")
        setup.visit.clientUuid = OWN_UUID

        val result = visitRepository.syncOfflineVisit(setup.visit, setup.patient)

        assertEquals(OfflineVisitSyncResult.Status.MOVED, result.status)
        assertEquals(3, mockWebServer.requestCount)
        mockWebServer.takeRequest() // the rejected create
        mockWebServer.takeRequest() // the lookup
        val moved = sentVisit()
        assertEquals(OWN_UUID, moved["uuid"].asString)
        assertEquals(millis("2026-11-25T12:29:00.000+0200"), millis(moved["startDatetime"].asString))
        assertEquals(millis("2026-11-25T12:59:00.000+0200"), millis(moved["stopDatetime"].asString))
    }

    @Test
    fun `a form belongs to the latest visit started before it was filled in`() {
        val morning = Visit().apply { id = 1L; startDatetime = "2026-11-25T08:00:00.000+0200" }
        val afternoon = Visit().apply { id = 2L; startDatetime = "2026-11-25T13:00:00.000+0200" }
        val visits = listOf(afternoon, morning)

        assertEquals(1L, VisitRepository.owningVisitId(millis("2026-11-25T09:00:00.000+0200"), visits))
        assertEquals(2L, VisitRepository.owningVisitId(millis("2026-11-25T13:05:00.000+0200"), visits))
        assertEquals(1L, VisitRepository.owningVisitId(millis("2026-11-25T07:00:00.000+0200"), visits))
        assertEquals(2L, VisitRepository.owningVisitId(null, visits))
    }

    private class OfflineVisitSetup(
        val visit: Visit,
        val patient: Patient,
        val form: Encountercreate,
        val visitDAO: VisitDAO,
        val encounterCreateRoomDAO: EncounterCreateRoomDAO,
        val enrollments: ProgramEnrollmentRepository
    )

    /** A synced patient (local id 1) with one offline visit (local id 7) and, if [formAt], its form. */
    private fun offlineVisitSetup(start: String, formAt: String?, obsAt: String?): OfflineVisitSetup {
        visitRepository.restApi = visitApi
        mockkStatic(NetworkUtils::class)
        every { NetworkUtils.isOnline() } returns true

        val patient: Patient = mockk(relaxed = true)
        every { patient.id } returns 1L
        every { patient.uuid } returns "patient-uuid"
        every { patient.isSynced } returns true

        val visit = Visit().apply {
            id = 7L
            startDatetime = start
            this.patient = patient
            location = LocationEntity("Deir Al-Balah PHCC").apply { uuid = "location-uuid" }
            visitType = VisitType().apply { uuid = "visit-type-uuid" }
        }

        val visitDAO: VisitDAO = mockk(relaxed = true)
        // A web visit downloaded after the patient was linked, started just before the form: it
        // must not claim the form.
        val downloadedWebVisit = Visit().apply {
            id = 8L
            uuid = "web-visit-uuid"
            startDatetime = "2026-11-25T13:05:00.000+0200"
        }
        every { visitDAO.getVisitsByPatientID(1L) } returns Observable.just(listOf(downloadedWebVisit, visit))
        every { visitDAO.saveOrUpdate(any(), any()) } returns Observable.just(7L)
        every { visitDAO.setClientUuid(any(), any()) } returns true
        visitRepository.visitDAO = visitDAO

        val form = Encountercreate().apply {
            id = 3L
            patientId = 1L
            encounterDatetime = formAt
            observations = listOf(Obscreate().apply { concept = "concept-uuid"; value = "x"; obsDatetime = obsAt })
        }
        val encounterCreateRoomDAO: EncounterCreateRoomDAO = mockk(relaxed = true)
        every { encounterCreateRoomDAO.getCreatedEncountersByPatientId(1L) } returns
            if (formAt != null) listOf(form) else emptyList()
        val db: AppDatabase = mockk(relaxed = true)
        every { db.encounterCreateRoomDAO() } returns encounterCreateRoomDAO
        visitRepository.db = db

        val enrollments: ProgramEnrollmentRepository = mockk(relaxed = true)
        visitRepository.programEnrollmentRepository = enrollments

        return OfflineVisitSetup(visit, patient, form, visitDAO, encounterCreateRoomDAO, enrollments)
    }

    /** The body of the next visit create the server received. */
    private fun sentVisit(): JsonObject {
        var request = mockWebServer.takeRequest()
        while (request.method != "POST") request = mockWebServer.takeRequest()
        return JsonParser.parseString(request.body.readUtf8()).asJsonObject
    }

    private fun millis(dateTime: String?): Long? = DateUtils.convertTime(dateTime)

    private fun serverVisitsWithUuids(vararg visits: Triple<String, String, String?>): String {
        val results = visits.map { (uuid, start, stop) ->
            """{"uuid":"$uuid","startDatetime":"$start","stopDatetime":${if (stop == null) "null" else "\"$stop\""}}"""
        }
        return """{"results":[${results.joinToString(",")}]}"""
    }

    private fun serverVisits(vararg visits: Pair<String, String?>): String {
        val results = visits.mapIndexed { index, (start, stop) ->
            """{"uuid":"web-visit-$index","startDatetime":"$start","stopDatetime":${if (stop == null) "null" else "\"$stop\""}}"""
        }
        return """{"results":[${results.joinToString(",")}]}"""
    }

    fun `endVisit success return true`(){
        enqueueMockResponse("mocked_responses/VisitRepository/GetVisit.json")

        visitRepository.restApi = visitApi

        val visitDAO: VisitDAO = mockk(relaxed = true)
        every { visitDAO.saveOrUpdate(any(), any()) } returns Observable.just(55L)
        visitRepository.visitDAO = visitDAO
        mockkStatic(DateUtils::class)
        every { DateUtils.convertTime(System.currentTimeMillis(), DateUtils.OPEN_MRS_REQUEST_FORMAT) } returns "fakeTime"

        val visit: Visit = mockk(relaxed = true)
        every { visit.uuid } returns "fakeVisitUuid"
        val result = visitRepository.endVisit(visit).toBlocking().first()

        assertNotEquals(false, result)
    }

    @Test
    fun `getVisitType success return visitTypes`(){
        enqueueMockResponse("mocked_responses/VisitRepository/GetVisitType.json")

        visitRepository.restApi = visitApi
        visitRepository.visitDAO = mockk(relaxed = true)

        val visit = visitRepository.visitType.toBlocking().first()

        assertEquals(visit.uuid, "7b0f5697-27e3-40c4-8bae-f4049abfb4ed")
    }

    @Test
    fun `getVisitsByLocationAndSaveLocally success return list of visits`(){
        enqueueMockResponse("mocked_responses/VisitRepository/VisitsGet-success.json")

        visitRepository.restApi = visitApi
        visitRepository.visitDAO = mockk(relaxed = true)

        val patient: Patient = mockk(relaxed = true)
        every { patient.uuid} returns "c0cbe231-deb8-4cfa-89b4-8fb4570685fc"
        val locationUuid = "8d6c993e-c2cc-11de-8d13-0010c6dffd0f"

        val visit = visitRepository.getVisitsByLocationAndSaveLocally(patient, locationUuid).toBlocking().first().get(0)

        assertEquals(visit.location.uuid, "8d6c993e-c2cc-11de-8d13-0010c6dffd0f")
    }

    @Test
    fun `getVisitsByLocationAndDateAndSaveLocally success return list of visits`(){
        enqueueMockResponse("mocked_responses/VisitRepository/VisitsGet-success.json")

        visitRepository.restApi = visitApi
        visitRepository.visitDAO = mockk(relaxed = true)

        val patient: Patient = mockk(relaxed = true)
        every { patient.uuid} returns "c0cbe231-deb8-4cfa-89b4-8fb4570685fc"
        val locationUuid = "8d6c993e-c2cc-11de-8d13-0010c6dffd0f"
        val fromStartDate = "2023-08-01T08:25:30Z"

        val visit = visitRepository.getVisitsByLocationAndDateAndSaveLocally(patient, locationUuid, fromStartDate).toBlocking().first().get(0)

        assertEquals(visit.location.uuid, "8d6c993e-c2cc-11de-8d13-0010c6dffd0f")
    }

    @Test
    fun `getVisitsByDateAndSaveLocally success return list of visits`(){
        enqueueMockResponse("mocked_responses/VisitRepository/VisitsGet-success.json")

        visitRepository.restApi = visitApi
        visitRepository.visitDAO = mockk(relaxed = true)

        val patient: Patient = mockk(relaxed = true)
        every { patient.uuid} returns "c0cbe231-deb8-4cfa-89b4-8fb4570685fc"
        val fromStartDate = "2023-08-01T08:25:30Z"

        val visit = visitRepository.getVisitsByDateAndSaveLocally(patient, fromStartDate).toBlocking().first().get(0)

        assertEquals(visit.location.uuid, "8d6c993e-c2cc-11de-8d13-0010c6dffd0f")
    }

    @Test
    fun `getActiveVisitsByLocationAndSaveLocally success return list of visits`(){
        enqueueMockResponse("mocked_responses/VisitRepository/VisitsGet-success.json")

        visitRepository.restApi = visitApi
        visitRepository.visitDAO = mockk(relaxed = true)

        val patient: Patient = mockk(relaxed = true)
        every { patient.uuid} returns "c0cbe231-deb8-4cfa-89b4-8fb4570685fc"
        val locationUuid = "8d6c993e-c2cc-11de-8d13-0010c6dffd0f"

        val visit = visitRepository.getActiveVisitsByLocationAndSaveLocally(patient, locationUuid).toBlocking().first().get(0)

        assertEquals(visit.location.uuid, "8d6c993e-c2cc-11de-8d13-0010c6dffd0f")
    }

    @Test
    fun `getActiveVisitsByLocationAndDateAndSaveLocally success return list of visits`(){
        enqueueMockResponse("mocked_responses/VisitRepository/VisitsGet-success.json")

        visitRepository.restApi = visitApi
        visitRepository.visitDAO = mockk(relaxed = true)

        val patient: Patient = mockk(relaxed = true)
        every { patient.uuid} returns "c0cbe231-deb8-4cfa-89b4-8fb4570685fc"
        val locationUuid = "8d6c993e-c2cc-11de-8d13-0010c6dffd0f"
        val fromStartDate = "2023-08-01T08:25:30Z"

        val visit = visitRepository.getActiveVisitsByLocationAndDateAndSaveLocally(patient, locationUuid, fromStartDate).toBlocking().first().get(0)

        assertEquals(visit.location.uuid, "8d6c993e-c2cc-11de-8d13-0010c6dffd0f")
    }

    fun enqueueMockResponse(fileName: String) {
        javaClass.classLoader?.let {
            val inputStream = it.getResourceAsStream(fileName)
            val source = inputStream.source().buffer()
            val mockResponse = MockResponse()
            mockResponse.setBody(source.readString(Charsets.UTF_8))
            mockResponse.setResponseCode(200)
            mockWebServer.enqueue(mockResponse)
        }
    }

    companion object {
        /** The uuid a device chose for its visit before sending it. */
        private const val OWN_UUID = "0f6e4b8a-3c1d-4e2f-9a7b-5c6d7e8f9a0b"

        /** How the server rejects a visit that overlaps another visit of the same patient. */
        private const val OVERLAP_ERROR = "{\"error\":{\"message\":\"Invalid Submission\",\"code\":\"webservices.rest.error.invalid.submission\",\"globalErrors\":[],\"fieldErrors\":{\"startDatetime\":[{\"code\":\"Visit.visitCannotOverlapAnotherVisitOfTheSamePatient\",\"message\":\"This visit overlaps with another visit of the same patient.\"}]}}}"
    }
}
