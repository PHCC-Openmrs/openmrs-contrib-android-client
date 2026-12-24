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

import com.openmrs.android_sdk.utilities.OfflineVisitTiming.ConflictKind

/**
 * What happened when [VisitRepository.syncOfflineVisit] pushed a visit recorded offline.
 *
 * @property conflictKind why it cannot be synced, for [Status.CONFLICT]
 * @property detail what went wrong, for the log
 */
class OfflineVisitSyncResult private constructor(
    val status: Status,
    val conflictKind: ConflictKind?,
    val detail: String?
) {

    enum class Status {
        /** On the server with its own times. */
        SYNCED,

        /** On the server, moved before the patient's first visit of the day. */
        MOVED,

        /** Not sent yet (offline, patient not synced, a network or server error); retried on the next sync. */
        PENDING,

        /** The server will not take it even after moving it; the user has to look at it. */
        CONFLICT
    }

    companion object {
        @JvmStatic
        fun synced() = OfflineVisitSyncResult(Status.SYNCED, null, null)

        @JvmStatic
        fun moved() = OfflineVisitSyncResult(Status.MOVED, null, null)

        @JvmStatic
        fun pending(detail: String?) = OfflineVisitSyncResult(Status.PENDING, null, detail)

        @JvmStatic
        fun conflict(kind: ConflictKind, detail: String?) = OfflineVisitSyncResult(Status.CONFLICT, kind, detail)
    }
}
