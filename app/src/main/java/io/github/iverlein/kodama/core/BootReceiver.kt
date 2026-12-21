package io.github.iverlein.kodama.core

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Starts the bridge after a reboot or an update of Kodama itself. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (AccountStore.load(context).isNotEmpty()) BridgeService.sync(context)
    }
}
