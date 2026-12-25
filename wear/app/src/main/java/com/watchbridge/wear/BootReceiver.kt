package com.watchbridge.wear

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Restarts the bridge after a reboot or an app update, if it was running before. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action in setOf(Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED) &&
            BridgeService.prefs(context).getBoolean(BridgeService.KEY_ENABLED, false) &&
            Permissions.granted(context)
        ) BridgeService.start(context)
    }
}
