package org.openmrs.mobile.utilities

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.localbroadcastmanager.content.LocalBroadcastManager
import com.openmrs.android_sdk.library.OpenmrsAndroid
import com.openmrs.android_sdk.library.dao.PatientDAO
import com.openmrs.android_sdk.library.dao.ProgramEnrollmentDAO
import com.openmrs.android_sdk.library.dao.VisitDAO
import com.openmrs.android_sdk.library.databases.AppDatabase
import com.openmrs.android_sdk.utilities.ToastUtil
import org.openmrs.mobile.R
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Offline is the app's default mode for a logged-in user (see OpenMRS.onCreate): the user - or
 * connectivity coming back - turns sync on, everything is uploaded, and the app then drops back
 * to offline by itself. This is that last step, called once the whole
 * PatientService -> VisitService -> ProgramEnrollmentService -> EncounterService chain has run.
 */
@Singleton
class SyncModeManager @Inject constructor(
    private val patientDAO: PatientDAO,
    private val visitDAO: VisitDAO,
    private val programEnrollmentDAO: ProgramEnrollmentDAO
) {

    /** How long sync stays on after a sync, before switching to offline. */
    internal var switchDelayMs = SWITCH_DELAY_MS

    /**
     * Local ids of visits VisitService reported as conflicts during the current sync. It has
     * already told the user about those, and syncing again won't fix them, so they are left out of
     * the end-of-sync count.
     */
    private val conflictVisitIds: MutableSet<Long> = java.util.Collections.synchronizedSet(HashSet())

    /** Runs a toast on the main thread: a sync service's worker thread ends as soon as it returns. */
    internal var postToMain: (Runnable) -> Unit = { Handler(Looper.getMainLooper()).post(it) }

    /** Shows what was left behind in a box the user closes - see [SyncProblemNotifier]. */
    internal var reportProblem: (Context, String) -> Unit = SyncProblemNotifier::show

    /**
     * Ends a sync: switches back to offline mode and says how it went.
     *
     * - Everything uploaded: "All data synced".
     * - Visits, forms or service enrollments left behind - an upload failed, or the network was
     *   lost on the way: the user is told how many patients still have data on the device, so
     *   they tap sync again rather than fill the forms in a second time.
     * - Only patients that could not be synced, or visits in conflict, are left: PatientService
     *   and VisitService have already said which and why, so nothing more is shown.
     *
     * Switching to offline even when something is left means the next tap on the sync button
     * syncs again; left online, that tap would switch sync off instead. Nothing happens while
     * another triggered sync is still on its way (it ends here too), or when sync was already off.
     */
    /** VisitService could not place this visit and has told the user so. */
    fun visitInConflict(visitId: Long?) {
        if (visitId != null) conflictVisitIds += visitId
    }

    fun syncFinished(context: Context) {
        if (!OpenmrsAndroid.getSyncState() || SyncProgress.isRunning()) return
        leftOver(context) ?: return

        // A short pause before switching, so the user sees that a sync actually happened rather
        // than the cloud icon flipping straight back - then checked again, in case a new sync was
        // started (or sync was switched off) in the meantime. Called on a sync service's
        // background thread, so the wait blocks nothing the user sees.
        if (switchDelayMs > 0) Thread.sleep(switchDelayMs)
        if (!OpenmrsAndroid.getSyncState() || SyncProgress.isRunning()) return
        val left = leftOver(context) ?: return

        OpenmrsAndroid.setSyncState(false)
        conflictVisitIds.clear()
        when {
            left.nothing -> postToMain(Runnable { ToastUtil.notify(R.string.sync_completed_switched_offline) })
            left.patientsWaiting > 0 -> reportProblem(context,
                context.applicationContext.getString(R.string.sync_data_left_on_device, left.patientsWaiting))
        }
        LocalBroadcastManager.getInstance(context).sendBroadcast(Intent(ACTION_SYNC_STATE_CHANGED))
    }

    /** What is still on the device after a sync, or null if that can't be read. */
    private fun leftOver(context: Context): LeftOver? = try {
        val unsyncedPatients = patientDAO.unSyncedPatients.mapNotNull { it.id }.toSet()
        val unsyncedVisits = visitDAO.getUnsyncedVisits()
        val forms = AppDatabase.getDatabase(context).encounterCreateRoomDAO().getAllCreatedEncounters().filter { !it.synced }
        val enrollments = programEnrollmentDAO.getUnsyncedEnrollments()

        val conflicts = synchronized(conflictVisitIds) { conflictVisitIds.toSet() }
        val patientsWithConflict = unsyncedVisits.filter { it.id in conflicts }.mapNotNull { it.patientOrNull()?.id }.toSet()

        // Patients that could not be synced have had their own message; so have visits in
        // conflict, along with the forms and enrollments that belong to them. Anything else left
        // is only waiting for another sync.
        val waiting = HashSet<Long>()
        unsyncedVisits.filter { it.id !in conflicts }.mapNotNullTo(waiting) { it.patientOrNull()?.id }
        // A form with a visit uuid belongs to a visit already on the server; one without, to the
        // patient's unsynced visit.
        forms.filter { form -> form.visit?.isNotEmpty() == true || form.patientId !in patientsWithConflict }
            .mapNotNullTo(waiting) { it.patientId }
        enrollments.filter { it.visitId == null || it.visitId !in conflicts }.mapTo(waiting) { it.patientId }
        waiting.removeAll(unsyncedPatients)

        LeftOver(
            nothing = unsyncedPatients.isEmpty() && unsyncedVisits.isEmpty() && forms.isEmpty() && enrollments.isEmpty(),
            patientsWaiting = waiting.size
        )
    } catch (e: Exception) {
        // Can't tell - staying online is the safe side.
        Log.e(TAG, "Could not check for pending sync data, staying online", e)
        null
    }

    private class LeftOver(val nothing: Boolean, val patientsWaiting: Int)

    companion object {
        const val ACTION_SYNC_STATE_CHANGED = "org.openmrs.mobile.intent.action.SYNC_STATE_CHANGED"
        private const val SWITCH_DELAY_MS = 3000L
        private const val TAG = "SyncModeManager"
    }
}
