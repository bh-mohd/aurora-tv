package app.aurora.launcher

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Brings the To TV receiver back after a restart or an Aurora update. */
class StartReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) = ReceiverService.start(c)
}
