package org.openmrs.mobile.utilities

/**
 * Whether a sync - one run of the PatientService -> VisitService -> ProgramEnrollmentService ->
 * EncounterService chain - is under way, so the sync button cannot switch sync off half-way
 * through. Switched off mid-run, every stage still to come sees the app as offline and quietly
 * leaves its uploads for later: some patients sync and the rest stay on the device, with nothing
 * telling the user.
 *
 * Every trigger starts one run ([started]) and every run ends in EncounterService ([finished]).
 * Each stage reports [stillWorking] as it goes. If a run stops reporting for [STALE_AFTER_MS] -
 * the process was killed half-way, or a stage crashed - it no longer counts as running, so the
 * sync button can never be blocked for good.
 */
object SyncProgress {

    /** Longer than one upload can take (connect + read timeouts of 60 s each). */
    internal const val STALE_AFTER_MS = 3 * 60 * 1000L

    private var runs = 0
    private var lastActivityMs = 0L

    /** Overridable in tests. */
    internal var clock: () -> Long = System::currentTimeMillis

    /** A sync was triggered; its chain will end with [finished]. */
    @JvmStatic
    @Synchronized
    fun started() {
        if (!isRunningLocked()) runs = 0
        runs++
        lastActivityMs = clock()
    }

    /** A stage of a running sync is still at work. */
    @JvmStatic
    @Synchronized
    fun stillWorking() {
        if (runs > 0) lastActivityMs = clock()
    }

    /** A run of the chain has ended. */
    @JvmStatic
    @Synchronized
    fun finished() {
        if (runs > 0) runs--
    }

    @JvmStatic
    @Synchronized
    fun isRunning(): Boolean = isRunningLocked()

    private fun isRunningLocked() = runs > 0 && clock() - lastActivityMs < STALE_AFTER_MS

    @Synchronized
    internal fun reset() {
        runs = 0
        lastActivityMs = 0L
    }
}
