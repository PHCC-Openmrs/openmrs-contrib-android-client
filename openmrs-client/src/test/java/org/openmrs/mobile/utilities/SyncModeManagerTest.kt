package org.openmrs.mobile.utilities

import android.content.Context
import android.content.Intent
import androidx.localbroadcastmanager.content.LocalBroadcastManager
import com.openmrs.android_sdk.library.OpenmrsAndroid
import com.openmrs.android_sdk.library.dao.EncounterCreateRoomDAO
import com.openmrs.android_sdk.library.dao.PatientDAO
import com.openmrs.android_sdk.library.dao.ProgramEnrollmentDAO
import com.openmrs.android_sdk.library.dao.VisitDAO
import com.openmrs.android_sdk.library.databases.AppDatabase
import com.openmrs.android_sdk.library.databases.entities.ProgramEnrollmentCreateEntity
import com.openmrs.android_sdk.library.models.Encountercreate
import com.openmrs.android_sdk.library.models.Patient
import com.openmrs.android_sdk.library.models.Visit
import com.openmrs.android_sdk.utilities.ToastUtil
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.openmrs.mobile.R
import org.mockito.ArgumentMatchers.anyBoolean
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.MockedStatic
import org.mockito.Mockito.any
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockStatic
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`

class SyncModeManagerTest {

    private val context = mock(Context::class.java)
    private val patientDAO = mock(PatientDAO::class.java)
    private val visitDAO = mock(VisitDAO::class.java)
    private val programEnrollmentDAO = mock(ProgramEnrollmentDAO::class.java)
    private val encounterCreateRoomDAO = mock(EncounterCreateRoomDAO::class.java)
    private val broadcastManager = mock(LocalBroadcastManager::class.java)

    private lateinit var openmrsAndroid: MockedStatic<OpenmrsAndroid>
    private lateinit var toastUtil: MockedStatic<ToastUtil>
    private lateinit var appDatabase: MockedStatic<AppDatabase>
    private lateinit var localBroadcastManager: MockedStatic<LocalBroadcastManager>

    private val manager = SyncModeManager(patientDAO, visitDAO, programEnrollmentDAO).apply {
        switchDelayMs = 0
        postToMain = { it.run() }
        reportProblem = { _, message -> problems += message }
    }

    /** What the user was shown in the sync-problem box. */
    private val problems = mutableListOf<String>()

    @Before
    fun setUp() {
        SyncProgress.reset()
        openmrsAndroid = mockStatic(OpenmrsAndroid::class.java)
        toastUtil = mockStatic(ToastUtil::class.java)
        appDatabase = mockStatic(AppDatabase::class.java)
        localBroadcastManager = mockStatic(LocalBroadcastManager::class.java)

        val database = mock(AppDatabase::class.java)
        `when`(database.encounterCreateRoomDAO()).thenReturn(encounterCreateRoomDAO)
        `when`(context.applicationContext).thenReturn(context)
        `when`(context.getString(anyInt(), any())).thenAnswer { "data-left:" + it.getArgument<Any>(1) }
        appDatabase.`when`<AppDatabase> { AppDatabase.getDatabase(context) }.thenReturn(database)
        localBroadcastManager.`when`<LocalBroadcastManager> { LocalBroadcastManager.getInstance(context) }.thenReturn(broadcastManager)
        openmrsAndroid.`when`<Boolean> { OpenmrsAndroid.getSyncState() }.thenReturn(true)

        `when`(patientDAO.unSyncedPatients).thenReturn(emptyList())
        `when`(visitDAO.getUnsyncedVisits()).thenReturn(emptyList())
        `when`(programEnrollmentDAO.getUnsyncedEnrollments()).thenReturn(emptyList())
        `when`(encounterCreateRoomDAO.getAllCreatedEncounters()).thenReturn(listOf(Encountercreate().apply { synced = true }))
    }

    @After
    fun tearDown() {
        SyncProgress.reset()
        openmrsAndroid.close()
        toastUtil.close()
        appDatabase.close()
        localBroadcastManager.close()
    }

    @Test
    fun `switches to offline and says so once everything is uploaded`() {
        manager.syncFinished(context)

        assertSwitchedOffline()
        toastUtil.verify { ToastUtil.notify(R.string.sync_completed_switched_offline) }
    }

    @Test
    fun `tells how many patients still have forms when uploads were left behind`() {
        // Two forms of one patient and the enrollment of another - their patients and visits are
        // all on the server, so only these uploads of their own failed.
        `when`(encounterCreateRoomDAO.getAllCreatedEncounters()).thenReturn(listOf(
            Encountercreate().apply { patientId = 1L; visit = "visit-1" },
            Encountercreate().apply { patientId = 1L; visit = "visit-1" },
            Encountercreate().apply { patientId = 3L; visit = "visit-3"; synced = true }
        ))
        `when`(programEnrollmentDAO.getUnsyncedEnrollments()).thenReturn(listOf(
            ProgramEnrollmentCreateEntity().apply { patientId = 2L; visitId = 20L }
        ))

        manager.syncFinished(context)

        // Switched to offline, so the next tap on the sync button syncs again.
        assertSwitchedOffline()
        assertEquals(listOf("data-left:2"), problems)
    }

    @Test
    fun `says nothing more for patients that could not be synced or visits in conflict`() {
        // Their own services already said which and why, and another sync won't fix them.
        `when`(patientDAO.unSyncedPatients).thenReturn(listOf(Patient().apply { id = 1L }))
        `when`(visitDAO.getUnsyncedVisits()).thenReturn(listOf(Visit().apply { id = 20L; patient = Patient().apply { id = 2L } }))
        `when`(encounterCreateRoomDAO.getAllCreatedEncounters()).thenReturn(listOf(
            Encountercreate().apply { patientId = 1L },
            Encountercreate().apply { patientId = 2L }
        ))
        `when`(programEnrollmentDAO.getUnsyncedEnrollments()).thenReturn(listOf(
            ProgramEnrollmentCreateEntity().apply { patientId = 2L; visitId = 20L }
        ))
        manager.visitInConflict(20L)

        manager.syncFinished(context)

        assertSwitchedOffline()
        assertEquals(emptyList<String>(), problems)
        toastUtil.verify({ ToastUtil.notify(R.string.sync_completed_switched_offline) }, never())
    }

    @Test
    fun `counts a visit the network was lost before sending`() {
        // Its patient went up, then the connection dropped: VisitService never tried it.
        `when`(visitDAO.getUnsyncedVisits()).thenReturn(listOf(Visit().apply { id = 20L; patient = Patient().apply { id = 2L } }))
        `when`(encounterCreateRoomDAO.getAllCreatedEncounters()).thenReturn(listOf(Encountercreate().apply { patientId = 2L }))

        manager.syncFinished(context)

        assertSwitchedOffline()
        assertEquals(listOf("data-left:1"), problems)
    }

    @Test
    fun `counts a form of a synced visit even when the patient's other visit is in conflict`() {
        `when`(visitDAO.getUnsyncedVisits()).thenReturn(listOf(Visit().apply { id = 21L; patient = Patient().apply { id = 1L } }))
        `when`(encounterCreateRoomDAO.getAllCreatedEncounters()).thenReturn(listOf(
            Encountercreate().apply { patientId = 1L; visit = "synced-visit" },
            Encountercreate().apply { patientId = 1L }
        ))
        manager.visitInConflict(21L)

        manager.syncFinished(context)

        assertEquals(listOf("data-left:1"), problems)
    }

    @Test
    fun `forgets the conflicts of a finished sync`() {
        manager.visitInConflict(20L)
        manager.syncFinished(context)
        `when`(visitDAO.getUnsyncedVisits()).thenReturn(listOf(Visit().apply { id = 20L; patient = Patient().apply { id = 2L } }))

        manager.syncFinished(context)

        // Not reported as a conflict this time - e.g. the network dropped before it was tried.
        assertEquals(listOf("data-left:1"), problems)
    }

    @Test
    fun `waits for another sync that is still on its way`() {
        SyncProgress.started()

        manager.syncFinished(context)

        assertStayedOnline()
    }

    @Test
    fun `stays online when pending data can't be checked`() {
        `when`(visitDAO.getUnsyncedVisits()).thenThrow(RuntimeException("db closed"))

        manager.syncFinished(context)

        assertStayedOnline()
    }

    @Test
    fun `does nothing when already offline`() {
        openmrsAndroid.`when`<Boolean> { OpenmrsAndroid.getSyncState() }.thenReturn(false)

        manager.syncFinished(context)

        assertStayedOnline()
    }

    private fun assertSwitchedOffline() {
        openmrsAndroid.verify { OpenmrsAndroid.setSyncState(false) }
        verify(broadcastManager).sendBroadcast(any(Intent::class.java))
    }

    private fun assertStayedOnline() {
        openmrsAndroid.verify({ OpenmrsAndroid.setSyncState(anyBoolean()) }, times(0))
        verify(broadcastManager, never()).sendBroadcast(any(Intent::class.java))
        toastUtil.verifyNoInteractions()
        assertEquals(emptyList<String>(), problems)
    }
}
