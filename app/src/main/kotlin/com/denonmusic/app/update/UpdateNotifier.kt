package com.denonmusic.app.update

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat

/** The self-updater's notifications, on a low-importance channel of their own. */
object UpdateNotifier {
    private const val CHANNEL = "app_updates"
    private const val ID = 7101

    private fun ready(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= 26) {
            context.getSystemService(NotificationManager::class.java)
                .createNotificationChannel(NotificationChannel(CHANNEL, "App updates", NotificationManager.IMPORTANCE_LOW))
        }
        return Build.VERSION.SDK_INT < 33 ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    }

    private fun appName(context: Context) = context.applicationInfo.loadLabel(context.packageManager).toString()

    @android.annotation.SuppressLint("MissingPermission")
    private fun post(context: Context, title: String, text: String, tap: PendingIntent?) {
        if (!ready(context)) return
        val n = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(title)
            .setContentText(text)
            .setAutoCancel(true)
            .apply { tap?.let { setContentIntent(it) } }
            .build()
        runCatching { NotificationManagerCompat.from(context).notify(ID, n) }
    }

    private fun openApp(context: Context): PendingIntent? =
        context.packageManager.getLaunchIntentForPackage(context.packageName)?.let {
            PendingIntent.getActivity(context, ID + 2, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }

    /** The system's own install dialog, reached from a notification when the app isn't on screen to show it. */
    fun confirmInstall(context: Context, confirm: Intent, version: String?) {
        val go = PendingIntent.getActivity(context, ID + 1, confirm, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        post(context, "${appName(context)} ${version ?: "update"} is ready", "Tap to install", go)
    }

    fun updated(context: Context, version: String) =
        post(context, "${appName(context)} updated to $version", "Installed in the background.", openApp(context))

    fun failed(context: Context, version: String?, reason: String) =
        post(context, "${appName(context)} ${version ?: "update"} didn't install", reason, openApp(context))

    fun cancel(context: Context) {
        runCatching { NotificationManagerCompat.from(context).cancel(ID) }
    }
}
