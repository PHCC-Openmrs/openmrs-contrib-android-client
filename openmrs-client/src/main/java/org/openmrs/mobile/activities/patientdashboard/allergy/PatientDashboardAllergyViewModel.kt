package org.openmrs.mobile.activities.patientdashboard.allergy

import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.SavedStateHandle
import com.openmrs.android_sdk.library.api.repository.AllergyRepository
import com.openmrs.android_sdk.library.dao.PatientDAO
import com.openmrs.android_sdk.library.models.Allergy
import com.openmrs.android_sdk.library.models.OperationType.PatientAllergyFetching
import com.openmrs.android_sdk.library.models.Patient
import com.openmrs.android_sdk.library.models.ResultType
import com.openmrs.android_sdk.utilities.ApplicationConstants.BundleKeys.PATIENT_ID_BUNDLE
import dagger.hilt.android.lifecycle.HiltViewModel
import org.openmrs.mobile.activities.BaseViewModel
import rx.android.schedulers.AndroidSchedulers
import javax.inject.Inject

@HiltViewModel
class PatientDashboardAllergyViewModel @Inject constructor(
        private val patientDAO: PatientDAO,
        private val allergyRepository: AllergyRepository,
        private val savedStateHandle: SavedStateHandle
) : BaseViewModel<List<Allergy>>() {

    private val patientId: Long = savedStateHandle.get(PATIENT_ID_BUNDLE)!!

    /**
     * The patient, or null once it is no longer on the device - auto-delete removes a patient as
     * soon as everything about them has synced, which can happen while this screen is open.
     * PatientDashboardActivity closes itself when that happens; until it has, callers skip their
     * work instead of crashing.
     */
    fun getPatient(): Patient? = patientDAO.findPatientByID(patientId)

    fun fetchAllergies() {
        setLoading(PatientAllergyFetching)
        addSubscription(allergyRepository.getAllergyFromDatabase(patientId.toString())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(
                        { allergies: List<Allergy> -> setContent(allergies, PatientAllergyFetching) },
                        { setError(it, PatientAllergyFetching) }
                )
        )
    }

    fun deleteAllergy(allergyUuid: String): LiveData<ResultType> {
        setLoading()
        val liveData = MutableLiveData<ResultType>()
        val patientUuid = getPatient()?.uuid
        if (patientUuid == null) {
            liveData.value = ResultType.AllergyDeletionError
            return liveData
        }
        addSubscription(allergyRepository.deleteAllergy(patientUuid, allergyUuid)
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(
                        { deletionStatus -> liveData.value = deletionStatus },
                        { liveData.value = ResultType.AllergyDeletionError }
                )
        )
        return liveData
    }
}
