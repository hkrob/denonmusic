package com.denonmusic.app.update

import android.app.ActivityManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.pm.PackageInfoCompat
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/**
 * Installs a downloaded update in place, the way robFX and Bus Arrivals do: a PackageInstaller session asking for no
 * user action, so from Android 12 an update this app installs itself goes through without a dialog (the first one, or
 * one after the app was last installed by something else, may still ask). The old ACTION_VIEW hand-off always showed
 * the system installer and only worked with the app on screen; this works from a background worker too.
 *
 * Shared, file for file, by the Android apps that self-update from GitHub releases. Keep them in step.
 */
object ApkInstaller {
    @Suppress("DEPRECATION")
    private val SIGNATURE_FLAGS =
        if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES

    fun canInstall(context: Context): Boolean = Build.VERSION.SDK_INT < 26 || context.packageManager.canRequestPackageInstalls()

    /**
     * The file must really be this app, newer, and signed with the same key. Android would refuse a different key at
     * install time anyway, but only after a confirm dialog and with a vague error.
     */
    fun verify(context: Context, file: File) {
        val pm = context.packageManager
        val archive = pm.getPackageArchiveInfo(file.path, SIGNATURE_FLAGS) ?: throw IOException("Downloaded file isn't a valid APK")
        if (archive.packageName != context.packageName) throw IOException("Downloaded APK is for a different app")
        val installed = pm.getPackageInfo(context.packageName, SIGNATURE_FLAGS)
        if (PackageInfoCompat.getLongVersionCode(archive) <= PackageInfoCompat.getLongVersionCode(installed)) {
            throw IOException("Downloaded APK isn't newer than this one")
        }
        val mine = signers(installed)
        if (mine.isNotEmpty() && signers(archive).none { it in mine }) throw IOException("Downloaded APK is signed with a different key")
    }

    /** SHA-256 of each signing certificate, including any earlier ones a rotated key vouches for. */
    @Suppress("DEPRECATION")
    private fun signers(info: PackageInfo): Set<String> {
        val certs = if (Build.VERSION.SDK_INT >= 28) {
            info.signingInfo?.let { if (it.hasMultipleSigners()) it.apkContentsSigners else it.signingCertificateHistory }
        } else {
            info.signatures
        }
        val sha = MessageDigest.getInstance("SHA-256")
        return certs.orEmpty().map { c -> sha.digest(c.toByteArray()).joinToString("") { "%02x".format(it) } }.toSet()
    }

    /**
     * Verifies [file] and hands it to the system installer. The verdict arrives at [InstallResultReceiver]; on
     * success the app is replaced and restarted, and [UpdatedReceiver] says so if nobody was watching.
     */
    fun install(context: Context, file: File, versionName: String) {
        verify(context, file)
        UpdatedReceiver.markBackground(context, if (isForeground()) null else versionName)
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = installer.createSession(params)
        installer.openSession(id).use { session ->
            session.openWrite("update.apk", 0, file.length()).use { out ->
                file.inputStream().use { it.copyTo(out) }
                session.fsync(out)
            }
            // Mutable: the installer adds the status extras to this intent.
            val pending = PendingIntent.getBroadcast(
                context, id,
                Intent(context, InstallResultReceiver::class.java)
                    .setPackage(context.packageName)
                    .putExtra(InstallResultReceiver.EXTRA_VERSION, versionName),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
            )
            session.commit(pending.intentSender)
        }
    }

    private val holds = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    /** Called by work that an install would cut short even with no screen up, for as long as it runs. */
    fun hold(who: String, on: Boolean) {
        if (on) holds.add(who) else holds.remove(who)
    }

    /**
     * Installing replaces the running process, so it would close the app under whoever is using it. Background updates
     * wait while this is true; tapping Install doesn't.
     */
    fun inUse(): Boolean = isForeground() || holds.isNotEmpty()

    /** Whether this process has a screen up - decides between opening a confirm dialog and posting a notification. */
    fun isForeground(): Boolean {
        val info = ActivityManager.RunningAppProcessInfo()
        ActivityManager.getMyMemoryState(info)
        return info.importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
    }
}
