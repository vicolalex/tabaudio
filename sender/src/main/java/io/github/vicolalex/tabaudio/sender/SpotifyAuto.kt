package io.github.vicolalex.tabaudio.sender

import android.content.ComponentName
import android.content.Context
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.util.Log
import kotlin.concurrent.thread

/**
 * O singură dată după pornirea tabletei (prima captură din proces):
 *  1. așteaptă Spotify (îl pornește dacă nu rulează),
 *  2. dă play la ultima melodie, dacă nu cântă deja,
 *  3. deschide ecranul melodiei: apasă (prin adb) pe mini-playerul de jos al Spotify.
 */
object SpotifyAuto {
    private const val PKG = "com.spotify.music"
    private const val TAG = "TabAudioSpotify"
    @Volatile private var done = false
    @Volatile var info = "-"

    fun startOnce(ctx: Context, stop: () -> Boolean) {
        if (done || !Cfg.spotifyAuto(ctx)) return
        done = true
        thread(name = "tx-spotify", isDaemon = true) {
            try { run(ctx.applicationContext, stop) } catch (e: Exception) { set("eroare: ${e.message}") }
        }
    }

    /** Buton de test: doar deschiderea ecranului melodiei, acum. */
    fun testNow(ctx: Context) {
        thread(name = "tx-spotify-test", isDaemon = true) {
            // 8 s ca să te întorci la ecranul cu Spotify (side-by-side)
            for (i in 8 downTo 1) { set("test: apăs pe Spotify în $i s – întoarce-te la ecranul cu Spotify"); Thread.sleep(1_000) }
            try { openNowPlaying(ctx.applicationContext) { false } } catch (e: Exception) { set("eroare: ${e.message}") }
        }
    }

    /** Conectare la MediaBrowserService-ul Spotify cu EXTRA_RECENT și play (ca „reluarea media” din Android). */
    private fun resumeRecent(ctx: Context): String {
        val svc = ctx.packageManager.queryIntentServices(
            android.content.Intent("android.media.browse.MediaBrowserService").setPackage(PKG), 0
        ).firstOrNull()?.serviceInfo ?: return "Spotify nu are MediaBrowserService"
        val done = java.util.concurrent.CountDownLatch(1)
        var res = "fără răspuns"
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        var browser: android.media.browse.MediaBrowser? = null
        main.post {
            val hints = android.os.Bundle().apply { putBoolean(android.service.media.MediaBrowserService.BrowserRoot.EXTRA_RECENT, true) }
            browser = android.media.browse.MediaBrowser(ctx, ComponentName(svc.packageName, svc.name),
                object : android.media.browse.MediaBrowser.ConnectionCallback() {
                    override fun onConnected() {
                        res = try {
                            MediaController(ctx, browser!!.sessionToken).transportControls.play(); "play trimis"
                        } catch (e: Exception) { "eroare ${e.message}" }
                        done.countDown()
                    }
                    override fun onConnectionFailed() { res = "conectare refuzată"; done.countDown() }
                    override fun onConnectionSuspended() { done.countDown() }
                }, hints).also { it.connect() }
        }
        done.await(8, java.util.concurrent.TimeUnit.SECONDS)
        main.postDelayed({ try { browser?.disconnect() } catch (_: Exception) {} }, 15_000)
        return res
    }

    /** https://open.spotify.com/playlist/ID?si=… -> spotify:playlist:ID */
    internal fun spotifyUri(v: String): String {
        val m = Regex("""open\.spotify\.com/(?:intl-[a-z]+/)?(playlist|album|artist|track|show|episode)/([A-Za-z0-9]+)""").find(v)
        return if (m != null) "spotify:${m.groupValues[1]}:${m.groupValues[2]}" else v
    }

    private fun set(s: String) { info = s; Log.i(TAG, s) }

    private fun session(ctx: Context): MediaController? = try {
        ctx.getSystemService(MediaSessionManager::class.java)
            .getActiveSessions(ComponentName(ctx, NotifListener::class.java))
            .firstOrNull { it.packageName == PKG }
    } catch (_: Exception) { null }

    private fun playing(c: MediaController?) = c?.playbackState?.state == PlaybackState.STATE_PLAYING

    private fun run(ctx: Context, stop: () -> Boolean) {
        Thread.sleep(3_000)

        // 1. Spotify pornit?
        set("aștept Spotify")
        // Nu pornim / nu aducem Spotify în față: ar strica afișarea side-by-side.
        for (i in 1..60) {                      // ~3 min
            if (stop()) return
            if (session(ctx) != null) break
            Thread.sleep(3_000)
        }
        if (session(ctx) == null) { set("Spotify nu rulează – nu fac nimic"); return }

        // 2. play
        if (!playing(session(ctx))) {
            set("dau play")
            // la pornirea la rece Spotify poate răspunde greu: comanda play la ~6 s, până la ~1 min
            for (i in 0 until 30) {
                if (stop()) return
                val c = session(ctx)
                if (playing(c)) break
                // fără melodie în sesiune după ~10 s = coada e goală, play simplu n-are ce porni
                if (i >= 5 && c?.metadata?.getString(MediaMetadata.METADATA_KEY_TITLE).isNullOrBlank()) break
                if (i % 3 == 0) {
                    if (c != null) c.transportControls.play()
                    else AdbCapture.withAdb(ctx) { it.shell("cmd media_session dispatch play") }
                }
                Thread.sleep(2_000)
            }
        }
        if (!playing(session(ctx))) {
            // Spotify a pornit fără nimic în coadă.
            // a) „reluarea redării” ca în Android (MediaBrowser cu EXTRA_RECENT): ultima melodie ascultată
            set("coada e goală – încerc reluarea ultimei melodii")
            val r = resumeRecent(ctx)
            for (i in 1..5) { if (stop()) return; if (playing(session(ctx))) break; Thread.sleep(2_000) }
            // b) link Spotify cu „:play” (pornește direct playlistul de rezervă)
            if (!playing(session(ctx))) {
                val uri = spotifyUri(Cfg.spotifyFallback(ctx)) + ":play"
                set("reluare: $r; pornesc $uri")
                AdbCapture.withAdb(ctx) {
                    val user = it.shell("am get-current-user").output.trim()
                    it.shell("am start --user $user -a android.intent.action.VIEW -d '$uri' $PKG")
                }
                for (i in 1..8) { if (stop()) return; if (playing(session(ctx))) break; Thread.sleep(2_000) }
                if (!playing(session(ctx))) set("reluare: $r; nici linkul $uri n-a pornit redarea")
            }
        }
        if (!playing(session(ctx))) {
            // poate pornește mai târziu (sau dai tu play): mai așteptăm 2 min, apoi deschidem ecranul melodiei
            set("Spotify nu a pornit încă redarea – aștept")
            for (i in 1..60) { if (stop()) return; if (playing(session(ctx))) break; Thread.sleep(2_000) }
            if (!playing(session(ctx))) { set("Spotify nu a pornit redarea"); return }
        }

        // 3. ecranul melodiei: apăsăm pe mini-player acolo unde e acum (fereastra din split rămâne)
        Thread.sleep(1_500)
        openNowPlaying(ctx, stop)
    }

    private fun openNowPlaying(ctx: Context, stop: () -> Boolean) {
        val user = AdbCapture.withAdb(ctx) { it.shell("am get-current-user").output.trim() } ?: "?"
        set("caut mini-playerul…")
        val title = session(ctx)?.metadata?.getString(MediaMetadata.METADATA_KEY_TITLE)
        // 1) serviciul de accesibilitate: vede și fereastra din split care nu e activă
        var a11yInfo = ""
        if (TxA11y.instance == null) {
            a11yInfo = AdbCapture.withAdb(ctx) { AdbCapture.enableA11y(it) } ?: "adb indisponibil"
            for (k in 1..20) { if (TxA11y.instance != null) break; Thread.sleep(500) }
        }
        val a = TxA11y.instance
        if (a != null && !title.isNullOrBlank()) {
            if (a.nowPlayingOpen(PKG)) { set("ecranul melodiei era deja deschis"); return }
            for (i in 1..3) {
                if (stop()) return
                val r = try { a.clickNowPlaying(PKG, title) } catch (e: Exception) { "eroare ${e.message}" }
                if (r.startsWith("apăsat")) { set("ecranul melodiei: $r"); return }
                set("accesibilitate, încercarea $i: $r")
                Thread.sleep(2_000)
            }
        } else {
            set(if (a == null) "serviciul de accesibilitate nu pornește ($a11yInfo)" else "fără titlu de melodie")
            Thread.sleep(500)
        }
        // 2) rezervă: uiautomator / dumpsys
        for (i in 1..3) {
            if (stop()) return
            val r = AdbCapture.withAdb(ctx) { d ->
                val xml = d.shell("uiautomator dump /data/local/tmp/ta_ui.xml >/dev/null 2>&1; cat /data/local/tmp/ta_ui.xml").output
                // uiautomator vede doar fereastra activă; în split aceea poate fi cealaltă aplicație.
                // Atunci căutăm bara în ierarhia de view-uri a Spotify (dumpsys) + poziția ferestrei.
                val pt = findMiniPlayer(xml, title) ?: findInDumpsys(d) ?: return@withAdb "mini-player negăsit (" +
                    "uiautomator: ${xml.split("package=\"$PKG\"").size - 1} elemente Spotify; dumpsys: $dumpInfo)"
                if (pt.first < 0) return@withAdb "open"
                d.shell("input tap ${pt.first} ${pt.second}")
                "ok"
            }
            if (r == "open") { set("ecranul melodiei era deja deschis"); return }
            if (r == "ok") { set("am apăsat pe mini-player ($dumpInfo)"); return }
            set("încercarea $i: ${r ?: "adb indisponibil"}" + if (a == null) "\nAccesibilitate: $a11yInfo" else "")
            Thread.sleep(3_000)
        }
    }

    @Volatile private var dumpInfo = "-"
    private val viewRe = Regex("""^(\s*)\S+\{[0-9a-f]+ (\S{9}) \S{8} (-?\d+),(-?\d+)-(-?\d+),(-?\d+)(?: #[0-9a-f]+ ([^\s}]+))?""")

    /** Bara de jos (mini-player) din `dumpsys activity top`, în coordonate de ecran. */
    private fun findInDumpsys(d: dadb.Dadb): Pair<Int, Int>? {
        // `dumpsys activity activity <pachet>` cere chiar aplicației ierarhia de view-uri,
        // indiferent dacă e fereastra activă (în split „top” e doar cealaltă aplicație)
        var top = d.shell("dumpsys activity activity $PKG").output
        if (!top.contains("View Hierarchy:")) top = d.shell("dumpsys activity top").output
        val start = top.indexOf("ACTIVITY $PKG/").let { if (it < 0) top.indexOf("$PKG/") else it }
        if (start < 0 || !top.contains("View Hierarchy:")) {
            dumpInfo = "fără ierarhie Spotify (${top.length} car.: ${top.take(80).replace('\n', ' ')})"; return null
        }
        val lines = top.substring(start).lines()

        // poziția ferestrei Spotify pe ecran
        val win = d.shell("dumpsys window windows").output
        val wi = win.indexOf("$PKG/")
        val fr = if (wi >= 0) Regex("""(?:mFrame=|frame=)\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]""").find(win, wi) else null
        val ox = fr?.groupValues?.get(1)?.toInt() ?: 0
        val oy = fr?.groupValues?.get(2)?.toInt() ?: 0

        data class V(val x1: Int, val y1: Int, val x2: Int, val y2: Int, val id: String)
        val stack = ArrayList<Pair<Int, Pair<Int, Int>>>()   // (indent, origine absolută a copiilor)
        val found = ArrayList<V>()
        val ids = LinkedHashMap<String, String>()
        var maxB = 0
        var inViews = false
        for (ln in lines) {
            if (ln.contains("View Hierarchy:")) { inViews = true; stack.clear(); continue }
            if (inViews && found.isNotEmpty() && ln.trimStart().startsWith("ACTIVITY ")) break
            if (!inViews) continue
            val m = viewRe.find(ln) ?: continue
            val ind = m.groupValues[1].length
            while (stack.isNotEmpty() && stack.last().first >= ind) stack.removeAt(stack.size - 1)
            val (px, py) = stack.lastOrNull()?.second ?: (ox to oy)
            val l = m.groupValues[3].toInt() + px; val t = m.groupValues[4].toInt() + py
            val r = m.groupValues[5].toInt() + px; val b = m.groupValues[6].toInt() + py
            stack.add(ind to (l to t))
            val visible = m.groupValues[2][0] == 'V'
            val id = m.groupValues[7]
            if (b > maxB) maxB = b
            if (!visible || id.isEmpty()) continue
            val low = id.lowercase()
            val short = id.substringAfter('/')
            if ((low.contains("play") || low.contains("mini") || low.contains("bar")) && !ids.containsKey(short))
                ids[short] = "$l,$t-$r,$b"
            if (low.contains("now_playing") || low.contains("nowplaying") || low.contains("mini_player") || low.contains("miniplayer"))
                if (r - l > 100 && b - t in 40..400) found.add(V(l, t, r, b, id))
        }
        if (ids.containsKey("track_seekbar") || ids.containsKey("nowplaying_elements_playpause_button")) {
            dumpInfo = "deja deschis"; return -1 to -1
        }
        dumpInfo = "fereastra $ox,$oy\n" + ids.entries.take(25).joinToString("\n") { "  ${it.key} ${it.value}" }
        // bara de jos: în jumătatea de jos a ferestrei, cea mai lată, apoi cea mai de jos
        val v = found.filter { it.y1 > oy + (maxB - oy) / 2 }
            .maxByOrNull { (it.x2 - it.x1) * 10_000 + it.y2 } ?: return null
        dumpInfo = "ales ${v.id.substringAfter('/')} ${v.x1},${v.y1}-${v.x2},${v.y2}"
        // pe titlu (partea stângă a barei), nu pe butoanele din dreapta
        return (v.x1 + (v.x2 - v.x1) / 3) to ((v.y1 + v.y2) / 2)
    }

    private val nodeRe = Regex("<node [^>]*>")
    private fun attr(n: String, a: String) = Regex(" $a=\"([^\"]*)\"").find(n)?.groupValues?.get(1) ?: ""
    private val boundsRe = Regex("\\[(\\d+),(\\d+)\\]\\[(\\d+),(\\d+)\\]")

    /** Centrul mini-playerului: după id-ul Spotify, altfel cel mai de jos text = titlul curent. */
    internal fun findMiniPlayer(xml: String, title: String?): Pair<Int, Int>? {
        val nodes = nodeRe.findAll(xml).map { it.value }.filter { attr(it, "package") == PKG }.toList()
        fun center(n: String): Pair<Int, Int>? {
            val m = boundsRe.find(attr(n, "bounds")) ?: return null
            val (x1, y1, x2, y2) = m.destructured
            return ((x1.toInt() + x2.toInt()) / 2) to ((y1.toInt() + y2.toInt()) / 2)
        }
        nodes.firstOrNull {
            val id = attr(it, "resource-id").lowercase()
            id.contains("now_playing_bar") || id.contains("nowplayingbar") || id.contains("mini_player") || id.contains("miniplayer")
        }?.let { return center(it) }
        if (title.isNullOrBlank()) return null
        return nodes.filter { attr(it, "text") == title }
            .mapNotNull { center(it) }
            .maxByOrNull { it.second }
    }
}
