package io.github.vicolalex.tabaudio.sender

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent

object Cfg {
    // Numele grupului Wi-Fi Direct TREBUIE sa inceapa cu "DIRECT-" + 2 caractere alfanumerice.
    const val DEFAULT_NAME = "DIRECT-TA-TabAudio"
    const val DEFAULT_PASS = "schimba-parola-123"
    const val PORT = 48100       // sesiune (TCP: antet + heartbeat)
    const val UDP_PORT = 48102   // sunetul (UDP)
    const val OPUS_BITRATE = 160_000
    const val GO_IP = "192.168.49.1"   // IP-ul fix al telefonului (group owner) in Wi-Fi Direct

    // Protocol: "TAB1" + int sampleRate + short channels + short bits, apoi PCM 16-bit LE interleaved
    const val RATE = 48000
    const val CHANNELS = 2
    const val CHUNK = RATE * CHANNELS * 2 / 50   // 20 ms

    private fun p(c: Context) = c.getSharedPreferences("cfg", Context.MODE_PRIVATE)
    fun name(c: Context) = p(c).getString("name", DEFAULT_NAME)!!
    /** Parola o generează telefonul (Rx); pe tabletă e goală până o scrii (vechea parolă implicită nu mai e acceptată). */
    fun pass(c: Context): String = p(c).getString("pass", "")!!.let { if (it == DEFAULT_PASS) "" else it }
    fun autostart(c: Context) = p(c).getBoolean("auto", false)
    /** true = captura prin adb local (scrcpy-server, tot sunetul); false = MediaProjection */
    fun adbMode(c: Context) = p(c).getBoolean("adb", true)
    /** Compresie Opus (~0,2 Mbit/s cu redundanta, fata de 1,5 Mbit/s PCM) */
    fun opus(c: Context) = p(c).getBoolean("opus", true)
    fun setOpus(c: Context, v: Boolean) { p(c).edit().putBoolean("opus", v).apply() }
    /** La pornire: Spotify dă play la ultima melodie și deschide ecranul melodiei (coperta) */
    /** Ce pornim când Spotify nu are nimic în coadă (link open.spotify.com sau URI spotify:...) */
    fun spotifyFallback(c: Context) = p(c).getString("spotify_fallback", "spotify:collection:tracks")!!
    fun setSpotifyFallback(c: Context, v: String) { p(c).edit().putString("spotify_fallback", v.trim()).apply() }
    /** Cât stă pe ecran pop-up-ul unei notificări de pe telefon (secunde) */
    fun notifSecs(c: Context) = p(c).getInt("notif_secs", 10)
    fun setNotifSecs(c: Context, v: Int) { p(c).edit().putInt("notif_secs", v).apply() }
    fun spotifyAuto(c: Context) = p(c).getBoolean("spotify_auto", true)
    fun setSpotifyAuto(c: Context, v: Boolean) { p(c).edit().putBoolean("spotify_auto", v).apply() }
    fun save(c: Context, name: String, pass: String, auto: Boolean, adb: Boolean) {
        p(c).edit().putString("name", name).putString("pass", pass)
            .putBoolean("auto", auto).putBoolean("adb", adb).apply()
    }
}

object Notif {
    private const val CH = "tabaudio"

    fun build(c: Context, text: String): Notification {
        val nm = c.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CH) == null) {
            nm.createNotificationChannel(NotificationChannel(CH, "TabAudio", NotificationManager.IMPORTANCE_LOW))
        }
        val open = PendingIntent.getActivity(
            c, 0, Intent(c, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val stop = PendingIntent.getService(
            c, 1, Intent(c, SenderService::class.java).setAction(SenderService.ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(c, CH)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle("TabAudio Tx")
            .setContentText(text)
            .setOngoing(true)
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "Stop", stop).build())
            .build()
    }

    fun update(c: Context, text: String) {
        c.getSystemService(NotificationManager::class.java).notify(1, build(c, text))
    }
}
