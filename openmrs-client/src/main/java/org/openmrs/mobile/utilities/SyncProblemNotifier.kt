package org.openmrs.mobile.utilities

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import androidx.localbroadcastmanager.content.LocalBroadcastManager
import com.openmrs.android_sdk.utilities.ToastUtil

/**
 * Tells the user something went wrong in a sync - what was left on the device and why - in a box
 * that stays until they close it. These messages run to several lines, too long to read in a
 * toast, which Android shows for 3.5 seconds at most.
 *
 * The screen in front shows the box (see ACBaseActivity). With no screen open to show it, the
 * message falls back to a long toast.
 */
object SyncProblemNotifier {

    const val ACTION_SYNC_PROBLEM = "org.openmrs.mobile.intent.action.SYNC_PROBLEM"
    const val EXTRA_MESSAGE = "message"

    /** Callable from any thread: the sync services run on worker threads. */
    @JvmStatic
    fun show(context: Context, message: String) {
        val appContext = context.applicationContext
        Handler(Looper.getMainLooper()).post {
            val shown = LocalBroadcastManager.getInstance(appContext)
                .sendBroadcast(Intent(ACTION_SYNC_PROBLEM).putExtra(EXTRA_MESSAGE, message))
            if (!shown) {
                ToastUtil.showLongToast(appContext, ToastUtil.ToastType.ERROR, message)
            }
        }
    }
}
