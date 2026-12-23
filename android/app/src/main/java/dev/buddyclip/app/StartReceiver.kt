package dev.buddyclip.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Starts syncing again after the phone restarts or the app is updated, without opening it. */
class StartReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            BuddyClipSyncService.start(context)
        }
    }
}
