package io.github.vicolalex.tabaudio.receiver

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.session.MediaSession

object Cfg {
    const val DEFAULT_NAME = "DIRECT-TA-TabAudio"
    const val DEFAULT_PASS = "schimba-parola-123"
    const val PORT = 48100        // audio
    const val CTRL_PORT = 48101   // comenzi + metadate
    const val UDP_PORT = 48102    // sunetul (pachete de 5 ms)

    private fun p(c: Context) = c.getSharedPreferences("cfg", Context.MODE_PRIVATE)
    fun name(c: Context) = p(c).getString("name", DEFAULT_NAME)!!
    /** La prima pornire (sau dacă e încă parola implicită, publică) generăm una aleatorie. */
    fun pass(c: Context): String {
        val cur = p(c).getString("pass", null)
        if (cur != null && cur != DEFAULT_PASS && cur.length >= 8) return cur
        val n = Auth.randomPass()
        p(c).edit().putString("pass", n).apply()
        return n
    }
    fun teslaMac(c: Context) = p(c).getString("mac", null)
    fun teslaName(c: Context) = p(c).getString("carname", null)
    fun save(c: Context, name: String, pass: String) {
        p(c).edit().putString("name", name).putString("pass", pass).apply()
    }
    /** Banda grupului Wi-Fi Direct: 0 = automat, 1 = 2,4 GHz, 2 = 5 GHz */
    fun band(c: Context) = p(c).getInt("band", 0)
    fun saveBand(c: Context, b: Int) { p(c).edit().putInt("band", b).apply() }
    /** Cat sunet (ms) strangem inainte de redare: mai mult = mai stabil, dar mai intarziat */
    fun jitterMs(c: Context) = p(c).getInt("jitter", 200)
    fun saveJitterMs(c: Context, ms: Int) { p(c).edit().putInt("jitter", ms).apply() }

    /** Pachetele ale caror notificari sunt trimise pe tableta. */
    fun notifApps(c: Context): Set<String> = p(c).getStringSet("notifapps", emptySet()) ?: emptySet()
    fun saveNotifApps(c: Context, apps: Set<String>) { p(c).edit().putStringSet("notifapps", apps).apply() }

    fun saveCar(c: Context, mac: String?, name: String?) {
        p(c).edit().putString("mac", mac).putString("carname", name).apply()
    }
}

object Notif {
    private const val CH = "tabaudio"
    private const val CH_STANDBY = "tabaudio_standby"

    fun build(c: Context, text: String, token: MediaSession.Token?, standby: Boolean = false): Notification {
        val nm = c.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CH) == null) {
            nm.createNotificationChannel(NotificationChannel(CH, "TabAudio", NotificationManager.IMPORTANCE_LOW))
        }
        // in asteptare: notificare minima (fara iconita in bara de stare)
        if (nm.getNotificationChannel(CH_STANDBY) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CH_STANDBY, "TabAudio – în așteptare", NotificationManager.IMPORTANCE_MIN)
            )
        }
        fun svc(action: String, req: Int) = PendingIntent.getService(
            c, req, Intent(c, ReceiverService::class.java).setAction(action), PendingIntent.FLAG_IMMUTABLE
        )
        val b = Notification.Builder(c, if (standby) CH_STANDBY else CH)
            .setSmallIcon(android.R.drawable.ic_lock_silent_mode_off)
            .setContentTitle("TabAudio Rx")
            .setContentText(text)
            .setOngoing(true)
            .setContentIntent(
                PendingIntent.getActivity(c, 0, Intent(c, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
            )
            .addAction(Notification.Action.Builder(null, "Reia sunetul", svc(ReceiverService.ACTION_RESUME, 1)).build())
            .addAction(Notification.Action.Builder(null, "Oprește", svc(ReceiverService.ACTION_STOP, 2)).build())
        // Cu sesiunea media atasata, telefonul arata controale media (play/next) – bun pentru test.
        if (token != null) b.setStyle(Notification.MediaStyle().setMediaSession(token))
        return b.build()
    }

    fun update(c: Context, text: String, token: MediaSession.Token?, standby: Boolean = false) {
        c.getSystemService(NotificationManager::class.java).notify(1, build(c, text, token, standby))
    }
}
