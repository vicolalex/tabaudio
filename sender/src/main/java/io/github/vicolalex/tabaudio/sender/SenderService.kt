package io.github.vicolalex.tabaudio.sender

import android.Manifest
import android.annotation.SuppressLint
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioManager
import android.media.AudioRecord
import android.view.KeyEvent
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import java.io.DataOutputStream
import java.io.IOException
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class SenderService : Service() {

    companion object {
        const val TAG = "TabAudioTx"
        const val EXTRA_CODE = "code"
        const val EXTRA_DATA = "data"
        const val ACTION_STOP = "io.github.vicolalex.tabaudio.sender.STOP"
        const val EXTRA_FROM_BOOT = "from_boot"

        @Volatile var running = false
        @Volatile var status = "Stopped"
        @Volatile var navCaptured = false
        @Volatile var bytesSent = 0L
        @Volatile var lastP2pError: String? = null
        @Volatile var captureStats = "-"
        @Volatile var level = 0   // nivel maxim al sunetului captat in ultima secunda, 0-100

        fun peak(buf: ByteArray, n: Int): Int {
            var m = 0
            var i = 0
            while (i + 1 < n) {
                val v = (buf[i].toInt() and 0xff) or (buf[i + 1].toInt() shl 8)
                val a = if (v < 0) -v else v
                if (a > m) m = a
                i += 2
            }
            return m * 100 / 32768
        }

        fun p2pReason(r: Int) = when (r) {
            WifiP2pManager.ERROR -> "ERROR (permissions/location?)"
            WifiP2pManager.P2P_UNSUPPORTED -> "P2P nesuportat"
            WifiP2pManager.BUSY -> "BUSY"
            WifiP2pManager.NO_SERVICE_REQUESTS -> "NO_SERVICE_REQUESTS"
            else -> "cod $r"
        }
    }

    private val main = Handler(Looper.getMainLooper())
    private var projection: MediaProjection? = null
    private lateinit var p2p: WifiP2pManager
    private var channel: WifiP2pManager.Channel? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: android.net.wifi.WifiManager.WifiLock? = null

    @Volatile private var stopping = false
    @Volatile private var sock: Socket? = null
    @Volatile private var out: OutputStream? = null
    private var mediaLink: MediaLink? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (running) return START_NOT_STICKY

        running = true
        stopping = false
        bytesSent = 0
        p2p = getSystemService(WifiP2pManager::class.java)
        channel = p2p.initialize(this, mainLooper, null)
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "TabAudio:tx").apply { acquire() }
        mediaLink = MediaLink(this, main).also { it.start() }
        // volumul media la 100% (si prin adb, la pornirea capturii – vezi AdbCapture)
        try {
            val am = getSystemService(AudioManager::class.java)
            am.setStreamVolume(AudioManager.STREAM_MUSIC, am.getStreamMaxVolume(AudioManager.STREAM_MUSIC), 0)
        } catch (e: Exception) {
            Log.w(TAG, "volum", e)
        }
        // fara economisire de energie pe Wi-Fi: mai putine "sughituri" in fluxul audio
        wifiLock = getSystemService(android.net.wifi.WifiManager::class.java)
            .createWifiLock(android.net.wifi.WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "TabAudio:tx")
            .apply { setReferenceCounted(false); acquire() }

        if (Cfg.adbMode(this)) {
            // Captura prin adb local: nu e nevoie de MediaProjection, deci nici de dialog.
            startForeground(1, Notif.build(this, "Starting capture via adb…"),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            startAdbCapture(intent?.getBooleanExtra(EXTRA_FROM_BOOT, false) == true)
            startNetwork()
            return START_NOT_STICKY
        }

        val code = intent?.getIntExtra(EXTRA_CODE, 0) ?: 0
        val data: Intent? = if (Build.VERSION.SDK_INT >= 33) {
            intent?.getParcelableExtra(EXTRA_DATA, Intent::class.java)
        } else {
            @Suppress("DEPRECATION") intent?.getParcelableExtra(EXTRA_DATA)
        }

        // startForeground TREBUIE apelat inainte de getMediaProjection (Android 14+)
        var type = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        if (Build.VERSION.SDK_INT >= 30 &&
            checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        ) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        startForeground(1, Notif.build(this, "Starting…"), type)

        if (data == null) {
            status = "Missing MediaProjection token"
            stopSelf(); return START_NOT_STICKY
        }
        val mp = try {
            getSystemService(MediaProjectionManager::class.java).getMediaProjection(code, data)
        } catch (e: Exception) {
            Log.e(TAG, "getMediaProjection", e); null
        }
        if (mp == null) {
            status = "Capture denied"
            stopSelf(); return START_NOT_STICKY
        }
        projection = mp
        mp.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                status = "Capture stopped by the system"
                stopSelf()
            }
        }, main)

        startCapture(mp)
        startNetwork()
        return START_NOT_STICKY
    }

    // ---------------- captura prin adb local (scrcpy-server) ----------------

    private fun startAdbCapture(fromBoot: Boolean) = thread(name = "tx-adb") {
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_AUDIO)
        if (fromBoot) {
            AdbCapture.lastLog = "waiting 20 s for adbd to start…"
            Thread.sleep(20_000)
        }
        var first = true
        while (!stopping) {
            val ok = AdbCapture.run(
                this, if (first && fromBoot) 24 else 6, { stopping },
                { Log.i(TAG, it) }, { b, n -> pushAudio(b, n) }
            )
            first = false
            if (stopping) break
            if (!ok) Thread.sleep(10_000) else Thread.sleep(2_000)  // repornim captura
        }
    }

    private var lvlAcc = 0
    private var lvlT = 0L

    /** Trimite PCM catre telefon (daca suntem conectati) si actualizeaza nivelul. */
    // Sunetul pleaca pe UDP in pachete de 5 ms: [sesiune int][secventa int][960 octeti PCM].
    // Pe Wi-Fi, TCP se poate bloca secunde dupa pierderi; UDP pierde doar pachetul (5 ms).
    private val pktBytes = Cfg.RATE * Cfg.CHANNELS * 2 * 5 / 1000
    private val pending = ByteArray(pktBytes)
    private var pendingLen = 0
    private val packet = ByteArray(8 + pktBytes)
    private var udp: java.net.DatagramSocket? = null
    private val goAddr by lazy { java.net.InetAddress.getByName(Cfg.GO_IP) }
    @Volatile private var session = 0
    private var seq = 0

    private var capBytes = 0L
    private var capTotal = 0L
    private var capStart = 0L
    private var capGapMax = 0L
    private var capLast = 0L

    private fun pushAudio(buf: ByteArray, n: Int) {
        lvlAcc = maxOf(lvlAcc, peak(buf, n))
        val now = System.currentTimeMillis()
        if (capLast != 0L) capGapMax = maxOf(capGapMax, now - capLast)
        capLast = now
        capBytes += n
        if (capStart == 0L) capStart = now
        capTotal += n
        if (now - lvlT >= 1000) {
            level = lvlAcc; lvlAcc = 0
            val secs = ((now - capStart) / 1000).coerceAtLeast(1)
            captureStats = "${capBytes / 1024 * 1000 / (now - lvlT).coerceAtLeast(1)} KB/s, avg ${capTotal / 1024 / secs} KB/s (normal 187.5), max gap: $capGapMax ms"
            capBytes = 0; capGapMax = 0
            lvlT = now
        }
        if (out == null) { pendingLen = 0; opusLen = 0; return }
        val e = enc
        if (e != null) { pushOpus(e, buf, n); return }
        var off = 0
        while (off < n) {
            val k = minOf(n - off, pktBytes - pendingLen)
            System.arraycopy(buf, off, pending, pendingLen, k)
            pendingLen += k; off += k
            if (pendingLen == pktBytes) { sendPacket(); pendingLen = 0 }
        }
    }

    // ---- Opus: cadre de 20 ms, fiecare pachet UDP poarta si ultimele 2 cadre (redundanta) ----
    @Volatile private var enc: OpusEnc? = null
    private val opusFrame = ByteArray(OpusEnc.FRAME_BYTES)
    private var opusLen = 0
    private val history = ArrayDeque<ByteArray>()   // cele mai noi cadre Opus, primul = cel mai nou

    private fun pushOpus(e: OpusEnc, buf: ByteArray, n: Int) {
        var off = 0
        while (off < n) {
            val k = minOf(n - off, opusFrame.size - opusLen)
            System.arraycopy(buf, off, opusFrame, opusLen, k)
            opusLen += k; off += k
            if (opusLen == opusFrame.size) {
                opusLen = 0
                try { e.encode(opusFrame) { pkt -> sendOpus(pkt) } } catch (_: Exception) {}
            }
        }
    }

    // Copiile nu mai sunt doar ale cadrelor imediat anterioare, ci "împrăștiate" în timp:
    // fiecare pachet poartă cadrul curent + cadrele de acum 2, 6, 12 și 24 de pachete.
    // O cădere Wi-Fi de până la 24 de cadre (480 ms) se reface complet, cu aceeași lățime de bandă.
    private val offsets = intArrayOf(0, 2, 6, 12, 24)

    /** [sesiune][secventa][nr] apoi pentru fiecare copie: [offset][len16][cadru seq-offset] */
    private fun sendOpus(frame: ByteArray) {
        history.addFirst(frame)
        while (history.size > 25) history.removeLast()
        val parts = offsets.filter { it < history.size }
        val size = 9 + parts.sumOf { 3 + history[it].size }
        val bb = java.nio.ByteBuffer.allocate(size)
        bb.putInt(session).putInt(seq++).put(parts.size.toByte())
        for (o in parts) { val f = history[o]; bb.put(o.toByte()); bb.putShort(f.size.toShort()); bb.put(f) }
        try {
            val ds = udp ?: java.net.DatagramSocket().also { it.sendBufferSize = 256 * 1024; udp = it }
            ds.send(java.net.DatagramPacket(bb.array(), size, goAddr, Cfg.UDP_PORT))
            bytesSent += frame.size
            udpFails = 0
        } catch (_: Exception) {
            // erori repetate (ex. interfața Wi-Fi Direct refăcută): socket nou
            if (++udpFails >= 25) { udpFails = 0; try { udp?.close() } catch (_: Exception) {}; udp = null }
        }
    }
    private var udpFails = 0

    private fun sendPacket() {
        val bb = java.nio.ByteBuffer.wrap(packet)
        bb.putInt(session).putInt(seq++)
        System.arraycopy(pending, 0, packet, 8, pktBytes)
        try {
            val ds = udp ?: java.net.DatagramSocket().also { it.sendBufferSize = 256 * 1024; udp = it }
            ds.send(java.net.DatagramPacket(packet, packet.size, goAddr, Cfg.UDP_PORT))
            bytesSent += pktBytes
        } catch (_: Exception) {
            // pachet pierdut; nu e grav
        }
    }

    // ---------------- captura audio ----------------

    @SuppressLint("MissingPermission")
    private fun buildRecord(mp: MediaProjection): AudioRecord {
        val fmt = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(Cfg.RATE)
            .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
            .build()
        val minBuf = AudioRecord.getMinBufferSize(
            Cfg.RATE, AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_16BIT
        )
        // Incercam intai si cu indicatiile de navigatie (Waze); daca sistemul refuza, fara ele.
        for (withNav in listOf(true, false)) {
            try {
                val b = AudioPlaybackCaptureConfiguration.Builder(mp)
                    .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                    .addMatchingUsage(AudioAttributes.USAGE_GAME)
                    .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                if (withNav) b.addMatchingUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                val r = AudioRecord.Builder()
                    .setAudioFormat(fmt)
                    .setBufferSizeInBytes(maxOf(minBuf * 4, Cfg.CHUNK * 10))
                    .setAudioPlaybackCaptureConfig(b.build())
                    .build()
                if (r.state == AudioRecord.STATE_INITIALIZED) {
                    navCaptured = withNav
                    return r
                }
                r.release()
            } catch (e: Exception) {
                Log.w(TAG, "AudioRecord withNav=$withNav", e)
            }
        }
        throw IllegalStateException("Cannot create AudioRecord (RECORD_AUDIO permission?)")
    }

    private fun startCapture(mp: MediaProjection) = thread(name = "tx-capture") {
        val rec = try {
            buildRecord(mp)
        } catch (e: Exception) {
            status = e.message ?: "Capture error"
            main.post { stopSelf() }
            return@thread
        }
        rec.startRecording()
        val buf = ByteArray(Cfg.CHUNK)
        while (!stopping) {
            val n = rec.read(buf, 0, buf.size)
            if (n <= 0) {
                if (n < 0) Thread.sleep(20)
                continue
            }
            pushAudio(buf, n)
        }
        try { rec.stop() } catch (_: Exception) {}
        rec.release()
    }

    // ---------------- retea (Wi-Fi Direct + TCP) ----------------

    private fun p2pCall(f: (WifiP2pManager.ActionListener) -> Unit): Int {
        val l = CountDownLatch(1)
        var res = -1
        f(object : WifiP2pManager.ActionListener {
            override fun onSuccess() { res = -1; l.countDown() }
            override fun onFailure(reason: Int) { res = reason; l.countDown() }
        })
        l.await(3, TimeUnit.SECONDS)
        return res
    }

    /**
     * Cere intrarea in grupul telefonului. Cu reset=true curata intai orice stare veche
     * (grup/conectare ramasa de la drumul anterior). Nu asteptam confirmarea: pe Screenmate
     * starea P2P raportata nu e de incredere, asa ca verificam direct cu socketul.
     */
    @SuppressLint("MissingPermission")
    private fun joinGroup(reset: Boolean) {
        val ch = channel ?: return
        if (reset) {
            p2pCall { p2p.cancelConnect(ch, it) }
            p2pCall { p2p.removeGroup(ch, it) }
            Thread.sleep(500)
        }
        val cfg = WifiP2pConfig.Builder()
            .setNetworkName(Cfg.name(this))
            .setPassphrase(Cfg.pass(this))
            .build()
        val r = p2pCall { p2p.connect(ch, cfg, it) }
        if (r >= 0) {
            Log.w(TAG, "p2p connect fail $r")
            lastP2pError = p2pReason(r)
        }
    }

    /** Conexiunea TCP catre telefon: `tries` incercari, ~2 s fiecare (fara retea esueaza instant). */
    private fun openSocket(tries: Int): Socket? {
        for (i in 0 until tries) {
            if (stopping) return null
            val s = Socket()
            try {
                s.tcpNoDelay = true
                s.sendBufferSize = 64 * 1024
                s.connect(InetSocketAddress(Cfg.GO_IP, Cfg.PORT), 1500)
                return s
            } catch (_: Exception) {
                try { s.close() } catch (_: Exception) {}
                Thread.sleep(if (i == tries - 1) 0L else 1000L)
            }
        }
        return null
    }

    private fun startNetwork() = thread(name = "tx-net") {
        var attempt = 0
        while (!stopping) {
            // fără parola telefonului nu are rost să încercăm (Wi-Fi Direct cere min. 8 caractere)
            if (Cfg.pass(this).length < 8) {
                setStatus("Enter the password from TabAudio Rx")
                Thread.sleep(2000); continue
            }
            // poate suntem deja legati (sau tocmai s-a format grupul)
            var s = openSocket(2)
            if (s == null) {
                setStatus("Looking for the phone (Wi-Fi Direct)…")
                // la fiecare a doua incercare curatam starea veche de Wi-Fi Direct
                joinGroup(reset = attempt % 2 == 1)
                attempt++
                s = openSocket(10)             // ~10–25 s pentru asociere + DHCP
                if (s == null) continue
            }
            attempt = 0
            try {
                val nonce = try { Auth.client(s, Cfg.pass(this)) } catch (e: Exception) {
                    setStatus("Phone rejected the connection: ${e.message ?: "wrong password?"}")
                    try { s.close() } catch (_: Exception) {}
                    Thread.sleep(3000); continue
                }
                val dos = DataOutputStream(s.getOutputStream())
                // TAB3 = Opus (+ bitrate), TAB2 = PCM brut
                val opus = Cfg.opus(this) && try {
                    enc = OpusEnc(Cfg.OPUS_BITRATE); true
                } catch (e: Exception) { Log.w(TAG, "opus indisponibil", e); false }
                history.clear(); opusLen = 0
                // TAB5 = TAB4 + secunde de la pornirea tabletei (Rx ține buffer mai mare la pornire)
                dos.writeBytes(if (opus) "TAB5" else "TAB2")
                dos.writeInt(Cfg.RATE)
                dos.writeShort(Cfg.CHANNELS)
                dos.writeShort(16)
                if (opus) dos.writeInt(Cfg.OPUS_BITRATE)
                if (opus) dos.writeInt((android.os.SystemClock.elapsedRealtime() / 1000).toInt())
                dos.flush()
                s.soTimeout = 5000
                session = Auth.udpSession(Cfg.pass(this), nonce)
                seq = 0
                sock = s
                out = s.getOutputStream()
                lastP2pError = null
                setStatus("Connected – streaming")
                // Telefonul trimite un octet pe secunda; daca nu mai vine nimic, conexiunea e moarta.
                val inp = s.getInputStream()
                val o = s.getOutputStream()
                var lastHb = 0L
                while (!stopping && sock === s) {
                    if (inp.read() < 0) throw IOException("closed by the phone")
                    val now = System.currentTimeMillis()
                    if (now - lastHb >= 1000) { o.write(1); o.flush(); lastHb = now }   // heartbeat spre telefon
                }
            } catch (e: SocketTimeoutException) {
                if (sock === s) dropConnection("timeout heartbeat")
            } catch (e: Exception) {
                if (sock === s) dropConnection(e.message ?: "error")
            } finally {
                try { s.close() } catch (_: Exception) {}
            }
            if (!stopping) Thread.sleep(500)
        }
    }

    @Synchronized
    private fun dropConnection(why: String) {
        Log.i(TAG, "drop: $why")
        out = null
        enc?.let { e -> enc = null; thread { Thread.sleep(100); e.release() } }
        try { sock?.close() } catch (_: Exception) {}
        sock = null
    }

    private fun setStatus(s: String) {
        if (status == s) return
        status = s
        main.post { if (running) Notif.update(this, s) }
    }

    override fun onDestroy() {
        mediaLink?.stop()
        mediaLink = null
        stopping = true
        running = false
        dropConnection("stop")
        try { projection?.stop() } catch (_: Exception) {}
        projection = null
        channel?.let { p2p.removeGroup(it, null) }
        wakeLock?.let { if (it.isHeld) it.release() }
        wifiLock?.let { if (it.isHeld) it.release() }
        try { udp?.close() } catch (_: Exception) {}
        if (!status.startsWith("Capture") && !status.startsWith("Cannot")) status = "Stopped"
        super.onDestroy()
    }
}
