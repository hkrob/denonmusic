package com.denonmusic.app.update

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import androidx.core.content.IntentCompat

/**
 * The system installer's verdict on a session [ApkInstaller] committed. When Android still wants the user to confirm
 * (the first self-update, or Android 11 and older), the dialog opens straight away if the app is on screen; otherwise a
 * notification leads to it, since an app in the background can't open an activity.
 */
class InstallResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val version = intent.getStringExtra(EXTRA_VERSION)
        when (val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirm = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java) ?: return
                if (ApkInstaller.isForeground()) {
                    runCatching { context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                        .onFailure { UpdateNotifier.confirmInstall(context, confirm, version) }
                } else {
                    UpdateNotifier.confirmInstall(context, confirm, version)
                }
            }
            // Success leaves the background flag for UpdatedReceiver, which may run before or after this.
            PackageInstaller.STATUS_SUCCESS -> UpdateNotifier.cancel(context)
            PackageInstaller.STATUS_FAILURE_ABORTED -> UpdatedReceiver.markBackground(context, null)
            else -> {
                UpdatedReceiver.markBackground(context, null)
                UpdateNotifier.failed(context, version, intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "code $status")
            }
        }
    }

    companion object {
        const val EXTRA_VERSION = "update_version"
    }
}
