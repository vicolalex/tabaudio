package io.github.vicolalex.tabaudio.sender

import android.content.Context
import dadb.AdbKeyPair
import dadb.AdbStream
import dadb.Dadb
import java.io.File
import kotlin.concurrent.thread
import kotlin.random.Random

/**
 * Captura TOT sunetul tabletei (inclusiv Spotify / YouTube Music, care blocheaza captura
 * pentru aplicatii obisnuite) pornind scrcpy-server ca utilizator "shell" prin adbd-ul local
 * (127.0.0.1:5555, la fel ca aplicatia Wifi Country). Fara dialogul MediaProjection.
 *
 * scrcpy-server ruleaza cu audio_source=output + audio_codec=raw + raw_stream=true, deci pe
 * socketul localabstract vine direct PCM 16-bit LE, 48 kHz, stereo. Il citim prin adbd.
 * Cat timp captureaza, tableta nu mai reda sunetul local (merge doar in masina).
 */
object AdbCapture {

    const val HOST = "127.0.0.1"
    const val PORT = 5555
    private const val REMOTE_JAR = "/data/local/tmp/tabaudio-scrcpy.jar"

    @Volatile var lastLog: String = ""

    private fun keyPair(ctx: Context): AdbKeyPair {
        val priv = File(ctx.filesDir, "adbkey")
        val pub = File(ctx.filesDir, "adbkey.pub")
        if (!priv.exists() || !pub.exists()) AdbKeyPair.generate(priv, pub)
        return AdbKeyPair.read(priv, pub)
    }

    // socketTimeout mare: prima data trebuie acceptat pe ecran dialogul de autorizare RSA
    /**
     * Durata pop-up-urilor (heads-up). Interfața sistemului o lungește după setarea de
     * accesibilitate „Timp pentru a acționa” (notificările cu buton Răspunde sunt „interactive”).
     * O punem și pentru userul aplicației (10) și pentru userul sistemului (0).
     */
    fun setPopupTime(ctx: Context, d: Dadb): String {
        val ms = Cfg.notifSecs(ctx) * 1000
        val users = setOf(0, android.os.Process.myUid() / 100000)
        for (u in users) {
            d.shell("settings --user $u put secure accessibility_interactive_ui_timeout_ms $ms")
            d.shell("settings --user $u put secure accessibility_non_interactive_ui_timeout_ms $ms")
        }
        return "${ms / 1000} s"
    }

    /** Activează serviciul de accesibilitate TxA11y (pentru apăsarea pe mini-playerul Spotify). */
    fun enableA11y(d: Dadb): String {
        val user = android.os.Process.myUid() / 100000
        val pkg = TxA11y.COMPONENT.substringBefore('/')
        // Android 13+: aplicațiile instalate din afara magazinului au „setări restricționate”
        d.shell("appops set --user $user $pkg ACCESS_RESTRICTED_SETTINGS allow")
        val cur = d.shell("settings --user $user get secure enabled_accessibility_services").output.trim()
        if (!cur.split(':').any { it == TxA11y.COMPONENT }) {
            val v = if (cur.isEmpty() || cur == "null") TxA11y.COMPONENT else "$cur:${TxA11y.COMPONENT}"
            d.shell("settings --user $user put secure enabled_accessibility_services '$v'")
        }
        d.shell("settings --user $user put secure accessibility_enabled 1")
        val now = d.shell("settings --user $user get secure enabled_accessibility_services").output.trim()
        val dump = d.shell("dumpsys accessibility | grep -i -E 'tabaudio|Bound services|Enabled services' | head -5").output
            .trim().replace('\n', ' ').take(200)
        return "user $user, setare: ${now.take(120)}; dumpsys: $dump"
    }

    /** Conexiune adb scurtă pentru alte operații (ex. SpotifyAuto). */
    fun <T> withAdb(ctx: Context, block: (Dadb) -> T): T? {
        val d = try { connect(keyPair(ctx)) } catch (_: Exception) { return null }
        return try { block(d) } catch (_: Exception) { null } finally { runCatching { d.close() } }
    }

    private fun connect(kp: AdbKeyPair): Dadb = Dadb.create(HOST, PORT, kp, 5_000, 60_000)

    private fun connectWithRetry(kp: AdbKeyPair, attempts: Int, stop: () -> Boolean, log: (String) -> Unit): Dadb? {
        for (i in 1..attempts) {
            if (stop()) return null
            var d: Dadb? = null
            try {
                d = connect(kp)
                if (d.shell("echo ok").output.trim() == "ok") return d
                throw IllegalStateException("răspuns neașteptat")
            } catch (e: Exception) {
                runCatching { d?.close() }
                log("adb $i/$attempts: ${e.javaClass.simpleName} ${e.message ?: ""}")
                Thread.sleep(3_000)
            }
        }
        return null
    }

    /** scrcpy trebuie sa ruleze ca "shell", nu ca root: daca adbd e root, il readucem la non-root. */
    private fun ensureNotRoot(d0: Dadb, kp: AdbKeyPair, stop: () -> Boolean, log: (String) -> Unit): Dadb? {
        val uid = d0.shell("id -u").output.trim()
        if (uid != "0") return d0
        log("adbd e root – îl trec pe non-root")
        try { d0.open("unroot:").use { runCatching { it.source.readUtf8() } } } catch (_: Exception) {}
        runCatching { d0.close() }
        Thread.sleep(4_000)
        return connectWithRetry(kp, 10, stop, log)
    }

    @Volatile var volumeInfo = "-"

    /**
     * Volumul media al tabletei la 100%. Screenmate e Android Automotive: acolo volumul e pe
     * "grupuri" (CarAudioService) si setStreamVolume / `cmd media_session volume` pot fi ignorate.
     * Asa ca simulam si apasari pe tasta de volum + (merge pe orice sistem).
     */
    fun setMaxVolume(ctx: Context, d: Dadb, log: (String) -> Unit) {
        val am = ctx.getSystemService(android.media.AudioManager::class.java)
        val max = am.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC)
        val before = am.getStreamVolume(android.media.AudioManager.STREAM_MUSIC)
        runCatching { d.shell("cmd media_session volume --stream 3 --set $max") }
        // 30 x VOLUME_UP intr-o singura comanda
        runCatching { d.shell("input keyevent " + List(30) { "24" }.joinToString(" ")) }
        val after = am.getStreamVolume(android.media.AudioManager.STREAM_MUSIC)
        volumeInfo = "$before → $after din $max"
        log("volum: $volumeInfo")
    }

    /** Conexiune adb separata doar pentru volum (folosita din nou la ~1 min dupa pornire). */
    fun bumpVolume(ctx: Context) {
        val kp = keyPair(ctx)
        val d = try { connect(kp) } catch (_: Exception) { return }
        try { setMaxVolume(ctx, d) { lastLog = it } } finally { runCatching { d.close() } }
    }

    private fun pushJar(ctx: Context, d: Dadb, log: (String) -> Unit) {
        val local = File(ctx.cacheDir, "scrcpy-server.jar")
        ctx.assets.open("scrcpy-server.jar").use { i -> local.outputStream().use { o -> i.copyTo(o) } }
        d.push(local, REMOTE_JAR, 420 /* 0644 */, System.currentTimeMillis())
        log("scrcpy-server ${BuildConfig.SCRCPY_VERSION} copiat")
    }

    /**
     * Ruleaza pana cand stop() devine true sau fluxul se termina. onPcm primeste PCM brut.
     * Intoarce false daca n-a putut porni deloc.
     */
    fun run(
        ctx: Context,
        attempts: Int,
        stop: () -> Boolean,
        log: (String) -> Unit,
        onPcm: (ByteArray, Int) -> Unit
    ): Boolean {
        val logger: (String) -> Unit = { lastLog = it; log(it) }
        val kp = keyPair(ctx)
        var d = connectWithRetry(kp, attempts, stop, logger) ?: run {
            logger("nu mă pot conecta la adbd pe $HOST:$PORT (persist.adb.tcp.port=5555?)")
            return false
        }
        var shell: AdbStream? = null
        try {
            d = ensureNotRoot(d, kp, stop, logger) ?: return false
            runCatching { d.shell("pkill -f tabaudio-scrcpy.jar") }
            // permisiunile de care are nevoie Wi-Fi Direct cand serviciul porneste la boot (in fundal)
            runCatching {
                val user = android.os.Process.myUid() / 100000
                for (perm in listOf(
                    "android.permission.ACCESS_FINE_LOCATION",
                    "android.permission.ACCESS_COARSE_LOCATION",
                    "android.permission.ACCESS_BACKGROUND_LOCATION",
                    "android.permission.NEARBY_WIFI_DEVICES",
                    "android.permission.POST_NOTIFICATIONS"
                )) d.shell("pm grant --user $user ${ctx.packageName} $perm")
                d.shell("appops set --user $user ${ctx.packageName} FINE_LOCATION allow")
                d.shell("appops set --user $user ${ctx.packageName} COARSE_LOCATION allow")
            }
            // acces la sesiunile media (titlu, coperta, comenzi) pentru userul aplicatiei (10 pe Screenmate)
            runCatching {
                val user = android.os.Process.myUid() / 100000
                val r = d.shell("cmd notification allow_listener ${MediaLink.component} $user")
                if (r.exitCode != 0) logger("allow_listener: ${r.output.trim()}")
            }
            if (Cfg.spotifyAuto(ctx)) runCatching { enableA11y(d) }
            runCatching { setPopupTime(ctx, d) }
            pushJar(ctx, d, logger)

            val scid = Random.nextInt(0x7fffffff)
            val name = "scrcpy_%08x".format(scid)
            val cmd = "CLASSPATH=$REMOTE_JAR app_process / com.genymobile.scrcpy.Server " +
                "${BuildConfig.SCRCPY_VERSION} scid=%08x log_level=info ".format(scid) +
                "video=false audio=true control=false audio_codec=raw audio_source=output " +
                "tunnel_forward=true raw_stream=true cleanup=false"
            val sh = d.open("shell:$cmd")
            shell = sh
            thread(name = "scrcpy-log", isDaemon = true) {
                try {
                    while (true) {
                        val line = sh.source.readUtf8Line() ?: break
                        if (line.isNotBlank()) logger("scrcpy: ${line.trim()}")
                    }
                } catch (_: Exception) {}
            }

            var audio: AdbStream? = null
            for (i in 1..40) {
                if (stop()) return true
                try { audio = d.open("localabstract:$name"); break } catch (_: Exception) { Thread.sleep(250) }
            }
            if (audio == null) {
                logger("scrcpy nu a deschis socketul audio")
                return false
            }
            logger("captură sistem pornită")
            SpotifyAuto.startOnce(ctx, stop)
            // Volumul se tine separat pe fiecare iesire: abia acum sunetul merge prin captura
            // (remote submix), deci abia acum are sens sa-l punem la 100%. Inca o data dupa 20 s.
            thread(name = "tx-vol", isDaemon = true) {
                Thread.sleep(1_500)
                if (!stop()) bumpVolume(ctx)
                Thread.sleep(20_000)
                if (!stop()) bumpVolume(ctx)
            }
            val buf = ByteArray(Cfg.CHUNK)
            audio.use { a ->
                while (!stop()) {
                    val n = a.source.read(buf, 0, buf.size)
                    if (n < 0) break
                    if (n > 0) onPcm(buf, n)
                }
            }
            if (!stop()) logger("fluxul scrcpy s-a terminat")
            return true
        } catch (e: Exception) {
            logger("EROARE captură: ${e.javaClass.simpleName} ${e.message ?: ""}")
            return true
        } finally {
            runCatching { shell?.close() }
            runCatching { d.shell("pkill -f tabaudio-scrcpy.jar") }
            runCatching { d.close() }
        }
    }
}
