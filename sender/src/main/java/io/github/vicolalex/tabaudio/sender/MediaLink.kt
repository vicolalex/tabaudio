package io.github.vicolalex.tabaudio.sender

import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import android.util.Base64
import android.util.Log
import android.view.KeyEvent
import org.json.JSONObject
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.io.Writer
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.Executors
import kotlin.concurrent.thread

/**
 * Gol: existenta lui ne da dreptul sa citim sesiunile media (Spotify, YouTube Music…).
 * Accesul e dat automat prin adb: `cmd notification allow_listener …` (vezi AdbCapture).
 */
class NotifListener : NotificationListenerService()

/**
 * Canalul de control tableta <-> telefon (port 48101, linii JSON):
 *  - telefon -> tableta: {"cmd":"play|pause|next|prev"} (butoanele din Tesla)
 *  - tableta -> telefon: {"t":"np", title, artist, album, dur, pos, playing, art?}
 */
class MediaLink(private val ctx: Context, private val handler: Handler) {

    companion object {
        const val CTRL_PORT = 48101
        @Volatile var lastCmd = "-"
        @Volatile var nowPlaying = "-"
        @Volatile var listenerOk = false
        @Volatile var ctrlConnected = false
        @Volatile var sessionsInfo = "-"
        @Volatile var cmdPath = "-"
        val component get() = "io.github.vicolalex.tabaudio.sender/io.github.vicolalex.tabaudio.sender.NotifListener"
        @Volatile var instance: MediaLink? = null

        /** Trimite o linie JSON telefonului (ex. raspunsul la o notificare). */
        fun sendLine(line: String): Boolean {
            val m = instance ?: return false
            if (m.out == null) return false
            m.io.execute { m.write(line) }
            return true
        }
    }

    private val msm = ctx.getSystemService(MediaSessionManager::class.java)
    private val comp = ComponentName(ctx, NotifListener::class.java)
    private var controller: MediaController? = null
    private val io = Executors.newSingleThreadExecutor()
    @Volatile private var out: Writer? = null
    @Volatile private var sock: Socket? = null
    @Volatile private var stopped = false
    private var lastArtKey: String? = null

    // ---------------- sesiunile media de pe tableta ----------------

    private val cb = object : MediaController.Callback() {
        override fun onMetadataChanged(metadata: MediaMetadata?) = send(false)
        override fun onPlaybackStateChanged(state: PlaybackState?) { pick() }
        override fun onSessionDestroyed() { pick() }
    }

    private val sessionsListener = MediaSessionManager.OnActiveSessionsChangedListener { pick() }

    // Reincercam accesul pana merge, apoi re-verificam sesiunile la 5 s (nu toate aplicatiile
    // anunta corect schimbarile de sesiune).
    private val retry = object : Runnable {
        override fun run() {
            if (stopped) return
            if (!listenerOk) tryListen() else pick()
            handler.postDelayed(this, if (listenerOk) 5_000 else 10_000)
        }
    }

    fun start() {
        instance = this
        stopped = false
        handler.post(retry)
        thread(name = "tx-ctrl") { ctrlLoop() }
    }

    fun stop() {
        if (instance === this) instance = null
        stopped = true
        handler.removeCallbacks(retry)
        try { msm.removeOnActiveSessionsChangedListener(sessionsListener) } catch (_: Exception) {}
        controller?.unregisterCallback(cb)
        controller = null
        try { sock?.close() } catch (_: Exception) {}
        io.shutdownNow()
    }

    private fun tryListen() {
        try {
            msm.addOnActiveSessionsChangedListener(sessionsListener, comp, handler)
            listenerOk = true
            pick()
        } catch (e: SecurityException) {
            listenerOk = false   // accesul la notificari inca nu e dat
        }
    }

    /** Alegem sesiunea care canta acum (sau prima activa). */
    private fun pick() {
        if (!listenerOk) return
        val all: List<MediaController> = try {
            msm.getActiveSessions(comp) ?: emptyList()
        } catch (e: SecurityException) {
            sessionsInfo = "SecurityException: ${e.message}"
            emptyList()
        }
        val list = all.filter { it.packageName != ctx.packageName }
        sessionsInfo = if (all.isEmpty()) "no active session" else all.joinToString("; ") { c ->
            val st = when (c.playbackState?.state) {
                PlaybackState.STATE_PLAYING -> "play"; PlaybackState.STATE_PAUSED -> "paused"
                null -> "?"; else -> c.playbackState?.state.toString()
            }
            val t = c.metadata?.getString(MediaMetadata.METADATA_KEY_TITLE) ?: "no title"
            "${c.packageName.substringAfterLast('.')}: $st, $t"
        }
        val best = list.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING } ?: list.firstOrNull()
        if (best?.sessionToken != controller?.sessionToken) {
            controller?.unregisterCallback(cb)
            controller = best
            best?.registerCallback(cb, handler)
            lastArtKey = null
        }
        send(false)
    }

    // ---------------- comenzi primite de la telefon ----------------

    private fun command(cmd: String) {
        lastCmd = cmd.uppercase()
        handler.post {
            val tc = controller?.transportControls
            cmdPath = if (tc != null) "session ${controller?.packageName}" else "media keys"
            if (tc != null) {
                when (cmd) {
                    "play" -> tc.play()
                    "pause" -> tc.pause()
                    "next" -> tc.skipToNext()
                    "prev" -> tc.skipToPrevious()
                }
            } else {
                // fara acces la sesiuni: taste media catre aplicatia care canta
                val code = when (cmd) {
                    "play" -> KeyEvent.KEYCODE_MEDIA_PLAY
                    "pause" -> KeyEvent.KEYCODE_MEDIA_PAUSE
                    "next" -> KeyEvent.KEYCODE_MEDIA_NEXT
                    "prev" -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
                    else -> return@post
                }
                val am = ctx.getSystemService(AudioManager::class.java)
                am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
                am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
            }
        }
    }

    // ---------------- metadate catre telefon ----------------

    private fun encodeArt(b: Bitmap): String {
        val max = 320
        val scale = minOf(1f, max.toFloat() / maxOf(b.width, b.height))
        val s = if (scale < 1f) Bitmap.createScaledBitmap(b, (b.width * scale).toInt(), (b.height * scale).toInt(), true) else b
        val bos = ByteArrayOutputStream()
        s.compress(Bitmap.CompressFormat.JPEG, 85, bos)
        return Base64.encodeToString(bos.toByteArray(), Base64.NO_WRAP)
    }

    /** Construieste mesajul (pe thread-ul principal) si il trimite (pe thread-ul io). */
    private fun send(forceArt: Boolean) {
        val c = controller
        val md = c?.metadata
        val st = c?.playbackState
        val title = md?.getString(MediaMetadata.METADATA_KEY_TITLE) ?: ""
        val artist = md?.getString(MediaMetadata.METADATA_KEY_ARTIST)
            ?: md?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST) ?: ""
        val album = md?.getString(MediaMetadata.METADATA_KEY_ALBUM) ?: ""
        val dur = md?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L
        val playing = st?.state == PlaybackState.STATE_PLAYING
        var pos = st?.position ?: -1L
        if (st != null && playing && st.lastPositionUpdateTime > 0) {
            pos += ((SystemClock.elapsedRealtime() - st.lastPositionUpdateTime) * st.playbackSpeed).toLong()
        }
        nowPlaying = if (title.isEmpty()) "-" else "$artist – $title"

        val j = JSONObject()
            .put("t", "np").put("title", title).put("artist", artist).put("album", album)
            .put("dur", dur).put("pos", pos).put("playing", playing)
            .put("known", c != null)

        val art = md?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
            ?: md?.getBitmap(MediaMetadata.METADATA_KEY_ART)
        val artKey = if (art == null) "none|$title" else "$artist|$album|$title|${art.width}x${art.height}"
        val includeArt = forceArt || artKey != lastArtKey
        if (includeArt) lastArtKey = artKey

        io.execute {
            try {
                if (includeArt) j.put("art", art?.let { encodeArt(it) } ?: "")
                write(j.toString())
            } catch (e: Exception) {
                Log.w(SenderService.TAG, "np", e)
            }
        }
    }

    private fun write(line: String) {
        val w = out ?: return
        try {
            synchronized(this) { w.write(line); w.write("\n"); w.flush() }
        } catch (_: Exception) {
            try { sock?.close() } catch (_: Exception) {}
        }
    }

    // ---------------- conexiunea de control ----------------

    private fun ctrlLoop() {
        while (!stopped) {
            val s = Socket()
            try {
                s.tcpNoDelay = true
                s.connect(InetSocketAddress(Cfg.GO_IP, CTRL_PORT), 2000)
                s.soTimeout = 5000
                Auth.client(s, Cfg.pass(ctx))
                s.soTimeout = 0
                sock = s
                out = OutputStreamWriter(s.getOutputStream(), Charsets.UTF_8)
                ctrlConnected = true
                handler.post { send(true) }        // starea curenta, cu coperta
                PhoneBook.request()
                val r = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.UTF_8))
                while (!stopped) {
                    val line = r.readLine() ?: break
                    try {
                        val j = JSONObject(line)
                        val cmd = j.optString("cmd")
                        if (cmd.isNotEmpty()) command(cmd)
                        else when (j.optString("t")) {
                            "notif" -> handler.post { PhoneNotifs.show(ctx, j) }
                            "notif_rm" -> handler.post { PhoneNotifs.remove(ctx, j.optString("key")) }
                            "call" -> handler.post { PhoneCall.show(ctx, j) }
                            "call_end" -> handler.post { PhoneCall.end(ctx, j.optString("key")) }
                            "calllog", "contacts", "dial_ok" -> PhoneBook.handle(j)
                            "reply_ok" -> handler.post {
                                PhoneNotifs.status(
                                    ctx, j.optString("key"),
                                    if (j.optBoolean("ok")) "✓ Reply sent" else "✗ Reply could not be sent"
                                )
                            }
                        }
                    } catch (_: Exception) {}
                }
            } catch (_: Exception) {
            } finally {
                ctrlConnected = false
                out = null
                sock = null
                try { s.close() } catch (_: Exception) {}
            }
            if (!stopped) Thread.sleep(2000)
        }
    }
}
