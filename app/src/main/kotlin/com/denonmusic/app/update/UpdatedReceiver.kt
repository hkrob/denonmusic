package com.denonmusic.app.update

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Runs in the new version once an update has replaced this app. An update installed in the background closes the app
 * without a word, so this is where the user hears about it - but only for those: one they started themselves needs no
 * notification. Plain SharedPreferences, since the flag is written just before the process is killed.
 */
class UpdatedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val version = prefs.getString(KEY, null) ?: return
        prefs.edit().remove(KEY).apply()
        UpdateNotifier.updated(context, version)
    }

    companion object {
        private const val PREFS = "self_update"
        private const val KEY = "background_install"

        fun markBackground(context: Context, version: String?) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().apply {
                if (version == null) remove(KEY) else putString(KEY, version)
            }.commit()
        }
    }
}
