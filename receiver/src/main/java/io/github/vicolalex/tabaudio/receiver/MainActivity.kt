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
import android.text.InputType
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {

    private lateinit var name: EditText
    private lateinit var pass: EditText
    private lateinit var statusView: TextView
    private val ui = Handler(Looper.getMainLooper())

    private val tick = object : Runnable {
        override fun run() {
            val car = Cfg.teslaName(this@MainActivity) ?: Cfg.teslaMac(this@MainActivity)
            statusView.text = buildString {
                append("Versiune: ${runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull()}\n")
                append("Stare: ${ReceiverService.status}\n")
                append("Sesiuni refăcute automat: ${ReceiverService.autoFix}\n")
                if (ReceiverService.bootInfo.isNotEmpty()) append("Pornire tabletă: ${ReceiverService.bootInfo}\n")
                append("Pornire automată cu mașina: ${car ?: "nealeasă"}")
                if (car != null) append(if (ReceiverService.carConnected) " (conectată)" else " (neconectată)")
                append("\n")
                val apps = Cfg.notifApps(this@MainActivity).size
                append("Notificări: ${if (notifAccess()) "acces da" else "FĂRĂ acces"}, $apps aplicații, ultima: ${NotifService.lastInfo}\n")
                if (ReceiverService.active) {
                    append("Primit: ${ReceiverService.kbReceived} KB\n")
                    append("Nivel sunet primit: ${ReceiverService.level}%\n")
                    append("Codec: ${ReceiverService.codecInfo}. Buffer total: ${ReceiverService.jitterMs} ms (țintă ${Cfg.jitterMs(this@MainActivity)}), bandă ${bandName(Cfg.band(this@MainActivity))}\n")
                    append("Ritm redare: ${"%+.2f".format((ReceiverService.playRate - 1) * 100)}%, goluri în redare (AudioTrack): ${ReceiverService.trackUnderruns}\n")
                    append("Rețea: ${ReceiverService.netStats}\n")
                    append("Audio focus: ${ReceiverService.focus}\n")
                    append("Canal control tabletă: ${if (ReceiverService.ctrlConnected) "conectat" else "neconectat"}\n")
                    append("Melodie: ${ReceiverService.nowPlaying}\n")
                    append("Ultima comandă din mașină: ${ReceiverService.lastCmd}\n")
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
        fun button(t: String, f: () -> Unit) = Button(this).apply { text = t; setOnClickListener { f() }; col.addView(this) }

        label("Nume grup Wi-Fi Direct (identic pe tabletă, începe cu DIRECT-xy)")
        name = EditText(this).apply { setText(Cfg.name(this@MainActivity)); isSingleLine = true; col.addView(this) }
        label("Parolă – generată automat; scrie-o identic în TabAudio Tx pe tabletă")
        pass = EditText(this).apply {
            setText(Cfg.pass(this@MainActivity)); isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            col.addView(this)
        }
        button("Pornește acum") {
            save()
            startForegroundService(
                Intent(this, ReceiverService::class.java).setAction(ReceiverService.ACTION_START_MANUAL)
            )
        }
        button("Oprește") {
            startService(Intent(this, ReceiverService::class.java).setAction(ReceiverService.ACTION_STOP))
        }
        button("Alege mașina (pornire automată)") { chooseCar() }
        button("Aplicații pentru notificări pe tabletă") { chooseApps() }
        button("Acces la notificări (setări)") {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }
        button("Bandă Wi-Fi Direct / buffer audio") { chooseNet() }
        button("Scoate din optimizarea bateriei") { batteryExempt() }
        statusView = TextView(this).apply { setPadding(0, pad, 0, 0); col.addView(this) }
        setContentView(ScrollView(this).apply { addView(col) })

        val need = listOf(
            Manifest.permission.NEARBY_WIFI_DEVICES,
            Manifest.permission.POST_NOTIFICATIONS,
            Manifest.permission.ANSWER_PHONE_CALLS,
            Manifest.permission.BLUETOOTH_CONNECT
        ).filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (need.isNotEmpty()) requestPermissions(need.toTypedArray(), 2)
    }

    override fun onResume() { super.onResume(); ui.post(tick) }
    override fun onPause() { super.onPause(); ui.removeCallbacks(tick) }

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
        labels += "— Dezactivează pornirea automată —"
        AlertDialog.Builder(this)
            .setTitle("Alege mașina")
            .setItems(labels.toTypedArray()) { _, which ->
                save()
                if (which == devices.size) {
                    Cfg.saveCar(this, null, null)
                    Toast.makeText(this, "Pornire automată dezactivată", Toast.LENGTH_SHORT).show()
                } else {
                    val d = devices[which]
                    Cfg.saveCar(this, d.address, d.name)
                    Toast.makeText(this, "Ales: ${d.name}", Toast.LENGTH_SHORT).show()
                    // pornim in "standby": se activeaza singur cand telefonul e conectat la masina
                    startForegroundService(Intent(this, ReceiverService::class.java))
                }
            }
            .show()
    }

    private fun bandName(b: Int) = when (b) { 1 -> "2,4 GHz"; 2 -> "5 GHz"; else -> "automat" }

    /** Banda grupului (5 GHz evita interferenta cu Bluetooth-ul spre masina) si marimea bufferului. */
    private fun chooseNet() {
        val bands = arrayOf("Automat", "2,4 GHz", "5 GHz (recomandat: fără interferențe cu Bluetooth)")
        AlertDialog.Builder(this)
            .setTitle("Bandă Wi-Fi Direct")
            .setSingleChoiceItems(bands, Cfg.band(this)) { d, which ->
                Cfg.saveBand(this, which)
                d.dismiss()
                val opts = intArrayOf(100, 200, 300, 500)
                AlertDialog.Builder(this)
                    .setTitle("Buffer audio (stabilitate vs. întârziere)")
                    .setSingleChoiceItems(opts.map { "$it ms" }.toTypedArray(), opts.indexOf(Cfg.jitterMs(this)).coerceAtLeast(0)) { d2, w ->
                        Cfg.saveJitterMs(this, opts[w])
                        d2.dismiss()
                        Toast.makeText(this, "Se aplică la următoarea pornire (Oprește / Pornește acum)", Toast.LENGTH_LONG).show()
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
            .setTitle("Notificări trimise pe tabletă")
            .setMultiChoiceItems(apps.map { it.second }.toTypedArray(), checked) { _, i, on ->
                if (on) chosen += apps[i].first else chosen -= apps[i].first
            }
            .setPositiveButton("Salvează") { _, _ ->
                Cfg.saveNotifApps(this, chosen)
                if (!notifAccess()) {
                    Toast.makeText(this, "Dă acum acces la notificări pentru TabAudio Rx", Toast.LENGTH_LONG).show()
                    startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                }
            }
            .setNegativeButton("Renunță", null)
            .show()
    }

    @SuppressLint("BatteryLife")
    private fun batteryExempt() {
        val pm = getSystemService(PowerManager::class.java)
        if (pm.isIgnoringBatteryOptimizations(packageName)) {
            Toast.makeText(this, "Deja exceptată", Toast.LENGTH_SHORT).show(); return
        }
        startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
    }
}
