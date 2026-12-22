package io.github.vicolalex.tabaudio.sender

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.graphics.drawable.Icon
import android.os.Handler
import android.os.Looper
import android.util.Base64
import org.json.JSONObject

/**
 * Apelul de pe telefon afișat pe tabletă: cine sună + Răspunde / Respinge (în timpul
 * apelului: Închide). Butoanele trimit comanda telefonului, care apasă butoanele
 * notificării aplicației Telefon.
 */
object PhoneCall {
    private const val CH = "apel"
    private const val NID = 9_001
    const val EXTRA_CMD = "cmd"
    const val EXTRA_KEY = "key"
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var current: JSONObject? = null

    private fun channel(c: Context) {
        val nm = c.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CH) == null) {
            nm.createNotificationChannel(NotificationChannel(CH, "Apeluri de pe telefon", NotificationManager.IMPORTANCE_HIGH).apply {
                // fără sunet: sunetul tabletei ajunge în mașină, iar mașina sună oricum
                setSound(null, null)
                enableVibration(false)
            })
        }
    }

    private fun action(c: Context, key: String, cmd: String, label: String, req: Int): Notification.Action {
        val pi = PendingIntent.getBroadcast(
            c, req, Intent(c, CallActionReceiver::class.java).putExtra(EXTRA_CMD, cmd).putExtra(EXTRA_KEY, key),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Action.Builder(null as Icon?, label, pi).build()
    }

    /** {"t":"call", key, state: ringing|ongoing, name, text, avatar?} */
    fun show(c: Context, j: JSONObject, realert: Boolean = true) {
        channel(c)
        current = j
        val key = j.optString("key")
        val ringing = j.optString("state") == "ringing"
        val name = j.optString("name")
        val text = j.optString("text").ifBlank { if (ringing) "Apel primit" else "Apel în curs" }
        val avatar = j.optString("avatar").takeIf { it.isNotEmpty() }?.let {
            try { Base64.decode(it, Base64.DEFAULT).let { b -> BitmapFactory.decodeByteArray(b, 0, b.size) } } catch (_: Exception) { null }
        }
        val b = Notification.Builder(c, CH)
            .setSmallIcon(Icon.createWithResource(c, android.R.drawable.sym_call_incoming))
            .setContentTitle(if (ringing) "📞 $name" else "Apel cu $name")
            .setContentText(text)
            .setCategory(Notification.CATEGORY_CALL)
            .setOngoing(true)
            .setOnlyAlertOnce(!realert)
        avatar?.let { b.setLargeIcon(it) }
        if (ringing) {
            b.addAction(action(c, key, "answer", "✅ Răspunde", 1))
            b.addAction(action(c, key, "decline", "❌ Respinge", 2))
        } else {
            b.addAction(action(c, key, "hangup", "❌ Închide", 3))
        }
        c.getSystemService(NotificationManager::class.java).notify(NID, b.build())
        // cât sună: reafișăm pop-up-ul la 8 s, ca să nu dispară înainte să apuci să răspunzi
        main.removeCallbacksAndMessages(null)
        if (ringing) main.postDelayed({ current?.let { cur -> if (cur.optString("key") == key && cur.optString("state") == "ringing") show(c, cur) } }, 8_000)
    }

    fun end(c: Context, key: String?) {
        if (key != null && current?.optString("key") != key) return
        current = null
        main.removeCallbacksAndMessages(null)
        c.getSystemService(NotificationManager::class.java).cancel(NID)
    }
}

class CallActionReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val cmd = i.getStringExtra(PhoneCall.EXTRA_CMD) ?: return
        val key = i.getStringExtra(PhoneCall.EXTRA_KEY) ?: ""
        MediaLink.sendLine(JSONObject().put("t", "call_cmd").put("key", key).put("cmd", cmd).toString())
        if (cmd != "answer") PhoneCall.end(c, key)
    }
}
