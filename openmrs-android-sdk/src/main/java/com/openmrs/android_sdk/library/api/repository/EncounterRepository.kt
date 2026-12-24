package com.openmrs.android_sdk.library.api.repository

import android.util.Log
import com.openmrs.android_sdk.library.OpenmrsAndroid
import com.openmrs.android_sdk.library.dao.EncounterDAO
import com.openmrs.android_sdk.library.dao.EncounterRoomDAO
import com.openmrs.android_sdk.library.dao.PatientDAO
import com.openmrs.android_sdk.library.dao.VisitDAO
import com.openmrs.android_sdk.library.databases.AppDatabase
import com.openmrs.android_sdk.library.databases.AppDatabaseHelper
import com.openmrs.android_sdk.library.models.Encountercreate
import com.openmrs.android_sdk.library.models.Visit
import com.openmrs.android_sdk.library.models.ResultType
import com.openmrs.android_sdk.library.models.Encounter
import com.openmrs.android_sdk.library.models.Observation
import com.openmrs.android_sdk.library.models.EncounterType
import com.openmrs.android_sdk.library.models.ConceptClass
import com.openmrs.android_sdk.library.models.Resource
import com.openmrs.android_sdk.library.databases.entities.StandaloneEncounterEntity
import com.openmrs.android_sdk.utilities.NetworkUtils
import com.openmrs.android_sdk.utilities.OfflineVisitTiming
import com.openmrs.android_sdk.utilities.SyncedPatientCleanupUtil
import com.openmrs.android_sdk.utilities.execute
import rx.Observable
import rx.android.schedulers.AndroidSchedulers
import rx.schedulers.Schedulers
import java.util.concurrent.Callable
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class EncounterRepository @Inject constructor(
    val visitRepository: VisitRepository,
    val encounterDAO: EncounterDAO
) : BaseRepository() {

    val encounterRoomDAO: EncounterRoomDAO = AppDatabase.getDatabase(
        OpenmrsAndroid.getInstance()!!.applicationContext
    ).encounterRoomDAO()

    /**
     * Saves an encounter to local database and to server when online.
     *
     * @param encounterCreate  the Encountercreate object submit
     * @return ResultType of operation result: full success, local success, or error.
     */
    fun saveEncounter(encounterCreate: Encountercreate): Observable<ResultType> {
        return AppDatabaseHelper.createObservableIO(Callable {
            val patient = PatientDAO().findPatientByID(encounterCreate.patientId)
            // A form already tied to its visit goes to that visit. VisitService does this when it
            // syncs an offline visit: the visit is closed as it syncs, so it is no longer the
            // patient's active visit by the time this form is sent. Any other form belongs to the
            // visit active now.
            val linkedVisitUuid = encounterCreate.visit?.takeIf { it.isNotEmpty() }
            val encounterVisit = if (linkedVisitUuid != null) {
                VisitDAO().getVisitByUuid(linkedVisitUuid).execute()
            } else {
                VisitDAO().getActiveVisitByPatientId(encounterCreate.patientId!!).execute()
            }
            if (patient == null || (encounterVisit == null && linkedVisitUuid == null) || encounterCreate.synced) {
                return@Callable ResultType.EncounterSubmissionError
            }
            val visitUuid = linkedVisitUuid ?: encounterVisit?.uuid

            // Both refreshed from the current DB state on every attempt (not just set once at
            // form-fill time): if the form was filled before its patient/visit had synced, the
            // stored uuids here would otherwise still be blank on a later retry, and the server
            // rejects an encounter missing either one.
            encounterCreate.patient = patient.uuid
            encounterCreate.visit = visitUuid
            // To the whole second, as the server stores its visit's times: with milliseconds, a
            // form timed at the very end of its visit is rejected as being after it.
            encounterCreate.encounterDatetime = OfflineVisitTiming.toWholeSecond(encounterCreate.encounterDatetime)
            if (encounterCreate.location == null) {
                encounterCreate.location = OpenmrsAndroid.getLocation()
            }
            val encId = encounterCreate.id
            if (encId == null || getEncounterCreateFromDB(encId).execute() == null) {
                encounterCreate.id = saveEncounterCreateToDB(encounterCreate).execute()
            }

            // The visit itself may still be unsynced (started offline, or before the patient was
            // synced) even though the patient and network are both ready - in that case its uuid
            // is null, and submitting the encounter now would send a null visit reference to the
            // server. Fall through to the local-queue branch instead; VisitService will give the
            // visit a uuid once it syncs, and this encounter will be retried by EncounterService.
            if (patient.isSynced && NetworkUtils.isOnline() && !visitUuid.isNullOrEmpty()) {
                restApi.createEncounter(encounterCreate).execute().run {
                    if (isSuccessful) {
                        val encounter: Encounter = body()!!
                        
                        // Enrich encounter from submitted data if response is thin
                        if (encounter.patient == null) encounter.patient = patient
                        
                        // Fix encounter type if missing or thin
                        val typeDisplay = if (encounter.encounterType?.display != null) {
                            encounter.encounterType!!.display
                        } else if (!encounterCreate.formname.isNullOrBlank()) {
                            encounterCreate.formname
                        } else {
                            EncounterType.VITALS
                        }
                        
                        if (encounter.encounterType == null) {
                            encounter.encounterType = EncounterType(typeDisplay)
                        } else {
                            encounter.encounterType!!.display = typeDisplay
                        }

                        // If observations are missing in the response, try to populate them from the submitted values
                        if (encounter.observations.isEmpty() && encounterCreate.observations.isNotEmpty()) {
                            val observations = mutableListOf<Observation>()
                            for (submittedObs in encounterCreate.observations) {
                                val obs = Observation()
                                obs.concept = ConceptClass().apply { uuid = submittedObs.concept }
                                obs.value = submittedObs.value
                                
                                val label = getLabelForConcept(submittedObs.concept)
                                val valueString = submittedObs.value ?: ""
                                obs.display = "$label: $valueString"
                                observations.add(obs)
                            }
                            encounter.observations = observations
                        }

                        // Ensure all observations have correct display mapping for local DB
                        for (i in encounter.observations.indices) {
                            val obs = encounter.observations[i]
                            if (obs.person == null) obs.person = patient
                            
                            // Try to enrich thin observation with submitted data
                            if (i < encounterCreate.observations.size) {
                                val submittedObs = encounterCreate.observations[i]
                                if (obs.concept == null || obs.concept?.uuid == null) {
                                    obs.concept = ConceptClass().apply { uuid = submittedObs.concept }
                                }
                                if (obs.value == null) {
                                    obs.value = submittedObs.value
                                }
                            }
                            
                            // If display is missing, construct it
                            if (obs.display == null && obs.concept?.uuid != null) {
                                val label = getLabelForConcept(obs.concept?.uuid)
                                val valueString = obs.value ?: ""
                                obs.display = "$label: $valueString"
                            }
                        }

                        // Save the returned encounter locally so it shows up in dashboard tabs instantly
                        if (encounterVisit != null) encounterDAO.saveEncounter(encounter, encounterVisit.id)

                        updateEncounterCreate(encounterCreate.apply { synced = true }).execute()

                        SyncedPatientCleanupUtil.checkAndCleanupIfFullySynced(encounterCreate.patientId)
                        return@Callable ResultType.EncounterSubmissionSuccess
                    }
else {
                        throw Exception("syncEncounter error: ${message()}")
                    }
                }
            } else {
                // Update patient locally
                patient.addEncounters(encounterCreate.id)
                PatientDAO().updatePatient(patient.id!!, patient)
                // EncounterService will run to upload the encounter when online
                return@Callable ResultType.EncounterSubmissionLocalSuccess
            }
        })
    }


    /**
     * Creates an encounter directly on the server and returns it (with its server-assigned uuid).
     *
     * Unlike [saveEncounter], this requires connectivity and does not queue for later sync - it
     * exists for flows (like Visit Note) that need the created encounter's uuid immediately to
     * chain a dependent call, e.g. attaching diagnoses via `/patientdiagnoses`.
     *
     * @param encounterCreate the Encountercreate object to submit
     * @return the created Encounter
     */
    fun createEncounterOnline(encounterCreate: Encountercreate): Observable<Encounter> {
        return AppDatabaseHelper.createObservableIO(Callable {
            if (!NetworkUtils.isOnline()) throw Exception("Must be online to create this encounter")

            val activeVisit = VisitDAO().getActiveVisitByPatientId(encounterCreate.patientId!!).execute()
                ?: throw Exception("No active visit found for this patient locally.")
            if (activeVisit.uuid.isNullOrEmpty()) {
                throw Exception("This patient's active visit hasn't synced to the server yet. Please try again once you're back online.")
            }

            encounterCreate.visit = activeVisit.uuid
            if (encounterCreate.location == null) {
                encounterCreate.location = OpenmrsAndroid.getLocation()
            }

            restApi.createEncounter(encounterCreate).execute().run {
                if (isSuccessful && body() != null) {
                    val encounter = body()!!
                    encounterDAO.saveEncounter(encounter, activeVisit.id)
                    return@Callable encounter
                } else {
                    throw Exception("createEncounter error: ${message()}")
                }
            }
        })
    }

    /**
     * Updates an encounter to the server.
     *
     * @param uuid the UUID of the encounter to be updated.
     * @param encounterCreate  the Encountercreate object containing the updates, and must contain patient local id.
     */
    fun updateEncounter(uuid: String, encounterCreate: Encountercreate): Observable<Unit> {
        return AppDatabaseHelper.createObservableIO(Callable {
            if (!NetworkUtils.isOnline()) throw Exception("Must be online to update the encounter")

            restApi.updateEncounter(uuid, encounterCreate).execute().run {
                if (isSuccessful) {
                    // Update the visit linked to this encounter
                    val patient = PatientDAO().findPatientByID(encounterCreate.patientId)
                    visitRepository.syncVisitsData(patient).execute()

                    return@Callable
                } else {
                    throw Exception("updateEncounter error: ${message()}")
                }
            }
        })
    }

    /**
     * Get all encounter resources of a patient from the server.
     *
     * @param uuid the UUID of the patient
     * @return Observable<List<Resource>>
     */
    fun getAllEncounterResourcesByPatientUuid(uuid: String): Observable<List<Resource>> {
        return AppDatabaseHelper.createObservableIO(Callable {
            if (!NetworkUtils.isOnline()) throw Exception("Must be online to fetch encounters")

            restApi.getAllEncountersForPatientByPatientUuid(uuid).execute().run {
                if (isSuccessful) {
                    return@Callable this.body()?.results!!
                } else {
                    throw Exception("Get Encounters error: ${message()}")
                }
            }
        })
    }

    /**
     * Get all encounters of a patient from the server
     * and save to local database.
     *
     * @param uuid the UUID of the patient
     * @return Observable<Encounter>
     */
    fun getAllEncountersByPatientUuidAndSaveLocally(uuid: String): Observable<List<Encounter>> {
        return AppDatabaseHelper.createObservableIO(Callable {
            val encounterList: MutableList<Encounter> = mutableListOf()
            if (!NetworkUtils.isOnline()) throw Exception("Must be online to fetch encounters")

            restApi.getAllEncountersForPatientByPatientUuid(uuid).execute().run {
                if (isSuccessful && this.body() != null) {

                    val encounterResources: List<Resource> = this.body()!!.results
                    for (encounterResource in encounterResources) {
                        val encounter = getEncounterByUuid(encounterResource.uuid!!).execute()
                        encounterList.add(encounter)
                    }
                    encounterDAO.deleteAllStandaloneEncounters(uuid)      //delete previous list
                    encounterDAO.saveStandaloneEncounters(encounterList) //save latest list
                    return@Callable encounterList.toList()
                } else {
                    throw Exception("Get Encounters error: ${message()}")
                }
            }
        })
    }

    /**
     * Get all encounters of a patient from the server filtered by visit uuid
     *
     * @param visitUuid the UUID of the Visit
     * @return Observable<Resource>?
     */
    fun getAllEncounterResourcesByVisitUuid(visitUuid: String): Observable<Resource>? {
        var encounterResourceList: List<Resource> = mutableListOf()
        val fetchedVisit: Visit? = visitRepository.getVisit(visitUuid).execute()
        if(fetchedVisit != null) encounterResourceList = fetchedVisit.encounters

        return Observable.from(encounterResourceList)
    }

    /**
     * Get an Encounter from Encounter Uuid from the server
     *
     * @param uuid the UUID of the encounter
     * @return Observable<Encounter>
     */

    fun getEncounterByUuid(uuid: String): Observable<Encounter> {
        return AppDatabaseHelper.createObservableIO(Callable{
            if (!NetworkUtils.isOnline()) throw Exception("Must be online to fetch encounters")

            restApi.getEncounterByUuid(uuid).execute().run{
                if (isSuccessful && body() != null) {
                    return@Callable this.body()!!
                } else {
                    throw Exception("Get Encounters error: ${message()}")
                }
            }
        })
    }

    /**
     * Utility Function
     */

    fun saveLocallyIfNotExist(encounterList: List<Encounter>) {

        val existingStandaloneEncounters: List<StandaloneEncounterEntity> =
            encounterRoomDAO.getAllStandAloneEncounters().blockingGet()

        val encountersToInsert = mutableListOf<Encounter>()

        for (encounterToSave in encounterList) {
            var exists = false

            for (existingEncounter in existingStandaloneEncounters) {
                if (existingEncounter.uuid.equals(encounterToSave.uuid)) {
                    exists = true
                    break
                }
            }

            if (!exists) {
                encountersToInsert.add(encounterToSave)
            }
        }
        encounterDAO.saveStandaloneEncounters(encountersToInsert)
    }

    /**
     * Get all encounters of a patient from the server
     * filtered by the Encounter Type and save to local database.
     *
     * @param patient_uuid the UUID of the patient
     * @param encounterType_uuid the UUID of the EncounterType
     *
     * @return Observable<Encounter>
     */

    fun getAllEncountersByPatientUuidAndEncounterTypeAndSaveLocally(
        patient_uuid: String,
        encounterType_uuid: String
    ): Observable<List<Encounter>> {
        return AppDatabaseHelper.createObservableIO(Callable {
            val encounterList: MutableList<Encounter> = mutableListOf()
            if (!NetworkUtils.isOnline()) throw Exception("Must be online to fetch encounters")

            restApi.getEncounterResourcesByEncounterType(patient_uuid, encounterType_uuid).execute().run {

                    if (isSuccessful && this.body() != null) {

                        val encounterResources: List<Resource> = this.body()!!.results
                        for (encounterResource in encounterResources) {
                            val encounter = getEncounterByUuid(encounterResource.uuid!!).execute()
                            encounterList.add(encounter)
                        }

                        saveLocallyIfNotExist(encounterList)
                        return@Callable encounterList.toList()
                    } else {
                        throw Exception("Get Encounters error: ${message()}")
                    }
            }
        })
    }

    /**
     * Get all encounters of a patient from the server
     * filtered by the Order Type and save to local database.
     *
     * @param patient_uuid the UUID of the patient
     * @param orderType_uuid the UUID of the EncounterType
     *
     * @return Observable<Encounter>
     */

    fun getAllEncountersByPatientUuidAndOrderTypeAndSaveLocally(
        patient_uuid: String,
        orderType_uuid: String
    ): Observable<List<Encounter>> {
        return AppDatabaseHelper.createObservableIO(Callable {
            val encounterList: MutableList<Encounter> = mutableListOf()
            if (!NetworkUtils.isOnline()) throw Exception("Must be online to fetch encounters")

            restApi.getEncounterResourcesByOrderType(patient_uuid, orderType_uuid).execute()
                .run {

                    if (isSuccessful && this.body() != null) {

                        val encounterResources: List<Resource> = this.body()!!.results
                        for (encounterResource in encounterResources) {
                            val encounter = getEncounterByUuid(encounterResource.uuid!!).execute()
                            encounterList.add(encounter)
                        }

                        saveLocallyIfNotExist(encounterList)
                        return@Callable encounterList.toList()
                    } else {
                        throw Exception("Get Encounters error: ${message()}")
                    }
                }
        })
    }

    /**
     * Get all encounters of a patient from the server
     * filtered from the given Date and save to local database.
     *
     * @param patient_uuid the UUID of the patient
     * @param fromDate the String representation of Date in 'YYYY-MM-DD' format
     *
     * @return Observable<Encounter>
     */

    fun getAllEncountersByPatientUuidAndFromDateAndSaveLocally(
        patient_uuid: String,
        fromDate: String
    ): Observable<List<Encounter>> {
        return AppDatabaseHelper.createObservableIO(Callable {
            val encounterList: MutableList<Encounter> = mutableListOf()
            if (!NetworkUtils.isOnline()) throw Exception("Must be online to fetch encounters")

            restApi.getEncounterResourcesFromDate(patient_uuid, fromDate).execute()
                .run {

                    if (isSuccessful && this.body() != null) {

                        val encounterResources: List<Resource> = this.body()!!.results
                        for (encounterResource in encounterResources) {
                            val encounter = getEncounterByUuid(encounterResource.uuid!!).execute()
                            encounterList.add(encounter)
                        }

                        saveLocallyIfNotExist(encounterList)
                        return@Callable encounterList.toList()
                    } else {
                        throw Exception("Get Encounters error: ${message()}")
                    }
                }
        })
    }

    /**
     * Gets EncounterCreate object from database by its ID
     *
     * @param id id of the EncounterCreate to be fetched
     * @return EncounterCreate object found
     */
    fun getEncounterCreateFromDB(id: Long): Observable<Encountercreate?> {
        return AppDatabaseHelper.createObservableIO(Callable {
            return@Callable db.encounterCreateRoomDAO().getCreatedEncountersByID(id)
        })
    }

    /**
     * Saves Encountercreate object to database to be used to create an encounter in the server later.
     *
     * @param encounterCreate the EncounterCreate to be saved
     * @return the id of the entry saved to the database
     */
    fun saveEncounterCreateToDB(encounterCreate: Encountercreate): Observable<Long> {
        return AppDatabaseHelper.createObservableIO(Callable {
            return@Callable db.encounterCreateRoomDAO().addEncounterCreated(encounterCreate)
        })
    }

    /**
     * Updates an existing encounterCreate object in the database.
     *
     * @param encounterCreate the EncounterCreate to be updated
     * @return the number of updated rows in the database
     */
    fun updateEncounterCreate(encounterCreate: Encountercreate): Observable<Unit> {
        return AppDatabaseHelper.createObservableIO(Callable {
            return@Callable db.encounterCreateRoomDAO().updateExistingEncounter(encounterCreate)
        })
    }

    private fun getLabelForConcept(conceptUuid: String?): String {
        return when (conceptUuid?.uppercase()) {
            "5089AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA" -> "Weight (kg)"
            "5090AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA" -> "Height (cm)"
            "1342AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA" -> "Body Mass Index"
            "5085AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA" -> "Systolic blood pressure"
            "5086AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA" -> "Diastolic blood pressure"
            "5087AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA" -> "Pulse"
            "5088AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA" -> "Temperature (c)"
            "5092AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA" -> "Blood Oxygen Saturation"
            "5242AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA" -> "Respiratory Rate"
            else -> conceptUuid ?: "Observation"
        }
    }
}
