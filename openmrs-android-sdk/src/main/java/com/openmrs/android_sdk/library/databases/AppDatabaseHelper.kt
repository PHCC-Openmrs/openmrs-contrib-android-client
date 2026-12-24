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
package com.openmrs.android_sdk.library.databases

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.openmrs.android_sdk.library.OpenmrsAndroid
import com.openmrs.android_sdk.library.api.repository.FormRepository
import com.openmrs.android_sdk.library.dao.EncounterDAO
import com.openmrs.android_sdk.library.dao.EncounterRoomDAO
import com.openmrs.android_sdk.library.dao.ObservationDAO
import com.openmrs.android_sdk.library.dao.PatientDAO
import com.openmrs.android_sdk.library.databases.entities.AllergyEntity
import com.openmrs.android_sdk.library.databases.entities.EncounterEntity
import com.openmrs.android_sdk.library.databases.entities.ObservationEntity
import com.openmrs.android_sdk.library.databases.entities.StandaloneEncounterEntity
import com.openmrs.android_sdk.library.databases.entities.LocationEntity
import com.openmrs.android_sdk.library.databases.entities.VisitEntity
import com.openmrs.android_sdk.library.databases.entities.PatientEntity
import com.openmrs.android_sdk.library.databases.entities.StandaloneObservationEntity
import com.openmrs.android_sdk.library.databases.entities.AppointmentEntity
import com.openmrs.android_sdk.library.databases.entities.DosageFormEntity
import com.openmrs.android_sdk.library.databases.entities.DrugConceptEntity
import com.openmrs.android_sdk.library.databases.entities.DrugEntity
import com.openmrs.android_sdk.library.databases.entities.OrderEntity
import com.openmrs.android_sdk.library.databases.entities.ProgramEntity
import com.openmrs.android_sdk.library.di.entrypoints.RepositoryEntryPoint
import com.openmrs.android_sdk.library.models.Allergen
import com.openmrs.android_sdk.library.models.Allergy
import com.openmrs.android_sdk.library.models.Encounter
import com.openmrs.android_sdk.library.models.EncounterType
import com.openmrs.android_sdk.library.models.Observation
import com.openmrs.android_sdk.library.models.Patient
import com.openmrs.android_sdk.library.models.IdentifierType
import com.openmrs.android_sdk.library.models.PatientIdentifier
import com.openmrs.android_sdk.library.models.PersonAddress
import com.openmrs.android_sdk.library.models.PersonName
import com.openmrs.android_sdk.library.models.Resource
import com.openmrs.android_sdk.library.models.Visit
import com.openmrs.android_sdk.library.models.VisitAttribute
import com.openmrs.android_sdk.library.models.VisitType
import com.openmrs.android_sdk.library.models.Appointment
import com.openmrs.android_sdk.library.models.AppointmentLocationInfo
import com.openmrs.android_sdk.library.models.AppointmentServiceInfo
import com.openmrs.android_sdk.library.models.Person
import com.openmrs.android_sdk.library.models.ConceptClass
import com.openmrs.android_sdk.library.models.Drug
import com.openmrs.android_sdk.library.models.OrderEncounterInfo
import com.openmrs.android_sdk.library.models.OrderGet
import com.openmrs.android_sdk.library.models.OrderResource
import com.openmrs.android_sdk.library.models.ProgramGet
import com.openmrs.android_sdk.utilities.ApplicationConstants
import com.openmrs.android_sdk.utilities.DateUtils
import com.openmrs.android_sdk.utilities.DateUtils.convertTime
import com.openmrs.android_sdk.utilities.execute
import dagger.hilt.android.EntryPointAccessors
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import rx.Observable
import rx.schedulers.Schedulers
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.concurrent.Callable

object AppDatabaseHelper {

    /* Keys of the JSON a visit's attributes are stored under in `visits.attributes`. */
    private const val ATTRIBUTE_TYPE_KEY = "attributeType"
    private const val ATTRIBUTE_TYPE_DISPLAY_KEY = "attributeTypeDisplay"
    private const val VALUE_KEY = "value"
    private const val VALUE_DISPLAY_KEY = "valueDisplay"

    @JvmStatic
    fun convert(obs: Observation, encounterID: Long): ObservationEntity {
        val observationEntity = ObservationEntity()
        observationEntity.id = obs.id
        observationEntity.uuid = obs.uuid
        observationEntity.display = obs.display
        observationEntity.encounterKeyID = encounterID
        observationEntity.displayValue = obs.displayValue
        observationEntity.diagnosisOrder = obs.diagnosisOrder
        observationEntity.diagnosisList = obs.diagnosisList
        observationEntity.diagnosisCertainty = obs.diagnosisCertainty
        observationEntity.diagnosisNote = obs.diagnosisNote
        observationEntity.conceptuuid = obs.concept?.uuid
        observationEntity.patientUuid = obs.person?.uuid
        observationEntity.obsDateTime = obs.obsDatetime
        return observationEntity
    }

    @JvmStatic
    fun convert(obs: ObservationEntity): Observation {
        val encounterRoomDAO: EncounterRoomDAO = AppDatabase.getDatabase(
            OpenmrsAndroid.getInstance()!!.applicationContext
        ).encounterRoomDAO()

        val observation = Observation()

        val encounter = Encounter()
        encounter.uuid = encounterRoomDAO.getEncounterUuidByID(obs.encounterKeyID).toString()

        val person = Person()
        person.uuid = obs.patientUuid

        val concept = ConceptClass()
        concept.uuid = obs.conceptuuid

        observation.person = person
        observation.value = obs.displayValue
        observation.displayValue = obs.displayValue
        observation.concept = concept
        observation.uuid = obs.uuid
        observation.display = obs.display
        observation.encounter = encounter
        observation.diagnosisOrder = obs.diagnosisOrder
        observation.diagnosisList = obs.diagnosisList
        observation.diagnosisCertainty = obs.diagnosisCertainty
        observation.diagnosisNote = obs.diagnosisNote
        observation.obsDatetime = obs.obsDateTime

        return observation
    }

    @JvmStatic
    fun convert(observationEntityList: List<ObservationEntity>): List<Observation> {
        val observationList: MutableList<Observation> = ArrayList()
        for (entity in observationEntityList) {
            val obs = Observation()
            obs.id = entity.id
            obs.encounterID = entity.encounterKeyID
            obs.uuid = entity.uuid
            obs.display = entity.display
            obs.displayValue = entity.displayValue
            obs.diagnosisOrder = entity.diagnosisOrder
            obs.diagnosisList = entity.diagnosisList
            obs.setDiagnosisCertanity(entity.diagnosisCertainty)
            obs.diagnosisNote = entity.diagnosisNote
            val concept = ConceptClass()
            concept.uuid = entity.conceptuuid
            obs.concept = concept
            observationList.add(obs)
        }
        return observationList
    }

    @JvmStatic
    fun convert(encounter: Encounter, visitID: Long?): EncounterEntity {
        val encounterEntity = EncounterEntity()
        encounterEntity.id = encounter.id
        encounterEntity.display = encounter.display
        encounterEntity.uuid = encounter.uuid
        if (visitID != null) {
            encounterEntity.visitKeyId = visitID.toString()
        }
        encounterEntity.visitUuid = encounter.visit?.uuid ?: encounter.visitID?.toString()
        
        // Prefer the raw date string from the server to avoid local parsing errors
        encounterEntity.encounterDateTime = if (!encounter.encounterDate.isNullOrBlank()) {
            encounter.encounterDate!!
        } else if (encounter.encounterDatetime != null) {
            DateUtils.convertTime(encounter.encounterDatetime!!, DateUtils.OPEN_MRS_REQUEST_FORMAT)
        } else {
            DateUtils.getCurrentDateTime()
        }
        
        encounterEntity.encounterType = encounter.encounterType?.display ?: ""
        encounterEntity.patientUuid = encounter.patient?.uuid ?: encounter.patientUUID
        encounterEntity.formUuid = encounter.formUuid
        if (null == encounter.location) {
            encounterEntity.locationUuid = null
        } else {
            encounterEntity.locationUuid = encounter.location!!.uuid
        }
        if (encounter.encounterProviders.isEmpty()) {
            encounterEntity.encounterProviderUuid = null
        } else {
            encounterEntity.encounterProviderUuid = encounter.encounterProviders[0].uuid
        }
        return encounterEntity
    }

    @JvmStatic
    fun convertToStandalone(encounter: Encounter): StandaloneEncounterEntity {
        return StandaloneEncounterEntity(
            display = encounter.display,
            uuid = encounter.uuid,
            encounterDateTime = encounter.encounterDate,
            encounterType = encounter.encounterType?.uuid,
            patientUuid = encounter.patientUUID,
            formUuid = encounter.formUuid,
            locationUuid = encounter.location?.uuid,
            encounterProviderUuid = if(encounter.encounterProviders.isEmpty()) null
                                    else encounter.encounterProviders[0].uuid,
            visitUuid = encounter.visit?.uuid
        )
    }

    @JvmStatic
    fun convert(entity: EncounterEntity): Encounter {
        val encounter = Encounter()
        if (null != entity.encounterType) {
            encounter.encounterType = EncounterType(entity.encounterType)
        }
        encounter.id = entity.id
        if (null != entity.visitKeyId) {
            encounter.visitID = entity.visitKeyId.toLong()
        }
        encounter.uuid = entity.uuid
        encounter.display = entity.display
        encounter.setEncounterDatetime(entity.encounterDateTime)
        if (entity.visitUuid != null) {
            val visit = Visit()
            visit.uuid = entity.visitUuid
            encounter.visit = visit
        }
        encounter.observations = ObservationDAO().findObservationByEncounterID(entity.id!!)
        encounter.patient = PatientDAO().findPatientByUUID(entity.patientUuid)
        val location: LocationEntity? = try {
            AppDatabase
                    .getDatabase(OpenmrsAndroid.getInstance()?.applicationContext)
                    .locationRoomDAO()
                    .findLocationByUUID(entity.locationUuid)
                    .blockingGet()
        } catch (e: Exception) {
            null
        }
        encounter.location = location
        val formRepository: FormRepository = EntryPointAccessors.fromApplication(
                OpenmrsAndroid.getInstance()!!.applicationContext,
                RepositoryEntryPoint::class.java
        ).provideFormRepository()
        if (entity.formUuid != null) {
            encounter.form = formRepository.fetchFormByUuid(entity.formUuid!!).execute()
        }
        return encounter
    }

    @JvmStatic
    fun convert(visitEntity: VisitEntity): Visit {
        val visit = Visit()
        visit.id = visitEntity.id
        visit.uuid = visitEntity.uuid
        visit.display = visitEntity.display
        val visitType = VisitType()
        visitType.uuid = visitEntity.visitType
        visit.visitType = visitType
        try {
            val locationEntity = AppDatabase
                    .getDatabase(OpenmrsAndroid.getInstance()?.applicationContext)
                    .locationRoomDAO()
                    .findLocationByName(visitEntity.visitPlace)
                    .blockingGet()
            visit.location = locationEntity
        } catch (e: Exception) {
            visit.location = LocationEntity(visitEntity.visitPlace)
        }
        // The locations table only holds the login locations, so a visit whose location is not one
        // of them resolves above to a display-only entity. Restore the uuid the visit was saved
        // with regardless: pushing the visit, and enrolling its patient at that location, need it.
        if (visit.location.uuid.isNullOrEmpty()) visit.location.uuid = visitEntity.visitLocationUuid
        visit.startDatetime = visitEntity.startDate
        visit.stopDatetime = visitEntity.stopDate
        visit.attributes = deserializeVisitAttributes(visitEntity.attributes)
        visit.clientUuid = visitEntity.clientUuid
        visit.encounters = EncounterDAO().findEncountersByVisitID(visitEntity.id)
        visit.patient = PatientDAO().findPatientByID(visitEntity.patientKeyID)
        return visit
    }

    @JvmStatic
    fun convert(visit: Visit): VisitEntity {
        val visitEntity = VisitEntity()
        visitEntity.id = visit.id
        visitEntity.uuid = visit.uuid
        visitEntity.patientKeyID = visit.patient.id!!
        visitEntity.visitType = visit.visitType.display
        visitEntity.visitPlace = visit.location.display
        visitEntity.visitLocationUuid = visit.location.uuid
        visitEntity.isStartDate = visit.startDatetime
        visitEntity.stopDate = visit.stopDatetime
        visitEntity.attributes = serializeVisitAttributes(visit.attributes)
        visitEntity.clientUuid = visit.clientUuid
        return visitEntity
    }

    /**
     * Renders a visit's attributes as the JSON array held in `visits.attributes`. Returns null for
     * no attributes, so a visit without them is stored as NULL rather than an empty array - the
     * same distinction [Visit.attributes] itself draws.
     */
    @JvmStatic
    fun serializeVisitAttributes(attributes: List<VisitAttribute>?): String? {
        if (attributes.isNullOrEmpty()) return null
        val jsonArray = JSONArray()
        attributes.forEach { attribute ->
            val attributeType = attribute.attributeType
            if (!attributeType.isNullOrEmpty()) {
                jsonArray.put(JSONObject().apply {
                    put(ATTRIBUTE_TYPE_KEY, attributeType)
                    put(VALUE_KEY, attribute.value.orEmpty())
                    attribute.attributeTypeDisplay?.let { put(ATTRIBUTE_TYPE_DISPLAY_KEY, it) }
                    attribute.valueDisplay?.let { put(VALUE_DISPLAY_KEY, it) }
                })
            }
        }
        return if (jsonArray.length() == 0) null else jsonArray.toString()
    }

    /**
     * Reads back what [serializeVisitAttributes] wrote. Malformed JSON (only reachable by editing
     * the database by hand) reads as no attributes rather than throwing, which would take the
     * whole visit - and the visit list it is shown in - down with it.
     */
    @JvmStatic
    fun deserializeVisitAttributes(json: String?): List<VisitAttribute>? {
        if (json.isNullOrEmpty()) return null
        return try {
            val jsonArray = JSONArray(json)
            (0 until jsonArray.length()).mapNotNull { index ->
                val jsonObject = jsonArray.optJSONObject(index) ?: return@mapNotNull null
                VisitAttribute(
                    jsonObject.optString(ATTRIBUTE_TYPE_KEY).takeIf { it.isNotEmpty() } ?: return@mapNotNull null,
                    jsonObject.optString(VALUE_KEY)
                ).apply {
                    attributeTypeDisplay = jsonObject.optString(ATTRIBUTE_TYPE_DISPLAY_KEY).takeIf { it.isNotEmpty() }
                    valueDisplay = jsonObject.optString(VALUE_DISPLAY_KEY).takeIf { it.isNotEmpty() } ?: value
                }
            }.takeIf { it.isNotEmpty() }
        } catch (e: JSONException) {
            OpenmrsAndroid.getOpenMRSLogger()?.e("Could not read a visit's stored attributes", e)
            null
        }
    }

    @JvmStatic
    fun convert(patientEntity: PatientEntity): Patient {
        val logger = com.openmrs.android_sdk.library.OpenmrsAndroid.getOpenMRSLogger()
        val patient = Patient(patientEntity.id, patientEntity.encounters, null)
        patient.display = patientEntity.display
        patient.uuid = patientEntity.uuid
        if (patient.identifiers == null) {
            patient.identifiers = ArrayList()
        }
        if (!patientEntity.identifier.isNullOrEmpty()) {
            val openmrsIdIdentifier = PatientIdentifier()
            openmrsIdIdentifier.identifier = patientEntity.identifier
            openmrsIdIdentifier.identifierType = IdentifierType("OpenMRS ID").apply {
                uuid = ApplicationConstants.IdentifierSource.DEFAULT_IDENTIFIER_TYPE_UUID
            }
            openmrsIdIdentifier.preferred = true
            patient.identifiers.add(openmrsIdIdentifier)
        }
        if (!patientEntity.nationalId.isNullOrEmpty()) {
            val nationalIdIdentifier = PatientIdentifier()
            nationalIdIdentifier.identifier = patientEntity.nationalId
            nationalIdIdentifier.identifierType = IdentifierType("National ID").apply {
                uuid = ApplicationConstants.IdentifierSource.NATIONAL_ID_IDENTIFIER_TYPE_UUID
            }
            nationalIdIdentifier.preferred = false
            patient.identifiers.add(nationalIdIdentifier)
        }
        val personName = PersonName().apply {
            givenName = patientEntity.givenName
            middleName = patientEntity.middleName
            familyName = patientEntity.familyName
        }
        patient.names = listOf(personName)
        
        logger.i("[DB-Load] Patient ID: ${patient.id}, Name: '${personName.nameString}', Middle: '${personName.middleName}'")

        patient.gender = patientEntity.gender
        patient.birthdate = patientEntity.birthDate
        val photoByteArray = patientEntity.photo
        if (photoByteArray != null) {
            patient.photo = byteArrayToBitmap(photoByteArray)
        }
        val personAddress = PersonAddress()
        personAddress.address1 = patientEntity.address_1
        personAddress.address2 = patientEntity.address_2
        personAddress.postalCode = patientEntity.postalCode
        personAddress.country = patientEntity.country
        personAddress.stateProvince = patientEntity.state
        personAddress.cityVillage = patientEntity.city
        patient.addresses.add(personAddress)
        patient.attributes = patientEntity.attributes ?: ArrayList()
        if (patientEntity.causeOfDeath != null) {
            patient.causeOfDeath = Resource(ApplicationConstants.EMPTY_STRING, patientEntity.causeOfDeath, ArrayList(), 0)
        }
        patient.isDeceased = patientEntity.deceased == "true"
        patient.isIdentityLinkedOnly = patientEntity.isIdentityLinkedOnly
        return patient
    }

    @JvmStatic
    fun convert(patient: Patient): PatientEntity {
        val patientEntity = PatientEntity()
        val logger = com.openmrs.android_sdk.library.OpenmrsAndroid.getOpenMRSLogger()
        
        val pName = patient.name
        if (pName != null) {
            val nameStr = pName.nameString
            logger.i("[DB-Save] Patient Name: '$nameStr', Middle: '${pName.middleName}'")
            patientEntity.display = nameStr
            patientEntity.givenName = pName.givenName
            patientEntity.middleName = pName.middleName
            patientEntity.familyName = pName.familyName
        } else {
            patientEntity.display = ""
            logger.w("[DB-Save] Patient Name is null!")
        }
        
        patientEntity.uuid = patient.uuid
        
        val identifiers = patient.identifiers
        if (identifiers != null && !identifiers.isEmpty()) {
            // The OpenMRS ID and National ID are looked up by their identifier type's uuid, each
            // into their own column, rather than collapsing the whole list into one flat "the
            // identifier" value - a patient can (and, per current server config, must) have both.
            val openmrsIdIdentifier = identifiers.find {
                it.identifierType?.uuid == ApplicationConstants.IdentifierSource.DEFAULT_IDENTIFIER_TYPE_UUID
            }
            patientEntity.identifier = when {
                openmrsIdIdentifier != null -> openmrsIdIdentifier.identifier
                // No typed OpenMRS ID yet (e.g. not generated until syncPatient() runs). Only fall
                // back to guessing "the" identifier for legacy/untyped data - if every identifier
                // here already carries an explicit type (e.g. a National ID from the registration
                // form), guessing would wrongly borrow that other identifier's value.
                identifiers.none { it.identifierType != null } ->
                    (identifiers.find { it.preferred == true && it.identifier != null }
                        ?: identifiers.find { it.identifier != null }
                        ?: identifiers[0]).identifier
                else -> null
            }

            val nationalIdIdentifier = identifiers.find {
                it.identifierType?.uuid == ApplicationConstants.IdentifierSource.NATIONAL_ID_IDENTIFIER_TYPE_UUID
            }
            patientEntity.nationalId = nationalIdIdentifier?.identifier

            logger.i("[DB-Save] Patient Identifier list size: ${identifiers.size}, OpenMRS ID: '${patientEntity.identifier}', National ID: '${patientEntity.nationalId}'")
        } else {
            logger.w("[DB-Save] Patient has NO identifiers!")
        }

        patientEntity.gender = patient.gender
        patientEntity.birthDate = patient.birthdate
        patientEntity.deathDate = null
        if (null != patient.causeOfDeath) {
            if (patient.causeOfDeath.display == null) {
                patientEntity.causeOfDeath = null
            } else {
                patientEntity.causeOfDeath = patient.causeOfDeath.display
            }
        } else {
            patientEntity.causeOfDeath = null
        }
        patientEntity.age = null
        if (patient.photo != null) {
            patientEntity.photo = bitmapToByteArray(patient.photo)
        } else {
            patientEntity.photo = null
        }
        if (null != patient.address) {
            patientEntity.address_1 = patient.address.address1
            patientEntity.address_2 = patient.address.address2
            patientEntity.postalCode = patient.address.postalCode
            patientEntity.country = patient.address.country
            patientEntity.state = patient.address.stateProvince
            patientEntity.city = patient.address.cityVillage
        }
        patientEntity.encounters = patient.encounters
        patientEntity.deceased = (patient.isDeceased ?: false).toString()
        patientEntity.attributes = patient.attributes ?: ArrayList()
        patientEntity.isIdentityLinkedOnly = patient.isIdentityLinkedOnly
        return patientEntity
    }

    @JvmStatic
    fun convert(allergy: Allergy, patientID: String?): AllergyEntity {
        val allergyEntity = AllergyEntity()
        allergyEntity.uuid = allergy.uuid
        allergyEntity.patientId = patientID
        allergyEntity.comment = allergy.comment
        if (allergy.severity != null) {
            allergyEntity.severityDisplay = allergy.severity!!.display
            allergyEntity.severityUUID = allergy.severity!!.uuid
        }
        allergyEntity.allergenDisplay = allergy.allergen!!.codedAllergen!!.display
        allergyEntity.allergenUUID = allergy.allergen!!.codedAllergen!!.uuid
        allergyEntity.allergenType = allergy.allergen!!.allergenType
        allergyEntity.allergyReactions = allergy.reactions
        return allergyEntity
    }

    @JvmStatic
    @JvmName("convertTo")
    fun convert(entities: List<AllergyEntity>): List<Allergy> {
        val allergies = ArrayList<Allergy>()
        for (allergyEntity in entities) {
            allergies.add(convert(allergyEntity))
        }
        return allergies
    }

    @JvmStatic
    fun convert(allergyEntity: AllergyEntity): Allergy {
        val allergy = Allergy()
        allergy.id = allergyEntity.id
        allergy.uuid = allergyEntity.uuid
        allergy.comment = allergyEntity.comment
        if (allergyEntity.allergyReactions != null) {
            allergy.reactions = allergyEntity.allergyReactions!!
        } else {
            allergy.reactions = ArrayList()
        }
        val allergen = Allergen()
        allergen.allergenType = allergyEntity.allergenType
        allergen.codedAllergen = Resource(allergyEntity.allergenUUID!!, allergyEntity.allergenDisplay!!, ArrayList(), 1)
        allergy.allergen = allergen
        if (allergyEntity.severityDisplay != null) {
            allergy.severity = Resource(allergyEntity.severityUUID!!, allergyEntity.severityDisplay!!, ArrayList(), 1)
        }
        return allergy
    }

    @JvmStatic
    fun convertToStandalone(observation: Observation): StandaloneObservationEntity {
        return StandaloneObservationEntity(
            uuid = observation.uuid,
            display = observation.display,
            encounterUuid = observation.encounter?.uuid,
            patientUuid = observation.person?.uuid,
            locationUuid = observation.location?.uuid,
            value = observation.value.toString(),
            status = observation.status,
            obsDateTime = observation.obsDatetime,
            interpretation = observation.interpretation,
            conceptuuid = observation.concept?.uuid,
            order = observation.order,
            comment = observation.comment
        )
    }

    private fun bitmapToByteArray(image: Bitmap): ByteArray {
        val outputStream = ByteArrayOutputStream()
        image.compress(Bitmap.CompressFormat.PNG, 0, outputStream)
        return outputStream.toByteArray()
    }

    private fun byteArrayToBitmap(imageByteArray: ByteArray): Bitmap {
        val inputStream = ByteArrayInputStream(imageByteArray)
        return BitmapFactory.decodeStream(inputStream)
    }

    @JvmStatic
    fun <T> createObservableIO(func: Callable<T>?): Observable<T> {
        return Observable.fromCallable(func)
                .subscribeOn(Schedulers.io())
    }

    fun convert(appointment: Appointment, patientUuid: String): AppointmentEntity {
        val appointmentEntity = AppointmentEntity()
        appointmentEntity.uuid = appointment.uuid ?: ""
        appointmentEntity.patientUuid = patientUuid
        appointmentEntity.appointmentNumber = appointment.appointmentNumber
        appointmentEntity.serviceName = appointment.service?.name
        appointmentEntity.locationName = appointment.location?.name
        appointmentEntity.startDateTime = appointment.startDateTime
        appointmentEntity.endDateTime = appointment.endDateTime
        appointmentEntity.appointmentKind = appointment.appointmentKind
        appointmentEntity.status = appointment.status
        appointmentEntity.comments = appointment.comments
        return appointmentEntity
    }

    fun convert(appointmentEntity: AppointmentEntity): Appointment {
        val appointment = Appointment()
        appointment.uuid = appointmentEntity.uuid
        appointment.appointmentNumber = appointmentEntity.appointmentNumber
        appointment.service = AppointmentServiceInfo().apply { name = appointmentEntity.serviceName }
        appointment.location = AppointmentLocationInfo().apply { name = appointmentEntity.locationName }
        appointment.startDateTime = appointmentEntity.startDateTime
        appointment.endDateTime = appointmentEntity.endDateTime
        appointment.appointmentKind = appointmentEntity.appointmentKind
        appointment.status = appointmentEntity.status
        appointment.comments = appointmentEntity.comments
        return appointment
    }

    /**
     * Convert a retrofit model response to Room Entity
     *
     * @param orderGet the deserialized response from JSON
     *
     * @return the type OrderEntity
     */
    fun convert(orderGet: OrderGet): OrderEntity {
        val orderEntity = OrderEntity().apply {
            uuid = orderGet.uuid ?: ""
            display = orderGet.display
            action = orderGet.action ?: ""
            accessionNumber = orderGet.accessionNumber ?: ""
            autoExpireDate = orderGet.autoExpireDate ?: ""
            careSettingName = orderGet.careSetting?.display ?: ""
            conceptUuid = orderGet.concept?.uuid ?: ""
            conceptDisplay = orderGet.concept?.display ?: ""
            patientUuid = orderGet.patient?.uuid ?: ""
            dateActivated = orderGet.dateActivated ?: ""
            dateStopped = orderGet.dateStopped ?: ""
            urgency = orderGet.urgency ?: ""
            orderer.display = orderGet.orderer?.display ?: ""
            orderer.uuid = orderGet.orderer?.uuid ?: ""
            fulfillerStatus = orderGet.fulfillerStatus ?: ""
            instructions = orderGet.instructions ?: ""
            orderType.uuid = orderGet.orderType?.uuid ?: ""
            orderType.display = orderGet.orderType?.display ?: ""
            encounterUuid = orderGet.encounter?.uuid ?: ""
            commentToFulfiller = orderGet.commentToFulfiller ?: ""
            scheduledDate = orderGet.scheduledDate ?: ""
            orderReason = orderGet.orderReason ?: ""
            orderNumber = orderGet.orderNumber ?: ""
        }
        return orderEntity
    }

    /**
     * Convert a cached Room entity back to the retrofit model shape, for offline fallback.
     *
     * @param orderEntity the cached entity
     *
     * @return the type OrderGet
     */
    fun convert(orderEntity: OrderEntity): OrderGet {
        val orderGet = OrderGet()
        orderGet.uuid = orderEntity.uuid
        orderGet.display = orderEntity.display
        orderGet.action = orderEntity.action
        orderGet.accessionNumber = orderEntity.accessionNumber
        orderGet.autoExpireDate = orderEntity.autoExpireDate
        orderGet.careSetting = OrderResource().apply { display = orderEntity.careSettingName }
        orderGet.concept = OrderResource().apply { uuid = orderEntity.conceptUuid; display = orderEntity.conceptDisplay }
        orderGet.patient = OrderResource().apply { uuid = orderEntity.patientUuid }
        orderGet.dateActivated = orderEntity.dateActivated
        orderGet.dateStopped = orderEntity.dateStopped
        orderGet.urgency = orderEntity.urgency
        orderGet.orderer = OrderResource().apply { uuid = orderEntity.orderer.uuid; display = orderEntity.orderer.display }
        orderGet.fulfillerStatus = orderEntity.fulfillerStatus
        orderGet.instructions = orderEntity.instructions
        orderGet.orderType = OrderResource().apply { uuid = orderEntity.orderType.uuid; display = orderEntity.orderType.display }
        orderGet.encounter = OrderEncounterInfo().apply { uuid = orderEntity.encounterUuid }
        orderGet.commentToFulfiller = orderEntity.commentToFulfiller
        orderGet.scheduledDate = orderEntity.scheduledDate
        orderGet.orderReason = orderEntity.orderReason
        orderGet.orderNumber = orderEntity.orderNumber
        return orderGet
    }

    /**
     * Convert a retrofit model response to Room Entity
     *
     * @param drugList the list of type Drug
     *
     * @return the list of type DrugEntity
     */
    fun convertDrugListToEntityList(drugList: List<Drug>): List<DrugEntity> {
        val drugEnitityList = mutableListOf<DrugEntity>()

        for(drug in drugList){
            val dosageFormConverted = DosageFormEntity().apply{
                uuid = drug.dosageForm!!.uuid!!
                display = drug.dosageForm!!.display!!
            }
            val conceptConverted = DrugConceptEntity().apply {
                uuid = drug.concept!!.uuid!!
                display = drug.dosageForm!!.display!!
            }
            val drugEntity = DrugEntity().apply {
                uuid = drug.uuid!!
                display = drug.display!!
                description = drug.description ?: "No Description"
                combination = drug.combination!!
                maximumDailyDose = drug.maximumDailyDose ?: 0
                minimumDailyDose = drug.minimumDailyDose ?: 0
                concept = conceptConverted
                dosageForm = dosageFormConverted
                drugReferenceMaps = drug.drugReferenceMaps
                ingredients = drug.ingredients
                name = drug.name!!
                retired = drug.retired!!
                strength = drug.strength ?: "NA"
                resourceVersion = drug.resourceVersion!!
            }
            drugEnitityList.add(drugEntity)
        }
        return drugEnitityList
    }

    /**
     * Convert a retrofit model response to Room Entity
     *
     * @param drug the type Drug
     *
     * @return the type DrugEntity
     */
    fun convert(drug: Drug): DrugEntity {
        val dosageFormConverted = DosageFormEntity().apply {
            uuid = drug.dosageForm!!.uuid!!
            display = drug.dosageForm!!.display!!
        }
        val conceptConverted = DrugConceptEntity().apply {
            uuid = drug.concept!!.uuid!!
            display = drug.dosageForm!!.display!!
        }
        val drugEntity = DrugEntity().apply {
            uuid = drug.uuid!!
            display = drug.display!!
            description = drug.description ?: "No Description"
            combination = drug.combination!!
            maximumDailyDose = drug.maximumDailyDose ?: 0
            minimumDailyDose = drug.minimumDailyDose ?: 0
            concept = conceptConverted
            dosageForm = dosageFormConverted
            drugReferenceMaps = drug.drugReferenceMaps
            ingredients = drug.ingredients
            name = drug.name!!
            retired = drug.retired!!
            strength = drug.strength ?: "NA"
            resourceVersion = drug.resourceVersion!!
        }
        return drugEntity
    }
    
    
    /**
     * Convert a retrofit model response to Room Entity
     *
     * @param programList the list of type ProgramGet
     *
     * @return the list of type ProgramEntity
     */
    fun convertProgramListToEntityList(programList: List<ProgramGet>): List<ProgramEntity> {
        val programEnitityList = mutableListOf<ProgramEntity>()

        for(program in programList){
            val programEntity = ProgramEntity().apply {
                uuid = program.uuid
                name = program.name
                allWorkflows = program.allWorkflows
            }
            programEnitityList.add(programEntity)
        }
        return programEnitityList
    }

    /**
     * Convert a retrofit model response to Room Entity
     *
     * @param program the type ProgramGet
     *
     * @return the type ProgramEntity
     */
    fun convert(program: ProgramGet): ProgramEntity {
        val programEntity = ProgramEntity().apply {
            uuid = program.uuid
            name = program.name
            allWorkflows = program.allWorkflows
        }
        return programEntity
    }
}
