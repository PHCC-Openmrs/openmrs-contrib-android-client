package org.openmrs.mobile.utilities

import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class SyncProgressTest {

    private var now = 1_000_000L

    @Before
    fun setUp() {
        SyncProgress.reset()
        SyncProgress.clock = { now }
    }

    @After
    fun tearDown() {
        SyncProgress.reset()
        SyncProgress.clock = System::currentTimeMillis
    }

    @Test
    fun `running from the trigger until its chain finishes`() {
        assertFalse(SyncProgress.isRunning())
        SyncProgress.started()
        assertTrue(SyncProgress.isRunning())
        SyncProgress.finished()
        assertFalse(SyncProgress.isRunning())
    }

    @Test
    fun `still running while a second triggered sync has not finished`() {
        SyncProgress.started()
        SyncProgress.started()
        SyncProgress.finished()
        assertTrue(SyncProgress.isRunning())
        SyncProgress.finished()
        assertFalse(SyncProgress.isRunning())
    }

    @Test
    fun `a sync that stops reporting no longer blocks the sync button`() {
        SyncProgress.started()
        now += SyncProgress.STALE_AFTER_MS - 1
        assertTrue(SyncProgress.isRunning())
        SyncProgress.stillWorking()
        now += SyncProgress.STALE_AFTER_MS - 1
        assertTrue(SyncProgress.isRunning())
        now += 1
        assertFalse(SyncProgress.isRunning())
    }

    @Test
    fun `a new sync after an abandoned one starts counting afresh`() {
        SyncProgress.started()
        now += SyncProgress.STALE_AFTER_MS
        SyncProgress.started()
        SyncProgress.finished()
        assertFalse(SyncProgress.isRunning())
    }

    @Test
    fun `a stray finish never goes below zero`() {
        SyncProgress.finished()
        SyncProgress.started()
        assertTrue(SyncProgress.isRunning())
    }
}
