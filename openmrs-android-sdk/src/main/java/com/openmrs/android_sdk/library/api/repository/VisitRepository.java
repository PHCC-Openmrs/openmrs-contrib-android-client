/*
 * The contents of this file are subject to the OpenMRS Public License
 * Version 1.0 (the "License"); you may not use this file except in
 * compliance with the License. You may obtain a copy of the License at
 * http://license.openmrs.org
 *
 * Software distributed under the License is distributed on an "AS IS"
 * basis, WITHOUT WARRANTY OF ANY KIND, either express or implied. See the
 * License for the specific language governing rights and limitations
 * under the License.
 *
 * Copyright (C) OpenMRS, LLC.  All Rights Reserved.
 */

package com.openmrs.android_sdk.library.api.repository;

import static com.openmrs.android_sdk.utilities.DateUtils.OPEN_MRS_REQUEST_FORMAT;
import static com.openmrs.android_sdk.utilities.DateUtils.convertTime;

import javax.inject.Inject;
import javax.inject.Singleton;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

import retrofit2.Call;
import retrofit2.Response;
import rx.Observable;

import androidx.annotation.NonNull;

import com.openmrs.android_sdk.library.OpenmrsAndroid;
import com.openmrs.android_sdk.library.dao.EncounterDAO;
import com.openmrs.android_sdk.library.dao.LocationDAO;
import com.openmrs.android_sdk.library.dao.VisitDAO;
import com.openmrs.android_sdk.library.databases.AppDatabaseHelper;
import com.openmrs.android_sdk.library.databases.entities.LocationEntity;
import com.openmrs.android_sdk.library.models.Encounter;
import com.openmrs.android_sdk.library.models.Encountercreate;
import com.openmrs.android_sdk.library.models.Obscreate;
import com.openmrs.android_sdk.library.models.Patient;
import com.openmrs.android_sdk.library.models.Results;
import com.openmrs.android_sdk.library.models.Visit;
import com.openmrs.android_sdk.library.models.VisitAttribute;
import com.openmrs.android_sdk.library.models.VisitType;
import com.openmrs.android_sdk.utilities.ApplicationConstants;
import com.openmrs.android_sdk.utilities.DateUtils;
import com.openmrs.android_sdk.utilities.NetworkUtils;
import com.openmrs.android_sdk.utilities.OfflineVisitTiming;
import com.openmrs.android_sdk.utilities.SyncedPatientCleanupUtil;


/**
 * The type Visit repository.
 */
@Singleton
public class VisitRepository extends BaseRepository {

    public LocationDAO locationDAO;
    public VisitDAO visitDAO;
    public EncounterDAO encounterDAO;
    public ProgramEnrollmentRepository programEnrollmentRepository;

    // Visits carry their attributes down with them so a visit started on the web (or on another
    // device) still says which service(s) it is for once it reaches this device - which is what
    // ending it has to know in order to complete the matching enrollment episodes.
    String representation = "custom:(uuid,location:ref,visitType:ref,startDatetime,stopDatetime,attributes:(uuid,value,attributeType:(uuid,display)),encounters:full)";

    /**
     * Instantiates a new Visit repository.
     */
    @Inject
    public VisitRepository(VisitDAO visitDAO, EncounterDAO encounterDAO, LocationDAO locationDAO,
                           ProgramEnrollmentRepository programEnrollmentRepository) {
        this.visitDAO = visitDAO;
        this.encounterDAO = encounterDAO;
        this.locationDAO = locationDAO;
        this.programEnrollmentRepository = programEnrollmentRepository;
    }

    /**
     * Executes a Retrofit request
     *
     * @param call    the interface call
     * @param message the error message to display
     * @param <T>     the response type
     * @return T
     * @throws Exception if an error occurs during the request
     */
    public <T> T executeRequest(Call<T> call, String message) throws Exception {
        Response<T> response = call.execute();

        if (response.isSuccessful() && response.body() != null) {
            return response.body();
        } else {
            logger.e(message + response.message());
            throw new Exception(response.message());
        }
    }

    public List<Visit> fetchVisitsAndSave(Call<Results<Visit>> call, Patient patient) throws IOException {
        Response<Results<Visit>> response = call.execute();

        if (response.isSuccessful()) {
            List<Visit> visits = response.body().getResults();
            for (Visit visit : visits) {
                visitDAO.saveOrUpdate(visit, patient.getId()).toBlocking().subscribe();
            }
            return visits;
        } else {
            throw new IOException("Error with fetching visits by patient UUID: " + response.message());
        }
    }

    /**
     * This method downloads visits data asynchronously from the server.
     *
     * @param patient the patient
     */
    public Observable<List<Visit>> syncVisitsData(@NonNull final Patient patient) {
        if (patient.getUuid() == null || patient.getUuid().isEmpty()) {
            return Observable.error(new IllegalArgumentException("Patient UUID cannot be null or empty"));
        }
        return AppDatabaseHelper.createObservableIO(() -> {
            Call<Results<Visit>> call = restApi.findVisitsByPatientUUID(patient.getUuid(), representation);
            return fetchVisitsAndSave(call, patient);
        });
    }

    /**
     * Get a particular Visit of a patient from the server
     *
     * @param visitUuid the UUID of the visit.
     */
    public Observable<Visit> getVisit(String visitUuid){
        if (visitUuid == null || visitUuid.isEmpty()) {
            return Observable.error(new IllegalArgumentException("Visit UUID cannot be null or empty"));
        }
        return AppDatabaseHelper.createObservableIO(() -> {
            Call<Visit> call = restApi.getVisitFromUuid(visitUuid);
            Response<Visit> response = call.execute();

            if (response.isSuccessful()) {
                Visit visit = response.body();
                return visit;
            } else {
                throw new IOException("Error with fetching visit by visit uuid: " + response.message());
            }
        });
    }


    /**
     * This method is used for fetching VisitType asynchronously.
     *
     * @return Observable VisitType object or null
     * @see VisitType
     */
    public Observable<VisitType> getVisitType() {
        return AppDatabaseHelper.createObservableIO(() -> {
            Response<Results<VisitType>> response = restApi.getVisitType().execute();
            if (response.isSuccessful() && response.body() != null && !response.body().getResults().isEmpty()) return response.body().getResults().get(0);
            else return null;
        });
    }


    /**
     * This method is used to sync Vitals of a patient in a visit
     *
     * @param patientUuid Patient UUID to get vitals from
     * @return Encounter observable containing last vitals
     */
    public Observable<Encounter> syncLastVitals(final String patientUuid) {
        if (patientUuid == null || patientUuid.isEmpty()) {
            return Observable.error(new IllegalArgumentException("Patient UUID cannot be null or empty"));
        }
        return AppDatabaseHelper.createObservableIO(() -> {
            Call<Results<Encounter>> call = restApi.getLastVitals(patientUuid, ApplicationConstants.EncounterTypes.VITALS, "full", 1, "desc");
            Response<Results<Encounter>> response = call.execute();

            if (response.isSuccessful() && response.body() != null) {
                if (!response.body().getResults().isEmpty()) {
                    Encounter encounter = response.body().getResults().get(0);
                    encounterDAO.saveLastVitalsEncounter(encounter, patientUuid);
                    return encounter;
                }
                return new Encounter();
            } else {
                throw new IOException("Error with fetching last vitals: " + response.message());
            }
        });
    }

    /**
     * This method ends an active visit of a patient.
     *
     * @param visit visit to be ended
     * @return observable boolean true if operation is successful
     * @see Visit
     */
    public Observable<Boolean> endVisit(Visit visit) {
        return AppDatabaseHelper.createObservableIO(() -> {
            // Don't pass the full visit to the API as it will return an error, instead create an empty visit.
            Visit emptyVisitWithStopDate = new Visit();
            emptyVisitWithStopDate.setStopDatetime(convertTime(System.currentTimeMillis(), OPEN_MRS_REQUEST_FORMAT));

            Response<Visit> response = restApi.endVisitByUUID(visit.getUuid(), emptyVisitWithStopDate).execute();
            if (response.isSuccessful()) {
                visit.setStopDatetime(emptyVisitWithStopDate.getStopDatetime());
                visitDAO.saveOrUpdate(visit, visit.patient.getId()).single().toBlocking().first();
                // A visit ending closes the service enrollment episode(s) it opened - the same
                // thing the web client's `visit-ended` listener does. Deliberately after the visit
                // itself is ended and saved, and never allowed to throw: the visit has ended, and
                // must not be reopened over a failure to complete an enrollment.
                completeServiceEnrollments(visit, emptyVisitWithStopDate.getStopDatetime());
                return true;
            } else {
                throw new Exception("endVisitByUuid error: " + response.message());
            }
        });
    }

    /**
     * Completes the program-enrolment episodes a visit opened, as of when it ended. Swallows any
     * failure: the visit has already ended, and an enrollment left open is retried on the next
     * sync pass, whereas a thrown exception here would report the whole end-visit as failed.
     *
     * @param visit        the visit that has just ended
     * @param stopDatetime when it ended
     */
    private void completeServiceEnrollments(Visit visit, String stopDatetime) {
        try {
            programEnrollmentRepository.completeEnrollmentsForVisit(visit, stopDatetime);
        } catch (Exception e) {
            getLogger().e("Could not complete this visit's service enrollments: " + e.getMessage());
        }
    }

    /**
     * Start visit for a patient.
     *
     * <p>Always saves the visit locally first (mirrors {@code PatientRepository#registerPatient}),
     * so it's immediately usable - e.g. so a form can be filled in - even before, or without, the
     * server confirming it. See {@link #syncStartedVisit} for when the server push actually
     * happens.
     *
     * @param patient the patient to start a visit for
     * @return observable visit that has been started (locally, and on the server if possible)
     */
    public Observable<Visit> startVisit(final Patient patient) {
        return startVisit(patient, null, null, Collections.emptyList());
    }

    /**
     * Start a visit for a patient, with the details the start-visit form collected.
     *
     * <p>Mirrors the web client's start-visit form: the visit is recorded at the chosen location,
     * from the chosen date and time, carrying the answers to the form's extra questions - which
     * service(s) it is for, punctuality, and whatever else is configured. Starting a visit for a
     * service also opens a program enrolment episode for that service, completed when the visit
     * ends.
     *
     * <p>Everything is saved locally first, so a visit can be started - form-fillable, services
     * and all - with no connectivity at all, and pushed whole once there is some.
     *
     * @param patient       the patient to start a visit for
     * @param location      where the visit takes place; the session location when null
     * @param startDatetime when the visit starts, OpenMRS-formatted; now when null
     * @param attributes    the answers to the form's extra questions, the Service selection among
     *                      them; may be empty
     * @return observable visit that has been started (locally, and on the server if possible)
     */
    public Observable<Visit> startVisit(final Patient patient,
                                        final LocationEntity location,
                                        final String startDatetime,
                                        final List<VisitAttribute> attributes) {
        return AppDatabaseHelper.createObservableIO(() -> {
            try {
                final Visit visit = new Visit();
                visit.setStartDatetime(startDatetime != null ? startDatetime
                        : DateUtils.convertTime(System.currentTimeMillis(), DateUtils.OPEN_MRS_REQUEST_FORMAT));
                visit.setPatient(patient);
                visit.setLocation(location != null ? location : sessionLocation());

                if (attributes != null && !attributes.isEmpty()) {
                    visit.setAttributes(new ArrayList<>(attributes));
                }

                VisitType visitType = new VisitType();
                visitType.setUuid(OpenmrsAndroid.getVisitTypeUUID());
                visit.setVisitType(visitType);

                long visitId = visitDAO.saveNewVisitLocally(visit, patient.getId()).toBlocking().first();
                visit.setId(visitId);

                Visit startedVisit = syncStartedVisit(visit, patient);

                // The enrollment episodes are opened from the visit's own Service attribute rather
                // than from a separate argument, so a visit carries its services with it wherever
                // it was built - and a visit with no Service attribute opens none, leaving visits
                // that predate this feature untouched, exactly as in the web client.
                List<String> servicePrograms = visit.serviceProgramUuids();
                if (!servicePrograms.isEmpty()) {
                    programEnrollmentRepository.enrollForVisit(patient, visitId, servicePrograms,
                            visit.getStartDatetime(), visit.getLocation().getUuid());
                }

                return startedVisit;
            } catch (Exception e) {
                getLogger().e("Error saving visit locally: " + e.getMessage(), e);
                throw e;
            }
        });
    }

    /**
     * The location the user is logged in at, as a full {@link LocationEntity} whenever it is one
     * of the cached login locations.
     *
     * <p>findLocationByName can return null (only when the stored location name itself is null -
     * see {@link OpenmrsAndroid#getLocation}); Visit.location is a non-null Kotlin property, so
     * passing null through would throw. Falls back to a display-only LocationEntity, same as
     * AppDatabaseHelper#convert(VisitEntity) already does.
     *
     * @return the session location
     */
    private LocationEntity sessionLocation() {
        String locationName = OpenmrsAndroid.getLocation();
        LocationEntity location = locationDAO.findLocationByName(locationName);
        if (location == null) {
            location = new LocationEntity(locationName == null ? "" : locationName);
        }
        return location;
    }

    /**
     * Pushes a visit the moment it is started, when the device happens to be online. The visit is
     * created open, as on the web.
     *
     * <p>Never touches any other visit on the server. If the server rejects this one - most often
     * because the patient already has a visit there at the same time - it simply stays on the
     * device, and {@code VisitService} pushes it on the next sync through
     * {@link #syncOfflineVisit}, which closes it and moves it out of the way.
     *
     * @param visit   a visit already saved locally (has a local id)
     * @param patient the visit's patient - the visit is only pushed once this has a server uuid
     * @return the visit, updated with a server uuid if the push succeeded, unchanged otherwise
     */
    public Visit syncStartedVisit(final Visit visit, final Patient patient) {
        if (!NetworkUtils.isOnline() || !patient.isSynced()) {
            return visit;
        }
        try {
            visit.setPatient(patient);
            ensureVisitType(visit);
            // Sent under the uuid the device keeps for it, so that if the reply is lost the next
            // sync recognises the visit on the server instead of creating it a second time.
            if (!ensureClientUuid(visit)) {
                return visit;
            }

            Response<Visit> response = postUnderClientUuid(visit);
            if (response.isSuccessful() && response.body() != null) {
                return saveSyncedVisit(response.body(), visit, patient);
            }
            getLogger().e("Error starting a visit, it will be pushed on the next sync: " + readError(response));
        } catch (Exception e) {
            getLogger().e("Error starting a visit, will retry when back online: " + e.getMessage());
        }
        return visit;
    }

    /**
     * Pushes a visit recorded offline. The app is used offline, and records only the Health
     * Promotion form; everything else happens on the web. So when the visit is synced:
     *
     * <ol>
     *   <li>It is closed at the time its form was submitted, or 30 minutes after it started if it
     *       has no form (see {@link OfflineVisitTiming#stopTime}), and sent with those times.</li>
     *   <li>If the server rejects it because it overlaps another visit of the patient - one started
     *       on the web - it is moved to end a minute before the patient's first visit of that day,
     *       keeping its real duration, and sent again. Its forms' encounter and observation times,
     *       and its service enrollments' dates, move by the same amount. What the user typed into
     *       the form (e.g. a session date) is left as it is.</li>
     *   <li>If it still overlaps, or there is no room for it that day, it is left on the device and
     *       reported as a conflict.</li>
     * </ol>
     *
     * <p>The visit is created under a uuid the device chose and recorded beforehand. If an earlier
     * sync's request reached the server but its reply was lost, the server already has the visit
     * under that uuid; it is then taken as the synced visit instead of being created again.
     *
     * <p>No visit on the server is ever closed or edited here. An earlier version closed the
     * patient's web visit to make room, which needed queue privileges, could not work for a web
     * visit started after the mobile one, and on a rejected request the server still saved part of
     * the change, leaving visits that ended before they started.
     *
     * @param visit   a visit saved locally that the server does not have yet
     * @param patient the visit's patient
     * @return what happened; the visit is updated locally when it reached the server
     */
    public OfflineVisitSyncResult syncOfflineVisit(final Visit visit, final Patient patient) {
        if (!NetworkUtils.isOnline() || !patient.isSynced()) {
            return OfflineVisitSyncResult.pending(null);
        }
        try {
            visit.setPatient(patient);
            ensureVisitType(visit);

            Long parsedStartMs = DateUtils.convertTime(visit.getStartDatetime());
            if (parsedStartMs == null) {
                return OfflineVisitSyncResult.conflict(OfflineVisitTiming.ConflictKind.UNREADABLE_START, visit.getStartDatetime());
            }
            if (!ensureClientUuid(visit)) {
                getLogger().e("Could not record visit " + visit.getId() + "'s own uuid on the device; will retry on the next sync");
                return OfflineVisitSyncResult.pending("client uuid not saved");
            }
            // Every time to the whole second, as the server stores them - see toWholeSecond.
            long startMs = OfflineVisitTiming.toWholeSecond(parsedStartMs);
            List<Encountercreate> forms = queuedFormsOfVisit(visit, patient);
            long stopMs = OfflineVisitTiming.stopTime(startMs, latestFormTime(forms),
                    OfflineVisitTiming.toWholeSecond(System.currentTimeMillis()));

            Response<Visit> response = postClosedVisit(visit, startMs, stopMs);
            if (response.isSuccessful() && response.body() != null) {
                finishOfflineVisit(response.body(), visit, patient, forms, startMs, stopMs, 0);
                return OfflineVisitSyncResult.synced();
            }
            String error = readError(response);

            // Whatever the error, the visit may already be on the server: sent on an earlier sync
            // that the server saved but whose reply never reached the device. Sent again, it is
            // rejected - as overlapping itself, or as a duplicate of its own uuid - and must not be
            // moved and saved a second time. It is recognised by the uuid this device gave it,
            // never by its times, so no visit started on the web can be taken for it.
            List<Visit> serverVisits;
            try {
                serverVisits = fetchServerVisits(patient);
            } catch (IOException e) {
                if (!isOverlapError(error)) {
                    getLogger().e("Error syncing a visit, will retry on the next sync: " + error);
                    return OfflineVisitSyncResult.pending(error);
                }
                throw e;
            }
            Visit ownVisit = findOwnVisit(visit, serverVisits);
            if (ownVisit != null) {
                return adoptOwnVisit(ownVisit, visit, patient, forms, startMs, stopMs);
            }
            if (!isOverlapError(error)) {
                getLogger().e("Error syncing a visit, will retry on the next sync: " + error);
                return OfflineVisitSyncResult.pending(error);
            }

            OfflineVisitTiming.Placement placement = OfflineVisitTiming.placeBeforeFirstVisit(
                    startMs, stopMs, toServerVisitTimes(serverVisits), OfflineVisitTiming.clinicTimeZone());
            if (placement instanceof OfflineVisitTiming.Placement.Conflict) {
                OfflineVisitTiming.ConflictKind kind = ((OfflineVisitTiming.Placement.Conflict) placement).getKind();
                getLogger().e("Visit " + visit.getId() + " overlaps another visit and cannot be moved: " + kind);
                return OfflineVisitSyncResult.conflict(kind, error);
            }
            OfflineVisitTiming.Placement.Moved moved = (OfflineVisitTiming.Placement.Moved) placement;

            Response<Visit> retry = postClosedVisit(visit, moved.getStartMs(), moved.getStopMs());
            if (retry.isSuccessful() && retry.body() != null) {
                getLogger().i("Visit " + visit.getId() + " overlapped another visit of the patient; moved to "
                        + formatTime(moved.getStartMs()) + " - " + formatTime(moved.getStopMs()));
                finishOfflineVisit(retry.body(), visit, patient, forms,
                        moved.getStartMs(), moved.getStopMs(), moved.getShiftMs());
                return OfflineVisitSyncResult.moved();
            }
            String retryError = readError(retry);
            if (isOverlapError(retryError)) {
                // Most likely a visit was started on the web between the lookup and this retry.
                getLogger().e("Visit " + visit.getId() + " still overlaps after being moved: " + retryError);
                return OfflineVisitSyncResult.conflict(OfflineVisitTiming.ConflictKind.STILL_OVERLAPS, retryError);
            }
            getLogger().e("Error syncing a moved visit, will retry on the next sync: " + retryError);
            return OfflineVisitSyncResult.pending(retryError);
        } catch (Exception e) {
            getLogger().e("Error syncing a visit, will retry when back online: " + e.getMessage());
            return OfflineVisitSyncResult.pending(e.getMessage());
        }
    }

    /**
     * A visit reloaded from the local DB never carries a real visit type uuid - the "visit_type"
     * column stores only its display text (see AppDatabaseHelper#convert(Visit)) - so use the
     * app's configured visit type rather than trust the reloaded value.
     */
    private void ensureVisitType(Visit visit) {
        if (visit.getVisitType() == null || visit.getVisitType().getUuid() == null
                || visit.getVisitType().getUuid().isEmpty()) {
            VisitType visitType = new VisitType();
            visitType.setUuid(OpenmrsAndroid.getVisitTypeUUID());
            visit.setVisitType(visitType);
        }
    }

    private Response<Visit> postClosedVisit(Visit visit, long startMs, long stopMs) throws IOException {
        visit.setStartDatetime(formatTime(startMs));
        visit.setStopDatetime(formatTime(stopMs));
        return postUnderClientUuid(visit);
    }

    /**
     * Creates the visit on the server under the uuid this device chose for it. The uuid is set on
     * the visit for this request only: locally, an empty uuid is what marks a visit as unsynced,
     * so it must not linger if the request fails.
     */
    private Response<Visit> postUnderClientUuid(Visit visit) throws IOException {
        String localUuid = visit.getUuid();
        if (visit.getClientUuid() != null && !visit.getClientUuid().isEmpty()) {
            visit.setUuid(visit.getClientUuid());
        }
        try {
            return restApi.startVisit(visit).execute();
        } finally {
            visit.setUuid(localUuid);
        }
    }

    /**
     * Gives a visit that is about to be sent for the first time the uuid it will have on the
     * server, and records it on the device first, so that every later attempt sends the same one.
     *
     * @return false if the uuid could not be recorded - the visit must not be sent then, or a
     * lost reply could no longer be recognised
     */
    private boolean ensureClientUuid(Visit visit) {
        if (visit.getClientUuid() != null && !visit.getClientUuid().isEmpty()) {
            return true;
        }
        if (visit.getId() == null) {
            return true; // not saved locally, so nothing to recognise later - send as before
        }
        String clientUuid = UUID.randomUUID().toString();
        if (!visitDAO.setClientUuid(visit.getId(), clientUuid)) {
            return false;
        }
        visit.setClientUuid(clientUuid);
        return true;
    }

    /** The server's copy of this device's own visit, if the server has it - matched by uuid only. */
    static Visit findOwnVisit(Visit visit, List<Visit> serverVisits) {
        String clientUuid = visit.getClientUuid();
        if (clientUuid == null || clientUuid.isEmpty()) {
            return null;
        }
        for (Visit serverVisit : serverVisits) {
            if (clientUuid.equals(serverVisit.getUuid())) {
                return serverVisit;
            }
        }
        return null;
    }

    /**
     * Takes the server's copy of a visit this device already sent - the reply having been lost -
     * as the synced visit, rather than creating it again. It may have been moved before the first
     * visit of the day on that earlier attempt, so the forms and enrollments follow its times on
     * the server.
     */
    private OfflineVisitSyncResult adoptOwnVisit(Visit ownVisit, Visit visit, Patient patient,
                                                 List<Encountercreate> forms, long startMs, long stopMs) {
        Long serverStart = DateUtils.convertTime(ownVisit.getStartDatetime());
        Long serverStop = DateUtils.convertTime(ownVisit.getStopDatetime());
        long newStartMs = serverStart != null ? OfflineVisitTiming.toWholeSecond(serverStart) : startMs;
        long shiftMs = newStartMs - startMs;
        long newStopMs = serverStop != null ? OfflineVisitTiming.toWholeSecond(serverStop) : stopMs + shiftMs;
        getLogger().i("Visit " + visit.getId() + " was already on the server from an earlier sync ("
                + formatTime(newStartMs) + " - " + formatTime(newStopMs) + "); not sending it again");
        visit.setUuid(ownVisit.getUuid());
        visit.setStartDatetime(formatTime(newStartMs));
        visit.setStopDatetime(formatTime(newStopMs));
        finishOfflineVisit(visit, visit, patient, forms, newStartMs, newStopMs, shiftMs);
        return shiftMs == 0 ? OfflineVisitSyncResult.synced() : OfflineVisitSyncResult.moved();
    }

    /**
     * Saves the server's copy of a visit over the local one. The response comes in whatever
     * representation the server defaults to, which need not include the attributes just sent;
     * keep the ones we know about rather than let a thinner response blank them out locally.
     */
    private Visit saveSyncedVisit(Visit syncedVisit, Visit localVisit, Patient patient) {
        syncedVisit.setId(localVisit.getId());
        if (syncedVisit.getAttributes() == null || syncedVisit.getAttributes().isEmpty()) {
            syncedVisit.setAttributes(localVisit.getAttributes());
        }
        visitDAO.saveOrUpdate(syncedVisit, patient.getId()).toBlocking().first();
        SyncedPatientCleanupUtil.checkAndCleanupIfFullySynced(patient.getId());
        return syncedVisit;
    }

    /**
     * Ties up a visit that has just reached the server: points its queued forms at it, moving their
     * times by {@code shiftMs} when the visit was moved, gives its service enrollments the visit's
     * final start and end, then saves the visit locally. The forms and enrollments themselves are
     * pushed by the services that run after VisitService.
     */
    private void finishOfflineVisit(Visit syncedVisit, Visit localVisit, Patient patient,
                                    List<Encountercreate> forms, long startMs, long stopMs, long shiftMs) {
        for (Encountercreate form : forms) {
            form.setVisit(syncedVisit.getUuid());
            // The server rejects an encounter dated outside its visit, so keep each one inside it.
            // A form saved without a time (older versions) gets the visit's end.
            Long formMs = DateUtils.convertTime(form.getEncounterDatetime());
            long newFormMs = formMs == null ? stopMs : OfflineVisitTiming.toWholeSecond(formMs) + shiftMs;
            newFormMs = Math.max(startMs, Math.min(stopMs, newFormMs));
            form.setEncounterDatetime(formatTime(newFormMs));
            if (shiftMs != 0 && form.getObservations() != null) {
                for (Obscreate obs : form.getObservations()) {
                    obs.setObsDatetime(OfflineVisitTiming.shiftLocalDateTime(obs.getObsDatetime(), shiftMs));
                }
            }
            db.encounterCreateRoomDAO().updateExistingEncounter(form);
        }
        if (localVisit.getId() != null) {
            programEnrollmentRepository.alignEnrollmentsWithVisit(
                    localVisit.getId(), formatTime(startMs), formatTime(stopMs));
        }
        saveSyncedVisit(syncedVisit, localVisit, patient);
    }

    /**
     * The patient's queued forms that were filled in during this visit: each unsent form belongs
     * to the latest of the patient's not-yet-synced visits that had started by the time it was
     * filled in.
     *
     * <p>Only visits the server does not have yet are candidates. A form with no visit uuid was
     * filled in during such a visit (one already on the server would have given it its uuid), and
     * the patient's web visits, downloaded once the patient was linked by National ID, must not
     * claim it.
     */
    private List<Encountercreate> queuedFormsOfVisit(Visit visit, Patient patient) {
        List<Encountercreate> forms = new ArrayList<>();
        if (visit.getId() == null || patient.getId() == null) {
            return forms;
        }
        List<Visit> patientVisits = new ArrayList<>();
        for (Visit candidate : visitDAO.getVisitsByPatientID(patient.getId()).toBlocking().first()) {
            if (candidate.getUuid() == null || candidate.getUuid().isEmpty()) {
                patientVisits.add(candidate);
            }
        }
        for (Encountercreate form : db.encounterCreateRoomDAO().getCreatedEncountersByPatientId(patient.getId())) {
            if (form.getSynced() || (form.getVisit() != null && !form.getVisit().isEmpty())) {
                continue;
            }
            Long owner = owningVisitId(DateUtils.convertTime(form.getEncounterDatetime()), patientVisits);
            if (visit.getId().equals(owner)) {
                forms.add(form);
            }
        }
        return forms;
    }

    /**
     * The local id of the visit a form filled in at {@code formMs} belongs to: the latest visit
     * started by then; the earliest visit if none had (a clock that moved backwards); the latest
     * visit if the form has no time.
     */
    static Long owningVisitId(Long formMs, List<Visit> visits) {
        Visit owner = null;
        Long ownerStart = null;
        Visit earliest = null;
        Long earliestStart = null;
        Visit latest = null;
        Long latestStart = null;
        for (Visit candidate : visits) {
            Long start = DateUtils.convertTime(candidate.getStartDatetime());
            if (start == null) continue;
            if (earliestStart == null || start < earliestStart) {
                earliest = candidate;
                earliestStart = start;
            }
            if (latestStart == null || start > latestStart) {
                latest = candidate;
                latestStart = start;
            }
            if (formMs != null && start <= formMs && (ownerStart == null || start > ownerStart)) {
                owner = candidate;
                ownerStart = start;
            }
        }
        Visit chosen = formMs == null ? latest : (owner != null ? owner : earliest);
        return chosen == null ? null : chosen.getId();
    }

    private static Long latestFormTime(List<Encountercreate> forms) {
        Long latest = null;
        for (Encountercreate form : forms) {
            Long formMs = DateUtils.convertTime(form.getEncounterDatetime());
            if (formMs != null) {
                formMs = OfflineVisitTiming.toWholeSecond(formMs);
            }
            if (formMs != null && (latest == null || formMs > latest)) {
                latest = formMs;
            }
        }
        return latest;
    }

    /** The patient's visits on the server, ended ones included and voided ones not. */
    private List<Visit> fetchServerVisits(Patient patient) throws IOException {
        Response<Results<Visit>> response = restApi.findAllVisitsByPatientUuid(
                patient.getUuid(), "custom:(uuid,startDatetime,stopDatetime)").execute();
        if (!response.isSuccessful() || response.body() == null) {
            throw new IOException("Could not fetch the patient's visits: " + response.message());
        }
        List<Visit> results = response.body().getResults();
        return results != null ? results : new ArrayList<>();
    }

    /** The server's visits as start/stop times, for placing an overlapping visit before them. */
    private static List<OfflineVisitTiming.ServerVisit> toServerVisitTimes(List<Visit> serverVisits) {
        List<OfflineVisitTiming.ServerVisit> visits = new ArrayList<>();
        for (Visit serverVisit : serverVisits) {
            Long start = DateUtils.convertTime(serverVisit.getStartDatetime());
            if (start != null) {
                visits.add(new OfflineVisitTiming.ServerVisit(start, DateUtils.convertTime(serverVisit.getStopDatetime())));
            }
        }
        return visits;
    }

    /**
     * The server's validation code for a visit that overlaps another visit of the same patient. A
     * stable message key, not display text, so it does not change with the server's language.
     */
    private static final String OVERLAP_ERROR_CODE = "visitCannotOverlapAnotherVisitOfTheSamePatient";

    private static boolean isOverlapError(String error) {
        return error != null && error.contains(OVERLAP_ERROR_CODE);
    }

    private static String formatTime(long timeMs) {
        return convertTime(timeMs, OPEN_MRS_REQUEST_FORMAT);
    }

    /**
     * Builds a diagnosable message from a failed response - {@code Response#message()} alone is
     * only the generic HTTP status line (e.g. "Bad Request"), not the server's actual reason.
     */
    private String readError(Response<?> response) {
        try {
            String body = response.errorBody() != null ? response.errorBody().string() : null;
            return (body != null && !body.isEmpty()) ? body : response.message();
        } catch (Exception e) {
            return response.message();
        }
    }

    /**
     * This method fetches visits for a particular location and saves them locally
     *
     * @param patient
     * @param locationUuid
     *
     * @return the vist list
     */
    public Observable<List<Visit>> getVisitsByLocationAndSaveLocally(@NonNull final Patient patient,
                                                                     String locationUuid) {
        return AppDatabaseHelper.createObservableIO(() -> {
            Call<Results<Visit>> call =
                    restApi.findActiveVisitsByPatientAndLocation(patient.getUuid(), locationUuid,representation);
            return fetchVisitsAndSave(call, patient);
        });
    }

    /**
     * This method fetches visits for a particular location and from a start date
     * and saves them locally
     *
     * @param patient
     * @param locationUuid
     * @param fromStartDate
     *
     * @return the vist list
     */
    public Observable<List<Visit>>
    getVisitsByLocationAndDateAndSaveLocally(@NonNull final Patient patient, String locationUuid, String fromStartDate) {

        return AppDatabaseHelper.createObservableIO(() -> {
            Call<Results<Visit>> call =
                    restApi.findVisitsByPatientAndLocationAndDate(patient.getUuid(), locationUuid, fromStartDate, representation);
            return fetchVisitsAndSave(call, patient);
        });
    }

    /**
     * This method fetches visits from a start date and saves them locally
     *
     * @param patient
     * @param fromStartDate
     *
     * @return the vist list
     */
    public Observable<List<Visit>>
    getVisitsByDateAndSaveLocally(@NonNull final Patient patient, String fromStartDate) {

        return AppDatabaseHelper.createObservableIO(() -> {
            Call<Results<Visit>> call =
                    restApi.findVisitsByPatientAndDate(patient.getUuid(), fromStartDate, representation);
            return fetchVisitsAndSave(call, patient);
        });
    }

    /**
     * This method fetches active visits from a given date and saves them locally
     *
     * @param patient
     * @param fromStartDate
     *
     * @return the active vist list
     */
    public Observable<List<Visit>>
    getActiveVisitsByDateAndSaveLocally(@NonNull final Patient patient, String fromStartDate) {

        return AppDatabaseHelper.createObservableIO(() -> {
            Call<Results<Visit>> call =
                    restApi.findActiveVisitsByPatientAndDate(patient.getUuid(), fromStartDate, representation);
            return fetchVisitsAndSave(call, patient);
        });
    }

    /**
     * This method fetches active visits for a location and saves them locally
     *
     * @param patient
     * @param locationUuid
     *
     * @return the active vist list
     */
    public Observable<List<Visit>>
    getActiveVisitsByLocationAndSaveLocally(@NonNull final Patient patient, String locationUuid) {

        return AppDatabaseHelper.createObservableIO(() -> {
            Call<Results<Visit>> call =
                    restApi.findActiveVisitsByPatientAndLocation(patient.getUuid(), locationUuid, representation);
            return fetchVisitsAndSave(call, patient);
        });
    }

    /**
     * This method fetches active visits for a location and from a start date
     * and saves them locally
     *
     * @param patient
     * @param fromStartDate
     * @param locationUuid
     *
     * @return the active vist list
     */
    public Observable<List<Visit>>
    getActiveVisitsByLocationAndDateAndSaveLocally(@NonNull final Patient patient, String locationUuid, String fromStartDate) {

        return AppDatabaseHelper.createObservableIO(() -> {
            Call<Results<Visit>> call =
                    restApi.findActiveVisitsByPatientAndLocationAndDate(patient.getUuid(), locationUuid, fromStartDate, representation);
            return fetchVisitsAndSave(call, patient);
        });
    }
}
