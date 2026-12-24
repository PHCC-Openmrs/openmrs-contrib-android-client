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
package org.openmrs.mobile.activities.patientdashboard

import android.animation.ObjectAnimator
import android.content.Intent
import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import androidx.activity.OnBackPressedCallback
import androidx.activity.viewModels
import androidx.lifecycle.Observer
import androidx.viewpager.widget.ViewPager
import com.openmrs.android_sdk.library.models.OperationType.PatientDeleting
import com.openmrs.android_sdk.library.models.OperationType.PatientSynchronizing
import com.openmrs.android_sdk.library.models.Result
import com.openmrs.android_sdk.utilities.ApplicationConstants.BundleKeys.PATIENT_ID_BUNDLE
import com.openmrs.android_sdk.utilities.ApplicationConstants.Privileges.ADD_ALLERGIES
import com.openmrs.android_sdk.utilities.ApplicationConstants.Privileges.DELETE_PATIENTS
import com.openmrs.android_sdk.utilities.ApplicationConstants.Privileges.EDIT_PATIENTS
import com.openmrs.android_sdk.utilities.NetworkUtils
import com.openmrs.android_sdk.utilities.ToastUtil
import dagger.hilt.android.AndroidEntryPoint
import org.openmrs.mobile.R
import org.openmrs.mobile.api.ConnectivityStateMonitor
import org.openmrs.mobile.activities.ACBaseActivity
import org.openmrs.mobile.activities.addeditallergy.AddEditAllergyActivity
import org.openmrs.mobile.activities.addeditpatient.AddEditPatientActivity
import org.openmrs.mobile.databinding.ActivityPatientDashboardBinding
import org.openmrs.mobile.utilities.ThemeUtils.isDarkModeActivated
import org.openmrs.mobile.utilities.makeGone
import org.openmrs.mobile.utilities.makeVisible

@AndroidEntryPoint
class PatientDashboardActivity : ACBaseActivity() {
    private var _binding: ActivityPatientDashboardBinding? = null
    private val binding get() = _binding!!

    private val viewModel: PatientDashboardMainViewModel by viewModels()

    private var patientId: Long = 0
    var isActionFABOpen = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        _binding = ActivityPatientDashboardBinding.inflate(layoutInflater)
        setContentView(binding.root)

        onBackPressedDispatcher.addCallback(this, onBackPressedCallback)

        with(supportActionBar!!) {
            elevation = 0f
            title = getString(R.string.app_name)
        }

        if (!viewModel.isPatientFound) {
            // e.g. a stale "recently viewed patient"/restored-activity reference to a patient
            // that's no longer cached locally (deleted, or local data was reset).
            ToastUtil.error(getString(R.string.get_patient_from_database_error))
            finish()
            return
        }

        patientId = viewModel.patientId

        setupObserver()
        setupActionFABs()
        if (NetworkUtils.isOnline()) viewModel.syncPatientData()
        else initViewPager()
    }

    private fun setupObserver() {
        viewModel.result.observe(this, Observer { result ->
            when (result) {
                is Result.Loading -> {
                    when (result.operationType) {
                        PatientSynchronizing -> showProgressDialog(R.string.action_synchronize_patients)
                        else -> {
                        }
                    }
                }
                is Result.Success -> {
                    dismissCustomFragmentDialog()
                    when (result.operationType) {
                        PatientSynchronizing -> {
                            ToastUtil.success(getString(R.string.synchronize_patient_successful))
                            initViewPager()
                        }
                        PatientDeleting -> {
                            ToastUtil.success(getString(R.string.delete_patient_successful))
                            finish()
                        }
                        else -> {
                        }
                    }
                }
                is Result.Error -> {
                    dismissCustomFragmentDialog()
                    when (result.operationType) {
                        PatientSynchronizing -> {
                            // Specific, actionable failures (e.g. a duplicate identifier already
                            // registered to another patient) carry a clean message worth showing
                            // as-is; anything else (e.g. the raw server error body) falls back to
                            // the generic message rather than leaking technical detail to the user.
                            val message = result.throwable.message
                            val displayMessage = if (!message.isNullOrBlank() && !message.startsWith("syncPatient server error:")) {
                                message
                            } else {
                                getString(R.string.synchronize_patient_error)
                            }
                            ToastUtil.error(displayMessage)
                            initViewPager()
                        }
                        PatientDeleting -> ToastUtil.error(getString(R.string.delete_patient_error))
                        else -> {
                        }
                    }
                }
                else -> throw IllegalStateException()
            }
        })
    }

    private fun syncPatient() {
        if (NetworkUtils.isOnline()) {
            viewModel.syncPatientData()
            // syncPatientData() only pushes/pulls this patient's own record - it never touches
            // pending visits or encounters (offline-filled forms), which are only ever flushed by
            // the PatientService -> VisitService -> EncounterService chain kicked off here. Without
            // this, "Synchronize" looked like it worked (the patient record synced) while a form
            // filled offline for that patient stayed stuck on the device indefinitely.
            ConnectivityStateMonitor.triggerSync(applicationContext)
        } else {
            ToastUtil.notify(getString(R.string.synchronize_patient_network_error))
        }
    }

    fun deletePatient() {
        viewModel.deletePatient()
    }

    /** True if the current tab is the Details tab. */
    private fun isDetailsTab(position: Int): Boolean {
        val adapter = binding.pager.adapter as? PatientDashboardPagerAdapter ?: return false
        return adapter.tabTypeAt(position) == PatientDashboardPagerAdapter.TabType.DETAILS
    }

    /** True if the current tab is the Allergy tab AND the user may add an allergy from it. */
    private fun isAddAllergyTab(position: Int): Boolean {
        val adapter = binding.pager.adapter as? PatientDashboardPagerAdapter ?: return false
        return adapter.tabTypeAt(position) == PatientDashboardPagerAdapter.TabType.ALLERGY && hasPrivilege(ADD_ALLERGIES)
    }

    /**
     * The action FAB only has a defined action on Details (edit/delete demographics, expandable)
     * and Allergy (add allergy). It has no purpose on Diagnosis/Visits/Vitals/Charts, so it's
     * hidden there. Always closes any open sub-FAB menu first, so it can never leak/stack across
     * tab changes (previously only closed when landing specifically on the Allergy tab).
     */
    private fun updateActionFabForPage(position: Int) {
        closeFABs(animate = false)
        with(binding.actionsFab.activityDashboardActionFab) {
            when {
                isAddAllergyTab(position) -> {
                    makeVisible()
                    setImageResource(R.drawable.ic_add)
                }
                isDetailsTab(position) -> {
                    makeVisible()
                    setImageResource(R.drawable.ic_edit_white_24dp)
                }
                else -> makeGone()
            }
        }
    }

    private fun initViewPager() {
        val adapter = PatientDashboardPagerAdapter(supportFragmentManager, this, patientId)
        with(binding) {
            if (isDarkModeActivated()) tabhost.setBackgroundColor(resources.getColor(R.color.black_dark_mode))
            pager.offscreenPageLimit = adapter.count - 1
            pager.adapter = adapter
            tabhost.setupWithViewPager(pager)
            pager.addOnPageChangeListener(object : ViewPager.OnPageChangeListener {
                override fun onPageScrolled(position: Int, positionOffset: Float, positionOffsetPixels: Int) {}
                override fun onPageSelected(position: Int) = updateActionFabForPage(position)
                override fun onPageScrollStateChanged(state: Int) {}
            })
            updateActionFabForPage(pager.currentItem)
        }
    }

    private fun setupActionFABs() {
        with(binding.actionsFab) {
            activityDashboardActionFab.setOnClickListener {
                if (isAddAllergyTab(binding.pager.currentItem)) {
                    Intent(this@PatientDashboardActivity, AddEditAllergyActivity::class.java)
                            .putExtra(PATIENT_ID_BUNDLE, patientId)
                            .apply { startActivity(this) }
                } else {
                    if (!isActionFABOpen) openFABs()
                    else closeFABs()
                }
            }
            activityDashboardDeleteFab.setOnClickListener { showDeletePatientDialog() }
            activityDashboardUpdateFab.setOnClickListener { startPatientUpdateActivity(patientId) }
        }
    }

    private fun openFABs() {
        animateMainFABIcon()
        with(binding.actionsFab) {
            if (hasPrivilege(DELETE_PATIENTS)) {
                customFabDeleteLl.makeVisible()
                customFabDeleteLl.animate().translationY(-resources!!.getDimension(R.dimen.custom_fab_bottom_margin_55))
            }
            if (hasPrivilege(EDIT_PATIENTS)) {
                customFabUpdateLl.makeVisible()
                customFabUpdateLl.animate().translationY(-resources!!.getDimension(R.dimen.custom_fab_bottom_margin_105))
            }
        }
        isActionFABOpen = true
    }

    private fun closeFABs(animate: Boolean = true) {
        if (animate) animateMainFABIcon()
        with(binding.actionsFab) {
            customFabDeleteLl.animate().translationY(0f)
            customFabUpdateLl.animate().translationY(0f)
            customFabDeleteLl.makeGone()
            customFabUpdateLl.makeGone()
        }
        isActionFABOpen = false
    }

    private fun animateMainFABIcon() {
        with(binding.actionsFab.activityDashboardActionFab) {
            if (!isActionFABOpen) {
                ObjectAnimator.ofFloat(this, "rotation", 0f, 180f).setDuration(500).start()
                handler.postDelayed(
                        { setImageDrawable(resources.getDrawable(R.drawable.ic_close_white_24dp)) },
                        400
                )
            } else {
                ObjectAnimator.ofFloat(this, "rotation", 180f, 0f).setDuration(500).start()
                handler.postDelayed(
                        { setImageDrawable(resources.getDrawable(R.drawable.ic_edit_white_24dp)) },
                        400
                )
            }
        }
    }

    private fun startPatientUpdateActivity(patientId: Long) {
        Intent(this, AddEditPatientActivity::class.java)
                .putExtra(PATIENT_ID_BUNDLE, patientId)
                .apply { startActivity(this) }
    }

    override fun onResume() {
        super.onResume()
        // Auto-delete may have removed the patient while this screen was open or in the
        // background (once everything about them synced). Close instead of showing a patient that
        // is no longer here; the tabs skip their own loading meanwhile rather than crash.
        if (viewModel.isPatientFound && !viewModel.isPatientStillOnDevice()) {
            ToastUtil.notify(R.string.patient_removed_after_sync)
            finish()
        }
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        super.onCreateOptionsMenu(menu)
        menuInflater.inflate(R.menu.patient_details_menu, menu)
        menuInflater.inflate(R.menu.patient_dashboard_menu, menu)
        return true
    }

    override fun onPrepareOptionsMenu(menu: Menu): Boolean {
        super.onPrepareOptionsMenu(menu)
        menu.findItem(R.id.actionDelete)?.isVisible = hasPrivilege(DELETE_PATIENTS)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            R.id.actionSynchronize -> syncPatient()
            R.id.actionDelete -> showDeletePatientDialog()
            else -> return super.onOptionsItemSelected(item)
        }
        return true
    }

    private val onBackPressedCallback = object : OnBackPressedCallback(true) {
        override fun handleOnBackPressed() {
            if (isActionFABOpen) closeFABs()
            else finish()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        _binding = null
    }
}
