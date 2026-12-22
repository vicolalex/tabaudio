package io.github.vicolalex.tabaudio.sender

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Android 15 nu permite pornirea unui serviciu mediaProjection direct din BOOT_COMPLETED,
 * asa ca deschidem activitatea (permis doar cu SYSTEM_ALERT_WINDOW, dat prin adb appops),
 * iar ea cere captura si porneste serviciul.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        if (i.action != Intent.ACTION_BOOT_COMPLETED) return
        if (!Cfg.autostart(c) || SenderService.running) return
        if (Cfg.adbMode(c)) {
            // specialUse e permis din BOOT_COMPLETED pe Android 15; fara dialog
            c.startForegroundService(
                Intent(c, SenderService::class.java).putExtra(SenderService.EXTRA_FROM_BOOT, true)
            )
            return
        }
        c.startActivity(
            Intent(c, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra("auto", true)
        )
    }
}
