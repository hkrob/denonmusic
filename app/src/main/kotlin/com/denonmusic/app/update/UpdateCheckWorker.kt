package com.denonmusic.app.update

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.denonmusic.app.BuildConfig

/**
 * Background half of the updater. Refreshes [UpdatePrefsStore]'s cached release, same as [UpdateViewModel.check], and
 * when automatic installs are on (the default) and Android allows this app to install, downloads the update and hands
 * it to [ApkInstaller] - from Android 12 that usually completes without the user doing anything.
 */
class UpdateCheckWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        return try {
            val store = UpdatePrefsStore(applicationContext)
            val latest = UpdateManager.checkLatest() ?: return Result.success()
            if (UpdateManager.isNewer(latest.versionName, BuildConfig.VERSION_NAME)) {
                store.saveLatestRelease(latest)
                if (store.autoInstall && ApkInstaller.canInstall(applicationContext)) {
                    // In use: try again shortly (WorkManager backs off by itself), as the next scheduled check can be a
                    // month away. Asked again after the download, which leaves time to open the app or press play.
                    if (ApkInstaller.inUse()) return Result.retry()
                    val file = UpdateManager.download(applicationContext, latest) {}
                    if (ApkInstaller.inUse()) return Result.retry()
                    ApkInstaller.install(applicationContext, file, latest.versionName)
                }
            } else {
                store.clearLatestRelease()
            }
            Result.success()
        } catch (e: Exception) {
            Result.retry()
        }
    }
}
