package io.github.vicolalex.tabaudio.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

/** La boot / dupa update: daca e aleasa o masina, pornim serviciul in "standby". */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        if (Cfg.teslaMac(c) == null || ReceiverService.running) return
        try {
            c.startForegroundService(Intent(c, ReceiverService::class.java))
        } catch (e: Exception) {
            Log.w(ReceiverService.TAG, "cannot start at boot", e)
        }
    }
}
