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
import android.text.InputType
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

class MainActivity : Activity() {

    private val REQ_CAPTURE = 1
    private lateinit var name: EditText
    private lateinit var pass: EditText
    private lateinit var auto: CheckBox
    private lateinit var adb: CheckBox
    private lateinit var statusView: TextView
    private val ui = Handler(Looper.getMainLooper())
    private var autoMode = false

    private val tick = object : Runnable {
        override fun run() {
            val kb = SenderService.bytesSent / 1024
            statusView.text = buildString {
                append("Versiune: ${runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull()}\n")
                append("Stare: ${SenderService.status}\n")
                if (Cfg.adbMode(this@MainActivity) && AdbCapture.lastLog.isNotEmpty())
                    append("adb: ${AdbCapture.lastLog}\n")
                if (SpotifyAuto.info != "-") append("Spotify la pornire: ${SpotifyAuto.info}\n")
                SenderService.lastP2pError?.let { append("Ultima eroare Wi-Fi Direct: $it\n") }
                if (!locationOn()) append("⚠ Locația e oprită – Wi-Fi Direct are nevoie de ea pe acest sistem\n")
                if (SenderService.running) {
                    append("Trimis: $kb KB\n")
                    append("Captură: ${SenderService.captureStats}\n")
                    append("Volum tabletă (adb): ${AdbCapture.volumeInfo}\n")
                    append("Acces sesiuni media: ${if (MediaLink.listenerOk) "da" else "NU (se dă automat prin adb)"}\n")
                    append("Canal control telefon: ${if (MediaLink.ctrlConnected) "conectat" else "neconectat"}\n")
                    append("Melodie: ${MediaLink.nowPlaying}\n")
                    append("Sesiuni: ${MediaLink.sessionsInfo}\n")
                    append("Comenzi trimise prin: ${MediaLink.cmdPath}\n")
                    append("Ultima comandă din mașină: ${MediaLink.lastCmd}\n")
                    append("Nivel sunet captat: ${SenderService.level}%" +
                        (if (SenderService.level == 0) "  (liniște – nu se captează nimic)" else "") + "\n")
                    append(
                        if (SenderService.navCaptured) "Indicații navigație: incluse în captură"
                        else "Indicații navigație: sistemul NU permite captura lor"
                    )
                }
            }
            ui.postDelayed(this, 1000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = (16 * resources.displayMetrics.density).toInt()
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        fun label(t: String) = TextView(this).apply { text = t; col.addView(this) }

        label("Nume grup Wi-Fi Direct (identic pe telefon, începe cu DIRECT-xy)")
        name = EditText(this).apply { setText(Cfg.name(this@MainActivity)); isSingleLine = true; col.addView(this) }
        label("Parolă – copiaz-o din TabAudio Rx de pe telefon" +
            if (Cfg.pass(this) == Cfg.DEFAULT_PASS) "  ⚠ încă e parola veche, implicită" else "")
        pass = EditText(this).apply {
            setText(Cfg.pass(this@MainActivity)); isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            col.addView(this)
        }
        auto = CheckBox(this).apply {
            text = "Pornește automat la boot"
            isChecked = Cfg.autostart(this@MainActivity)
            col.addView(this)
        }
        adb = CheckBox(this).apply {
            text = "Captură prin adb local (tot sunetul, inclusiv Spotify/YouTube Music, fără dialog)"
            isChecked = Cfg.adbMode(this@MainActivity)
            col.addView(this)
        }
        CheckBox(this).apply {
            text = "Compresie Opus cu redundanță (recomandat; se aplică la reconectare)"
            isChecked = Cfg.opus(this@MainActivity)
            setOnCheckedChangeListener { _, v -> Cfg.setOpus(this@MainActivity, v) }
            col.addView(this)
        }
        CheckBox(this).apply {
            text = "La pornire: Spotify dă play la ultima melodie și deschide ecranul melodiei"
            isChecked = Cfg.spotifyAuto(this@MainActivity)
            setOnCheckedChangeListener { _, v -> Cfg.setSpotifyAuto(this@MainActivity, v) }
            col.addView(this)
        }
        TextView(this).apply {
            text = "Cât stau pe ecran notificările de pe telefon (secunde):"
            col.addView(this)
        }
        EditText(this).apply {
            setText(Cfg.notifSecs(this@MainActivity).toString())
            inputType = InputType.TYPE_CLASS_NUMBER
            isSingleLine = true
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: android.text.Editable?) {
                    val v = s?.toString()?.toIntOrNull() ?: return
                    Cfg.setNotifSecs(this@MainActivity, v.coerceIn(3, 120))
                    // aplicăm imediat prin adb
                    kotlin.concurrent.thread { AdbCapture.withAdb(this@MainActivity) { AdbCapture.setPopupTime(this@MainActivity, it) } }
                }
            })
            col.addView(this)
        }
        TextView(this).apply {
            text = "Dacă Spotify nu are nimic de redat la pornire, pornește (link de playlist sau gol = Melodii apreciate):"
            col.addView(this)
        }
        EditText(this).apply {
            setText(Cfg.spotifyFallback(this@MainActivity).let { if (it == "spotify:collection:tracks") "" else it })
            hint = "https://open.spotify.com/playlist/…"
            isSingleLine = true
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: android.text.Editable?) {
                    val v = s?.toString()?.trim().orEmpty()
                    Cfg.setSpotifyFallback(this@MainActivity, v.ifEmpty { "spotify:collection:tracks" })
                }
            })
            col.addView(this)
        }
        Button(this).apply {
            text = "Test: deschide ecranul melodiei Spotify"
            setOnClickListener { SpotifyAuto.testNow(this@MainActivity) }
            col.addView(this)
        }
        Button(this).apply {
            text = "Pornește"
            setOnClickListener { saveCfg(); start() }
            col.addView(this)
        }
        Button(this).apply {
            text = "Oprește"
            setOnClickListener {
                startService(Intent(this@MainActivity, SenderService::class.java).setAction(SenderService.ACTION_STOP))
            }
            col.addView(this)
        }
        statusView = TextView(this).apply { setPadding(0, pad, 0, 0); col.addView(this) }
        setContentView(ScrollView(this).apply { addView(col) })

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

    override fun onResume() { super.onResume(); ui.post(tick) }
    override fun onPause() { super.onPause(); ui.removeCallbacks(tick) }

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
            SenderService.status = "Captura nu a fost aprobată"
        }
        autoMode = false
    }
}
