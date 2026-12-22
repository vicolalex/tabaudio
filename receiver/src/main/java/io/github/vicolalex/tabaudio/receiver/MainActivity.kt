package io.github.vicolalex.tabaudio.receiver

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.bluetooth.BluetoothManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.content.ClipData
import android.content.ClipboardManager
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {

    private lateinit var ui: Ui
    private lateinit var name: EditText
    private lateinit var pass: EditText
    private lateinit var status: Ui.Status
    private lateinit var startBtn: Button
    private lateinit var carVal: TextView
    private lateinit var appsVal: TextView
    private lateinit var accessVal: TextView
    private lateinit var netVal: TextView
    private lateinit var batteryVal: TextView
    private lateinit var nowPlaying: TextView
    private lateinit var lastCmd: TextView
    private lateinit var diag: TextView
    private val handler = Handler(Looper.getMainLooper())

    private val tick = object : Runnable {
        override fun run() { refresh(); handler.postDelayed(this, 1000) }
    }

    private fun version() = runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull() ?: "?"

    private fun refresh() {
        val car = Cfg.teslaName(this) ?: Cfg.teslaMac(this)
        val active = ReceiverService.active
        val st = ReceiverService.status
        val details = buildList {
            if (car != null) add(if (ReceiverService.carConnected) "Car: $car (connected)" + (if (ReceiverService.ignoreCurrentCar) " – stopped manually, restarts on next connection" else "") else "Car: $car (not connected)")
            else add("No car chosen – use “Start now” or choose your car below")
            if (active) add(if (ReceiverService.ctrlConnected) "Tablet control channel connected" else "Tablet control channel not connected")
        }.joinToString("\n")
        val level = when {
            active -> ui.levelOf(st)
            car != null -> ui.warn   // standby: așteaptă mașina
            else -> ui.idle
        }
        status.set(level, if (!active && car != null && !st.startsWith("Waiting")) "Standby – waiting for the car" else st, details)
        startBtn.text = if (active) "Stop" else "Start now"
        ui.setPrimary(startBtn, !active, if (active) ui.err else ui.accent)

        carVal.text = car ?: "Not set"
        appsVal.text = "${Cfg.notifApps(this).size} apps"
        accessVal.text = if (notifAccess()) "Granted" else "Not granted"
        accessVal.setTextColor(if (notifAccess()) ui.ok else ui.err)
        netVal.text = "${bandName(Cfg.band(this))}, ${Cfg.jitterMs(this)} ms"
        val exempt = getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)
        batteryVal.text = if (exempt) "Unrestricted" else "Optimized"
        batteryVal.setTextColor(if (exempt) ui.ok else ui.warn)
        nowPlaying.text = ReceiverService.nowPlaying.takeIf { active && it != "-" } ?: "Nothing playing"
        lastCmd.text = "Last car command: ${ReceiverService.lastCmd}"

        diag.text = buildString {
            append("Version: ${version()}\n")
            append("Status: $st\n")
            append("Auto-recoveries: ${ReceiverService.autoFix}\n")
            if (ReceiverService.bootInfo.isNotEmpty()) append("Tablet boot: ${ReceiverService.bootInfo}\n")
            append("Notifications: last ${NotifService.lastInfo}\n")
            if (active) {
                append("Received: ${ReceiverService.kbReceived} KB\n")
                append("Received level: ${ReceiverService.level}%\n")
                append("Codec: ${ReceiverService.codecInfo}. Total buffer: ${ReceiverService.jitterMs} ms (target ${Cfg.jitterMs(this@MainActivity)})\n")
                append("Playback rate: ${"%+.2f".format((ReceiverService.playRate - 1) * 100)}%, AudioTrack underruns: ${ReceiverService.trackUnderruns}\n")
                append("Network: ${ReceiverService.netStats}\n")
                append("Audio focus: ${ReceiverService.focus}")
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = Ui(this, "#2E7D32")
        val col = ui.page("TabAudio Rx", "Plays the tablet's audio in your car")
        status = ui.Status(col)
        startBtn = ui.button(col, "Start now", true) {
            if (ReceiverService.active)
                startService(Intent(this, ReceiverService::class.java).setAction(ReceiverService.ACTION_STOP))
            else {
                save()
                startForegroundService(Intent(this, ReceiverService::class.java).setAction(ReceiverService.ACTION_START_MANUAL))
            }
        }

        val conn = ui.card(col, "Pairing with the tablet")
        name = ui.field(conn, "Wi-Fi Direct group name (same on the tablet, starts with DIRECT-xy)", Cfg.name(this)) { save() }
        pass = ui.field(conn, "Password – type it exactly the same in TabAudio Tx", Cfg.pass(this), visiblePassword = true) { save() }
        ui.navRow(conn, "Copy password", null) {
            getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("TabAudio password", pass.text.toString()))
            Toast.makeText(this, "Password copied", Toast.LENGTH_SHORT).show()
        }

        val np = ui.card(col, "Now playing")
        nowPlaying = TextView(this).apply { textSize = 16f; setTextColor(ui.text); setPadding(0, ui.dp(12), 0, ui.dp(2)) }
        np.addView(nowPlaying)
        lastCmd = ui.note(np, "")

        val carCard = ui.card(col, "Car")
        carVal = ui.navRow(carCard, "Car (auto start)", "Starts only while the phone is connected to it") { chooseCar() }

        val notif = ui.card(col, "Notifications & calls")
        appsVal = ui.navRow(notif, "Apps shown on the tablet", "Messages with direct reply") { chooseApps() }
        accessVal = ui.navRow(notif, "Notification access", "Needed for messages and calls") {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }

        val audio = ui.card(col, "Audio & battery")
        netVal = ui.navRow(audio, "Wi-Fi Direct band / buffer", "Stability vs. delay") { chooseNet() }
        batteryVal = ui.navRow(audio, "Battery optimization", "Should be unrestricted") { batteryExempt() }

        diag = ui.diagnostics(col)
        ui.note(col, "TabAudio Rx ${version()}")

        val need = listOf(
            Manifest.permission.NEARBY_WIFI_DEVICES,
            Manifest.permission.POST_NOTIFICATIONS,
            Manifest.permission.ANSWER_PHONE_CALLS,
            Manifest.permission.READ_CALL_LOG,
            Manifest.permission.READ_CONTACTS,
            Manifest.permission.CALL_PHONE,
            Manifest.permission.BLUETOOTH_CONNECT
        ).filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (need.isNotEmpty()) requestPermissions(need.toTypedArray(), 2)
    }

    override fun onResume() {
        super.onResume(); handler.post(tick)
        // reverificăm conexiunea cu mașina (ex. după ce ai dat permisiunea Bluetooth)
        if (ReceiverService.instance != null)
            startService(Intent(this, ReceiverService::class.java).setAction(ReceiverService.ACTION_CHECK))
    }
    override fun onPause() { super.onPause(); handler.removeCallbacks(tick) }

    private fun save() = Cfg.save(this, name.text.toString().trim(), pass.text.toString())

    /** Lista dispozitivelor asociate (bonded), inclusiv cele conectate acum. */
    @SuppressLint("MissingPermission")
    private fun chooseCar() {
        if (checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.BLUETOOTH_CONNECT), 3)
            return
        }
        val adapter = getSystemService(BluetoothManager::class.java)?.adapter
        val devices = adapter?.bondedDevices?.sortedBy { it.name ?: it.address } ?: emptyList()
        val labels = devices.map { "${it.name ?: "?"}  (${it.address})" }.toMutableList()
        labels += "— Disable auto start —"
        AlertDialog.Builder(this)
            .setTitle("Choose your car")
            .setItems(labels.toTypedArray()) { _, which ->
                save()
                if (which == devices.size) {
                    Cfg.saveCar(this, null, null)
                    Toast.makeText(this, "Auto start disabled", Toast.LENGTH_SHORT).show()
                } else {
                    val d = devices[which]
                    Cfg.saveCar(this, d.address, d.name)
                    Toast.makeText(this, "Chosen: ${d.name}", Toast.LENGTH_SHORT).show()
                    // pornim in "standby": se activeaza singur cand telefonul e conectat la masina
                    startForegroundService(Intent(this, ReceiverService::class.java))
                }
            }
            .show()
    }

    private fun bandName(b: Int) = when (b) { 1 -> "2.4 GHz"; 2 -> "5 GHz"; else -> "Auto" }

    /** Banda grupului (5 GHz evita interferenta cu Bluetooth-ul spre masina) si marimea bufferului. */
    private fun chooseNet() {
        val bands = arrayOf("Auto", "2.4 GHz", "5 GHz (recommended: no Bluetooth interference)")
        AlertDialog.Builder(this)
            .setTitle("Wi-Fi Direct band")
            .setSingleChoiceItems(bands, Cfg.band(this)) { d, which ->
                Cfg.saveBand(this, which)
                d.dismiss()
                val opts = intArrayOf(100, 200, 300, 500)
                AlertDialog.Builder(this)
                    .setTitle("Audio buffer (stability vs. delay)")
                    .setSingleChoiceItems(opts.map { "$it ms" }.toTypedArray(), opts.indexOf(Cfg.jitterMs(this)).coerceAtLeast(0)) { d2, w ->
                        Cfg.saveJitterMs(this, opts[w])
                        d2.dismiss()
                        Toast.makeText(this, "Applies on the next start (Stop / Start now)", Toast.LENGTH_LONG).show()
                    }
                    .show()
            }
            .show()
    }

    private fun notifAccess(): Boolean {
        val enabled = Settings.Secure.getString(contentResolver, "enabled_notification_listeners") ?: ""
        return enabled.contains(packageName)
    }

    /** Lista aplicatiilor instalate, cu bifa pentru cele ale caror notificari merg pe tableta. */
    private fun chooseApps() {
        val pm = packageManager
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = pm.queryIntentActivities(launcher, 0)
            .map { it.activityInfo.packageName to it.loadLabel(pm).toString() }
            .distinctBy { it.first }
            .filter { it.first != packageName }
            .sortedBy { it.second.lowercase() }
        val chosen = Cfg.notifApps(this).toMutableSet()
        val checked = apps.map { it.first in chosen }.toBooleanArray()
        AlertDialog.Builder(this)
            .setTitle("Notifications sent to the tablet")
            .setMultiChoiceItems(apps.map { it.second }.toTypedArray(), checked) { _, i, on ->
                if (on) chosen += apps[i].first else chosen -= apps[i].first
            }
            .setPositiveButton("Save") { _, _ ->
                Cfg.saveNotifApps(this, chosen)
                if (!notifAccess()) {
                    Toast.makeText(this, "Now allow notification access for TabAudio Rx", Toast.LENGTH_LONG).show()
                    startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    @SuppressLint("BatteryLife")
    private fun batteryExempt() {
        val pm = getSystemService(PowerManager::class.java)
        if (pm.isIgnoringBatteryOptimizations(packageName)) {
            Toast.makeText(this, "Already unrestricted", Toast.LENGTH_SHORT).show(); return
        }
        startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
    }
}
