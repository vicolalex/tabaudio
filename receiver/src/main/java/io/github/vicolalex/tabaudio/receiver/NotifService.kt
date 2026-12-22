package io.github.vicolalex.tabaudio.receiver

import android.app.Notification
import android.app.RemoteInput
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Base64
import android.util.Log
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

/**
 * Citeste notificarile aplicatiilor alese (WhatsApp, SMS…) si le trimite tabletei pe canalul
 * de control. Pastreaza actiunea "Reply" a fiecarei notificari, ca raspunsul scris pe tableta
 * sa poata fi trimis inapoi prin aplicatia de pe telefon.
 */
class NotifService : NotificationListenerService() {

    companion object {
        @Volatile var instance: NotifService? = null
        @Volatile var lastInfo = "-"
    }

    private val replies = ConcurrentHashMap<String, Notification.Action>()
    private val lastSent = ConcurrentHashMap<String, String>()

    override fun onListenerConnected() { instance = this }
    override fun onListenerDisconnected() { if (instance === this) instance = null }
    override fun onDestroy() { if (instance === this) instance = null; super.onDestroy() }

    // ---------------- apeluri: notificarea aplicației Telefon ----------------

    private class CallInfo(val answer: android.app.PendingIntent?, val decline: android.app.PendingIntent?,
                           val hangup: android.app.PendingIntent?)
    private val calls = ConcurrentHashMap<String, CallInfo>()

    private fun isCall(n: Notification) =
        n.category == Notification.CATEGORY_CALL || n.extras.containsKey(Notification.EXTRA_CALL_TYPE)

    private fun actionBy(n: Notification, vararg words: String): android.app.PendingIntent? =
        n.actions?.firstOrNull { a -> val t = a.title?.toString()?.lowercase() ?: ""; words.any { t.contains(it) } }?.actionIntent

    private fun handleCall(sbn: StatusBarNotification) {
        val n = sbn.notification
        val ex = n.extras
        val answer = ex.getParcelable(Notification.EXTRA_ANSWER_INTENT, android.app.PendingIntent::class.java)
            ?: actionBy(n, "answer", "răspunde", "raspunde", "accept")
        val decline = ex.getParcelable(Notification.EXTRA_DECLINE_INTENT, android.app.PendingIntent::class.java)
            ?: actionBy(n, "decline", "respinge", "refuz", "reject")
        val hangup = ex.getParcelable(Notification.EXTRA_HANG_UP_INTENT, android.app.PendingIntent::class.java)
            ?: actionBy(n, "hang up", "închide", "inchide", "end call", "încheie")
        val type = ex.getInt(Notification.EXTRA_CALL_TYPE, 0)
        val ringing = type == 1 || (type == 0 && answer != null)
        calls[sbn.key] = CallInfo(answer, decline, hangup)

        val person = ex.getParcelable(Notification.EXTRA_CALL_PERSON, android.app.Person::class.java)
        val name = person?.name?.toString() ?: ex.getCharSequence(Notification.EXTRA_TITLE)?.toString() ?: "Call"
        val text = ex.getCharSequence(Notification.EXTRA_TEXT)?.toString() ?: ""
        val state = if (ringing) "ringing" else "ongoing"
        val sig = "call|$state|$name|$text"
        if (lastSent[sbn.key] == sig) return
        lastSent[sbn.key] = sig
        val avatar = try { (person?.icon ?: n.getLargeIcon())?.loadDrawable(this) } catch (_: Exception) { null }
        thread {
            val j = JSONObject().put("t", "call").put("key", sbn.key).put("state", state)
                .put("name", name).put("text", text)
            avatar?.let { j.put("avatar", encode(it, 128, Bitmap.CompressFormat.JPEG)) }
            ReceiverService.sendJson(j.toString())
            lastInfo = "call ${if (ringing) "incoming" else "in progress"}: $name"
        }
    }

    /** Comanda de la tabletă: answer / decline / hangup. */
    fun callCmd(key: String, cmd: String): Boolean {
        val c = calls[key] ?: calls.values.lastOrNull()
        val pi = when (cmd) { "answer" -> c?.answer; "decline" -> c?.decline ?: c?.hangup; else -> c?.hangup ?: c?.decline }
        if (pi != null) try {
            val opts = android.app.ActivityOptions.makeBasic()
                .setPendingIntentBackgroundActivityStartMode(android.app.ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
            pi.send(this, 0, null, null, null, null, opts.toBundle())
            return true
        } catch (e: Exception) { Log.w(ReceiverService.TAG, "call pi", e) }
        // rezervă: TelecomManager (permisiunea „Răspunde la apeluri”)
        return try {
            val tm = getSystemService(android.telecom.TelecomManager::class.java)
            @Suppress("DEPRECATION")
            if (cmd == "answer") { tm.acceptRingingCall(); true } else tm.endCall()
        } catch (e: Exception) { Log.w(ReceiverService.TAG, "telecom", e); false }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (!ReceiverService.ctrlConnected) return
        if (isCall(sbn.notification)) { handleCall(sbn); return }
        if (sbn.packageName !in Cfg.notifApps(this)) return
        val n = sbn.notification
        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return   // "3 mesaje noi"
        if (sbn.isOngoing) return

        val ex = n.extras
        val conv = ex.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString()
        val who = ex.getCharSequence(Notification.EXTRA_TITLE)?.toString() ?: ""
        val title = if (!conv.isNullOrBlank() && conv != who) "$conv – $who" else who
        val text = (ex.getCharSequence(Notification.EXTRA_TEXT)
            ?: ex.getCharSequence(Notification.EXTRA_BIG_TEXT))?.toString() ?: ""
        if (title.isBlank() && text.isBlank()) return

        // aceeasi notificare actualizata fara text nou -> nu o mai trimitem
        val sig = "$title|$text"
        if (lastSent[sbn.key] == sig) return
        lastSent[sbn.key] = sig

        val action = n.actions?.firstOrNull { a -> a.remoteInputs?.any { it.allowFreeFormInput } == true }
        if (action != null) replies[sbn.key] = action else replies.remove(sbn.key)

        val label = try {
            packageManager.getApplicationLabel(packageManager.getApplicationInfo(sbn.packageName, 0)).toString()
        } catch (_: Exception) { sbn.packageName }

        val appIcon = try { packageManager.getApplicationIcon(sbn.packageName) } catch (_: Exception) { null }
        val avatar = try { n.getLargeIcon()?.loadDrawable(this) } catch (_: Exception) { null }

        thread {
            val j = JSONObject()
                .put("t", "notif").put("key", sbn.key).put("pkg", sbn.packageName)
                .put("app", label).put("title", title).put("text", text)
                .put("reply", action != null).put("when", sbn.postTime)
            appIcon?.let { j.put("icon", encode(it, 96, Bitmap.CompressFormat.PNG)) }
            avatar?.let { j.put("avatar", encode(it, 128, Bitmap.CompressFormat.JPEG)) }
            val ok = ReceiverService.sendJson(j.toString())
            lastInfo = "$label: ${if (ok) "sent" else "not sent"}"
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        if (calls.remove(sbn.key) != null) {
            lastSent.remove(sbn.key)
            thread {
                ReceiverService.sendJson(JSONObject().put("t", "call_end").put("key", sbn.key).toString())
                // istoricul s-a schimbat: îl retrimitem tabletei după ce aplicația Telefon îl salvează
                Thread.sleep(2500)
                ReceiverService.sendJson(PhoneData.callLog(this))
            }
            return
        }
        if (sbn.packageName !in Cfg.notifApps(this)) return
        replies.remove(sbn.key)
        lastSent.remove(sbn.key)
        thread { ReceiverService.sendJson(JSONObject().put("t", "notif_rm").put("key", sbn.key).toString()) }
    }

    /** Raspunsul primit de la tableta, trimis prin actiunea "Reply" a notificarii. */
    fun reply(key: String, text: String): Boolean {
        val a = replies[key] ?: return false
        return try {
            val inputs = a.remoteInputs ?: return false
            val results = Bundle()
            for (ri in inputs) if (ri.allowFreeFormInput) results.putCharSequence(ri.resultKey, text)
            val intent = Intent()
            RemoteInput.addResultsToIntent(inputs, intent, results)
            a.actionIntent.send(this, 0, intent)
            lastInfo = "reply sent"
            true
        } catch (e: Exception) {
            Log.w(ReceiverService.TAG, "reply", e)
            lastInfo = "reply failed: ${e.message}"
            false
        }
    }

    private fun encode(d: Drawable, size: Int, fmt: Bitmap.CompressFormat): String {
        val bmp = if (d is BitmapDrawable && d.bitmap != null) {
            Bitmap.createScaledBitmap(d.bitmap, size, size, true)
        } else {
            Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888).also {
                val c = Canvas(it); d.setBounds(0, 0, size, size); d.draw(c)
            }
        }
        val bos = ByteArrayOutputStream()
        bmp.compress(fmt, 85, bos)
        return Base64.encodeToString(bos.toByteArray(), Base64.NO_WRAP)
    }
}
