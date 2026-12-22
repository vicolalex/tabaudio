package io.github.vicolalex.tabaudio.sender

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.Icon
import android.util.Base64
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

/**
 * Notificarile de pe telefon (WhatsApp, SMS…) afisate pe tableta ca pop-up, cu raspuns direct.
 * Raspunsul pleaca inapoi la telefon pe canalul de control; telefonul il trimite prin
 * actiunea "Reply" a notificarii originale.
 */
object PhoneNotifs {

    private const val CH = "telefon"
    const val KEY_TEXT = "reply_text"
    const val EXTRA_KEY = "key"

    private val data = ConcurrentHashMap<String, JSONObject>()
    private val iconCache = ConcurrentHashMap<String, Bitmap>()

    private fun id(key: String) = 10_000 + (key.hashCode() and 0x3fffffff)

    private fun decode(b64: String?): Bitmap? {
        if (b64.isNullOrEmpty()) return null
        return try {
            val b = Base64.decode(b64, Base64.DEFAULT)
            BitmapFactory.decodeByteArray(b, 0, b.size)
        } catch (_: Exception) { null }
    }

    private fun channel(c: Context) {
        val nm = c.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CH) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CH, "Notificări de pe telefon", NotificationManager.IMPORTANCE_HIGH).apply {
                    description = "Mesajele aplicațiilor alese pe telefon, cu răspuns direct"
                }
            )
        }
    }

    /** {"t":"notif", key, pkg, app, title, text, reply, icon?, avatar?} */
    fun show(c: Context, j: JSONObject, status: String? = null) {
        channel(c)
        val key = j.optString("key")
        data[key] = j
        val pkg = j.optString("pkg")
        decode(j.optString("icon"))?.let { iconCache[pkg] = it }
        val appIcon = iconCache[pkg]
        val avatar = decode(j.optString("avatar"))
        val nid = id(key)

        val text = if (status != null) "${j.optString("text")}\n$status" else j.optString("text")
        val b = Notification.Builder(c, CH)
            .setSmallIcon(appIcon?.let { Icon.createWithBitmap(it) } ?: Icon.createWithResource(c, android.R.drawable.sym_action_chat))
            .setContentTitle(j.optString("title"))
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setSubText(j.optString("app"))
            .setWhen(j.optLong("when", System.currentTimeMillis()))
            .setShowWhen(true)
            .setAutoCancel(true)
            .setCategory(Notification.CATEGORY_MESSAGE)
            .setOnlyAlertOnce(status != null)
        (avatar ?: appIcon)?.let { b.setLargeIcon(it) }

        // Pop-up-ul (heads-up) are vedere proprie: titlu + până la 5 rânduri de mesaj
        // (cel standard arată doar un rând). Restul notificării rămâne cea standard.
        val hun = android.widget.RemoteViews(c.packageName, R.layout.notif_hun).apply {
            setTextViewText(R.id.hun_title, j.optString("title"))
            setTextViewText(R.id.hun_text, text)
            val img = avatar ?: appIcon
            if (img != null) setImageViewBitmap(R.id.hun_avatar, img)
            else setViewVisibility(R.id.hun_avatar, android.view.View.GONE)
        }
        b.setCustomHeadsUpContentView(hun)

        if (j.optBoolean("reply")) {
            val pi = PendingIntent.getBroadcast(
                c, nid,
                Intent(c, ReplyReceiver::class.java).putExtra(EXTRA_KEY, key),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE   // RemoteInput cere MUTABLE
            )
            val input = RemoteInput.Builder(KEY_TEXT).setLabel("Răspunde…").build()
            b.addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(c, android.R.drawable.ic_menu_send), "Răspunde", pi
                ).addRemoteInput(input).setAllowGeneratedReplies(true).build()
            )
        }
        c.getSystemService(NotificationManager::class.java).notify(nid, b.build())
    }

    fun remove(c: Context, key: String) {
        data.remove(key)
        c.getSystemService(NotificationManager::class.java).cancel(id(key))
    }

    /** Actualizeaza notificarea cu starea raspunsului (si opreste "spinner-ul" din sistem). */
    fun status(c: Context, key: String, status: String) {
        val j = data[key] ?: return
        show(c, j, status)
    }
}

/** Apasarea pe "Trimite" in raspunsul din notificare. */
class ReplyReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val key = i.getStringExtra(PhoneNotifs.EXTRA_KEY) ?: return
        val text = RemoteInput.getResultsFromIntent(i)?.getCharSequence(PhoneNotifs.KEY_TEXT)?.toString()
        if (text.isNullOrBlank()) return
        val sent = MediaLink.sendLine(JSONObject().put("t", "reply").put("key", key).put("text", text).toString())
        PhoneNotifs.status(c, key, if (sent) "➜ Tu: $text (se trimite…)" else "✗ Telefonul nu e conectat")
    }
}
