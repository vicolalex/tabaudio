package io.github.vicolalex.tabaudio.sender

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Button
import android.widget.Switch
import android.view.View
import android.widget.EditText
import android.widget.TextView

class MainActivity : Activity() {

    private val REQ_CAPTURE = 1
    private lateinit var ui: Ui
    private lateinit var name: EditText
    private lateinit var pass: EditText
    private lateinit var passNote: TextView
    private lateinit var auto: Switch
    private lateinit var adb: Switch
    private lateinit var status: Ui.Status
    private lateinit var startBtn: Button
    private lateinit var nowPlaying: TextView
    private lateinit var lastCmd: TextView
    private lateinit var spotifyInfo: TextView
    private lateinit var diag: TextView
    private val handler = Handler(Looper.getMainLooper())
    private var autoMode = false
    private var phone: PhonePanel? = null

    private val tick = object : Runnable {
        override fun run() { refresh(); handler.postDelayed(this, 1000) }
    }

    private fun version() = runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull() ?: "?"

    private fun refresh() {
        val running = SenderService.running
        val st = SenderService.status
        val details = buildList {
            if (running) add(if (MediaLink.ctrlConnected) "Phone control channel connected" else "Phone control channel not connected")
            if (!locationOn()) add("⚠ Location is off – Wi-Fi Direct needs it on this device")
            SenderService.lastP2pError?.let { add("Last Wi-Fi Direct error: $it") }
        }.joinToString("\n")
        status.set(if (running) ui.levelOf(st) else ui.idle, st, details)
        startBtn.text = if (running) "Stop" else "Start"
        ui.setPrimary(startBtn, !running, if (running) ui.err else ui.accent)
        nowPlaying.text = MediaLink.nowPlaying.takeIf { running && it != "-" } ?: "Nothing playing"
        lastCmd.text = "Last car command: ${MediaLink.lastCmd}"
        spotifyInfo.text = if (SpotifyAuto.info != "-") "Last run: ${SpotifyAuto.info}" else ""
        spotifyInfo.visibility = if (SpotifyAuto.info != "-") View.VISIBLE else View.GONE
        passNote.visibility = if (Cfg.pass(this).length < 8) View.VISIBLE else View.GONE
        diag.text = buildString {
            append("Version: ${version()}\n")
            append("Status: $st\n")
            if (Cfg.adbMode(this@MainActivity) && AdbCapture.lastLog.isNotEmpty()) append("adb: ${AdbCapture.lastLog}\n")
            if (running) {
                append("Sent: ${SenderService.bytesSent / 1024} KB\n")
                append("Capture: ${SenderService.captureStats}\n")
                append("Tablet volume (adb): ${AdbCapture.volumeInfo}\n")
                append("Media session access: ${if (MediaLink.listenerOk) "yes" else "NO (granted automatically via adb)"}\n")
                append("Sessions: ${MediaLink.sessionsInfo}\n")
                append("Commands sent via: ${MediaLink.cmdPath}\n")
                append("Captured level: ${SenderService.level}%" + (if (SenderService.level == 0) " (silence)" else "") + "\n")
                append(if (SenderService.navCaptured) "Navigation prompts: captured" else "Navigation prompts: not capturable by the system")
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = Ui(this, "#1565C0")
        // tabletă în landscape: pagina Phone în stânga, setările în dreapta
        phone = if (ui.wide()) PhonePanel(this, ui) else null
        val col = phone?.let { ui.splitPage(it.view, "TabAudio Tx", "Streams this tablet's audio to your phone") }
            ?: ui.page("TabAudio Tx", "Streams this tablet's audio to your phone")
        status = ui.Status(col)
        startBtn = ui.button(col, "Start", true) {
            if (SenderService.running)
                startService(Intent(this, SenderService::class.java).setAction(SenderService.ACTION_STOP))
            else { saveCfg(); start() }
        }

        if (phone == null) ui.button(col, "📞  Phone – recent calls & contacts", false) {
            startActivity(Intent(this, CallsActivity::class.java))
        }

        val conn = ui.card(col, "Connection")
        name = ui.field(conn, "Wi-Fi Direct group name (same as on the phone, starts with DIRECT-xy)", Cfg.name(this)) { saveCfg() }
        pass = ui.field(conn, "Password – shown in TabAudio Rx on your phone", Cfg.pass(this),
            hint = "e.g. abcd-efgh-jkmn", visiblePassword = true) { saveCfg() }
        passNote = ui.note(conn, "⚠ Enter the password shown in TabAudio Rx on your phone", ui.warn)

        val np = ui.card(col, "Now playing")
        nowPlaying = TextView(this).apply { textSize = 16f; setTextColor(ui.text); setPadding(0, ui.dp(12), 0, ui.dp(2)) }
        np.addView(nowPlaying)
        lastCmd = ui.note(np, "")

        val opt = ui.card(col, "Options")
        auto = ui.switchRow(opt, "Start at boot", "Starts streaming automatically when the tablet boots", Cfg.autostart(this)) { saveCfg() }
        adb = ui.switchRow(opt, "Capture via local adb", "All system audio, including Spotify / YouTube Music, no prompt", Cfg.adbMode(this)) { saveCfg() }
        ui.switchRow(opt, "Opus compression", "Recommended – smaller and more robust stream (applies on reconnect)", Cfg.opus(this)) { Cfg.setOpus(this, it) }
        ui.field(opt, "Phone notification pop-up duration (seconds)", Cfg.notifSecs(this).toString(), number = true) { v ->
            val n = v.toIntOrNull() ?: return@field
            Cfg.setNotifSecs(this, n.coerceIn(3, 120))
            kotlin.concurrent.thread { AdbCapture.withAdb(this) { AdbCapture.setPopupTime(this, it) } }
        }

        val sp = ui.card(col, "Spotify")
        ui.switchRow(sp, "Autoplay at startup", "Resumes the last track and opens the now playing screen", Cfg.spotifyAuto(this)) { Cfg.setSpotifyAuto(this, it) }
        ui.field(sp, "If nothing is queued, play (playlist link, empty = Liked Songs)",
            Cfg.spotifyFallback(this).let { if (it == "spotify:collection:tracks") "" else it },
            hint = "https://open.spotify.com/playlist/…") { v -> Cfg.setSpotifyFallback(this, v.trim().ifEmpty { "spotify:collection:tracks" }) }
        ui.navRow(sp, "Test: open the now playing screen", "Taps Spotify in 8 s – switch back to the Spotify screen") { SpotifyAuto.testNow(this) }
        spotifyInfo = ui.note(sp, "")

        diag = ui.diagnostics(col)
        ui.note(col, "TabAudio Tx ${version()}")

        askPermissions()
        handleAuto(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleAuto(intent)
    }

    private fun handleAuto(i: Intent?) {
        if (i?.getBooleanExtra("auto", false) == true && !SenderService.running) {
            autoMode = true
            start()
        }
    }

    override fun onResume() { super.onResume(); handler.post(tick); phone?.onResume() }
    override fun onPause() { super.onPause(); handler.removeCallbacks(tick); phone?.onPause() }

    private fun locationOn(): Boolean =
        getSystemService(android.location.LocationManager::class.java).isLocationEnabled

    private fun saveCfg() {
        Cfg.save(this, name.text.toString().trim(), pass.text.toString(), auto.isChecked, adb.isChecked)
    }

    private fun askPermissions() {
        val need = mutableListOf(Manifest.permission.RECORD_AUDIO)
        need += Manifest.permission.ACCESS_FINE_LOCATION
        if (Build.VERSION.SDK_INT >= 33) {
            need += Manifest.permission.NEARBY_WIFI_DEVICES
            need += Manifest.permission.POST_NOTIFICATIONS
        }
        val missing = need.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) requestPermissions(missing.toTypedArray(), 2)
    }

    private fun start() {
        if (SenderService.running) return
        if (Cfg.adbMode(this)) {
            startForegroundService(Intent(this, SenderService::class.java))
            if (autoMode) moveTaskToBack(true)
            autoMode = false
        } else {
            requestCapture()
        }
    }

    private fun requestCapture() {
        if (SenderService.running) return
        val mpm = getSystemService(MediaProjectionManager::class.java)
        // Ecran intreg (nu o singura aplicatie), altfel captura audio ar fi limitata.
        val i = if (Build.VERSION.SDK_INT >= 34) {
            mpm.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
        } else {
            mpm.createScreenCaptureIntent()
        }
        @Suppress("DEPRECATION")
        startActivityForResult(i, REQ_CAPTURE)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_CAPTURE) return
        if (resultCode == RESULT_OK && data != null) {
            startForegroundService(
                Intent(this, SenderService::class.java)
                    .putExtra(SenderService.EXTRA_CODE, resultCode)
                    .putExtra(SenderService.EXTRA_DATA, data)
            )
            if (autoMode) moveTaskToBack(true)
        } else {
            SenderService.status = "Capture was not approved"
        }
        autoMode = false
    }
}
