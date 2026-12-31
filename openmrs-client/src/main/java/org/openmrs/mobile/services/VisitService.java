/*
 * This Source Code Form is subject to the terms of the Mozilla Public License,
 * v. 2.0. If a copy of the MPL was not distributed with this file, You can
 * obtain one at http://mozilla.org/MPL/2.0/. OpenMRS is also distributed under
 * the terms of the Healthcare Disclaimer located at http://openmrs.org/license.
 *
 * Copyright (C) OpenMRS Inc. OpenMRS is a registered trademark and the OpenMRS
 * graphic logo is a trademark of OpenMRS Inc.
 */

package org.openmrs.mobile.services;

import javax.inject.Inject;
import java.util.ArrayList;
import java.util.List;

import dagger.hilt.android.AndroidEntryPoint;
import android.app.IntentService;
import android.content.Intent;
import android.util.Log;

import com.openmrs.android_sdk.library.api.repository.OfflineVisitSyncResult;
import com.openmrs.android_sdk.library.api.repository.VisitRepository;
import com.openmrs.android_sdk.library.dao.VisitDAO;
import com.openmrs.android_sdk.library.models.Patient;
import com.openmrs.android_sdk.library.models.Visit;
import com.openmrs.android_sdk.utilities.NetworkUtils;
import com.openmrs.android_sdk.utilities.OfflineVisitTiming;

import org.openmrs.mobile.R;
import org.openmrs.mobile.utilities.SyncModeManager;
import org.openmrs.mobile.utilities.SyncProblemNotifier;
import org.openmrs.mobile.utilities.SyncProgress;

/**
 * Pushes visits that were started offline (or before their patient was synced) to the server,
 * once connectivity is back. Mirrors {@link PatientService} and {@link EncounterService}.
 *
 * <p>Each visit is closed as it is synced, and moved out of the way when it overlaps a visit
 * started on the web - see {@link VisitRepository#syncOfflineVisit}.
 */
@AndroidEntryPoint
public class VisitService extends IntentService {
    public static final String VISIT_SERVICE_TAG = "VISIT_SERVICE";

    @Inject
    VisitRepository visitRepository;
    @Inject
    VisitDAO visitDAO;
    @Inject
    SyncModeManager syncModeManager;

    public VisitService() {
        super("Sync Visits");
    }

    @Override
    protected void onHandleIntent(Intent intent) {
        try {
            if (!NetworkUtils.isOnline()) {
                Log.w(VISIT_SERVICE_TAG, "No internet connection, sync postponed");
                return;
            }

            List<Visit> unsyncedVisits = visitDAO.getUnsyncedVisits();
            if (unsyncedVisits.isEmpty()) {
                return;
            }

            Log.i(VISIT_SERVICE_TAG, "Found " + unsyncedVisits.size() + " unsynced visit(s)");
            List<String[]> conflicts = new ArrayList<>();
            for (Visit visit : unsyncedVisits) {
                SyncProgress.stillWorking();
                try {
                    Patient patient = visit.getPatient();
                    if (patient == null || patient.getId() == null || !patient.isSynced()) {
                        // Since this only ever runs after PatientService's own sync attempt has
                        // already fully completed (see the chained startService call below, and
                        // the matching one in PatientService), a patient still unsynced at this
                        // point genuinely failed to sync (e.g. a server error) rather than just
                        // being mid-flight - nothing more to do for this visit until that's
                        // resolved and the chain runs again.
                        continue;
                    }
                    OfflineVisitSyncResult result = visitRepository.syncOfflineVisit(visit, patient);
                    if (result.getStatus() == OfflineVisitSyncResult.Status.CONFLICT) {
                        syncModeManager.visitInConflict(visit.getId());
                        String patientName = patient.getName() != null ? patient.getName().getNameString() : "ID " + patient.getId();
                        conflicts.add(new String[]{patientName, describeConflict(result.getConflictKind())});
                    }
                } catch (Exception e) {
                    Log.e(VISIT_SERVICE_TAG, "Failed to sync visit " + visit.getId(), e);
                }
            }

            // A visit in conflict stays on the device and is tried again on every sync, but it
            // will not go through by itself - without this the user would never know.
            if (!conflicts.isEmpty()) {
                final int conflictCount = conflicts.size();
                final String firstName = conflicts.get(0)[0];
                final String firstReason = conflicts.get(0)[1];
                SyncProblemNotifier.show(this, getApplicationContext().getString(
                        R.string.visit_sync_conflict, conflictCount, firstName, firstReason));
            }
        } finally {
            // Chain straight into ProgramEnrollmentService (which in turn chains into
            // EncounterService), same reasoning as PatientService chaining into this service: one
            // trigger should cascade through the whole dependency chain.
            startService(new Intent(this, ProgramEnrollmentService.class));
        }
    }

    private String describeConflict(OfflineVisitTiming.ConflictKind kind) {
        if (kind == null) return getString(R.string.visit_sync_conflict_still_overlaps);
        switch (kind) {
            case UNREADABLE_START:
                return getString(R.string.visit_sync_conflict_unreadable_start);
            case NO_OTHER_VISIT_THAT_DAY:
                return getString(R.string.visit_sync_conflict_no_other_visit);
            case NO_ROOM_BEFORE_FIRST_VISIT:
                return getString(R.string.visit_sync_conflict_no_room);
            case STILL_OVERLAPS:
            default:
                return getString(R.string.visit_sync_conflict_still_overlaps);
        }
    }
}
