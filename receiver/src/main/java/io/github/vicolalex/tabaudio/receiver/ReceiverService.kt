package io.github.vicolalex.tabaudio.receiver

import android.annotation.SuppressLint
import android.app.Service
import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Base64
import android.util.Log
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedReader
import java.io.DataInputStream
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.io.Writer
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

/**
 * Serviciul de pe telefon.
 *  - "standby": daca e aleasa o masina, asteapta conexiunea Bluetooth cu ea (nimic activ).
 *  - "activ": grup Wi-Fi Direct + server audio (48100) + canal de control (48101) + MediaSession.
 * Butoanele din Tesla (AVRCP) ajung la MediaSession si sunt trimise tabletei pe canalul de
 * control; tableta trimite inapoi titlul, artistul, coperta si starea play/pauza.
 */
class ReceiverService : Service() {

    companion object {
        const val TAG = "TabAudioRx"
        const val ACTION_STOP = "io.github.vicolalex.tabaudio.receiver.STOP"
        const val ACTION_RESUME = "io.github.vicolalex.tabaudio.receiver.RESUME"
        const val ACTION_START_MANUAL = "io.github.vicolalex.tabaudio.receiver.START"
        const val ACTION_CHECK = "io.github.vicolalex.tabaudio.receiver.CHECK"

        @Volatile var running = false
        @Volatile var active = false
        @Volatile var status = "Stopped"
        @Volatile var level = 0
        @Volatile var kbReceived = 0L
        @Volatile var focus = "-"
        @Volatile var autoFix = "-"
        @Volatile var bootInfo = ""
        @Volatile private var autoFixN = 0
        fun noteFix(why: String) {
            autoFixN++
            autoFix = "$autoFixN (last: $why at " + java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(java.util.Date()) + ")"
        }
        @Volatile var lastCmd = "-"
        @Volatile var nowPlaying = "-"
        @Volatile var ctrlConnected = false
        @Volatile var carConnected = false
        /** După „Stop” cu mașina conectată: nu repornim până la următoarea conectare. */
        @Volatile var ignoreCurrentCar = false
        @Volatile var jitterMs = 0
        @Volatile var playRate = 1.0
        @Volatile var codecInfo = "-"
        @Volatile var trackUnderruns = 0
        @Volatile var netStats = "-"
        @Volatile var instance: ReceiverService? = null

        /** Trimite o linie JSON tabletei pe canalul de control (folosit si de NotifService). */
        fun sendJson(line: String): Boolean = instance?.sendLine(line) ?: false
    }

    private val main = Handler(Looper.getMainLooper())
    private lateinit var p2p: WifiP2pManager
    private var channel: WifiP2pManager.Channel? = null
    private lateinit var am: AudioManager
    private var focusReq: AudioFocusRequest? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var session: MediaSession? = null

    private var manualActive = false
    @Volatile private var gen = 0
    private var audioServer: ServerSocket? = null
    private var ctrlServer: ServerSocket? = null
    @Volatile private var client: Socket? = null
    @Volatile private var ctrlClient: Socket? = null
    @Volatile private var ctrlOut: Writer? = null
    @Volatile private var track: AudioTrack? = null
    @Volatile private var playAllowed = false
    private var wifiLock: android.net.wifi.WifiManager.WifiLock? = null
    private val outLock = Any()

    // metadate primite de la tableta
    private var mTitle = ""; private var mArtist = ""; private var mAlbum = ""
    private var mDuration = 0L; private var mArt: Bitmap? = null
    // Starea reala a tabletei (din metadatele primite). AudioTrack-ul ramane pornit si cand
    // tableta e pe pauza (scrie liniste): daca il oprim, telefonul nu mai trimite masinii
    // nici melodia, nici comenzile. Pixelul raporteaza atunci masinii "playing", deci Tesla
    // trimite mereu PAUSE – il tratam ca play/pauza dupa starea reala a tabletei.
    @Volatile private var tabletPlaying = true

    override fun onBind(intent: Intent?): IBinder? = null

    // ======================= ciclu de viata =======================

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                // Cu masina aleasa, "Opreste" inchide doar sesiunea curenta si revine in asteptare:
                // pornirea automata merge in continuare la urmatoarea conectare la masina.
                manualActive = false
                if (running && Cfg.teslaMac(this) != null) {
                    ignoreCurrentCar = true  // ignoram conexiunea curenta pana la urmatoarea
                    evaluate()
                } else stopSelf()
                return START_NOT_STICKY
            }
            ACTION_RESUME -> {
                if (running) main.post { requestFocus() } else stopSelf()
                return START_NOT_STICKY
            }
        }
        if (!running) {
            running = true
            instance = this
            am = getSystemService(AudioManager::class.java)
            p2p = getSystemService(WifiP2pManager::class.java)
            channel = p2p.initialize(this, mainLooper) { setStatus("Wi-Fi Direct unavailable") }
            setupSession()
            startForeground(1, Notif.build(this, "Starting…", null, standby = true), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            registerBluetooth()
        }
        if (intent?.action == ACTION_START_MANUAL) manualActive = true
        if (intent?.action == ACTION_CHECK) checkCarNow()
        evaluate()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        running = false
        instance = null
        try { unregisterReceiver(btReceiver) } catch (_: Exception) {}
        deactivate()
        session?.let { it.isActive = false; it.release() }
        session = null
        status = "Stopped"
        super.onDestroy()
    }

    /** Decide daca trebuie sa fim activi: pornit manual sau masina aleasa e conectata. */
    private fun evaluate() {
        val mac = Cfg.teslaMac(this)
        val want = manualActive || (mac != null && carConnected && !ignoreCurrentCar)
        if (want && !active) activate()
        else if (!want && active) deactivate()
        if (!want) {
            if (mac == null) { stopSelf(); return }
            setStatus("Waiting for ${Cfg.teslaName(this) ?: mac}")
        }
    }

    // ======================= Bluetooth: masina conectata? =======================

    private val btReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            val dev = i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java) ?: return
            val mac = Cfg.teslaMac(this@ReceiverService) ?: return
            if (!dev.address.equals(mac, ignoreCase = true)) return
            when (i.action) {
                BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED -> {
                    val st = i.getIntExtra(BluetoothProfile.EXTRA_STATE, -1)
                    if (st == BluetoothProfile.STATE_CONNECTED) {
                        carConnected = true
                        // dacă eram deja activi (mașina nu a dormit), refacem sesiunea audio după ce
                        // telefonul a mutat sunetul pe Bluetooth: player nou, focus nou, stare „redă” nouă
                        if (active) main.postDelayed({ refreshAudioSession() }, 3000)
                    }
                    if (st == BluetoothProfile.STATE_DISCONNECTED) { carConnected = false; ignoreCurrentCar = false }
                }
                BluetoothDevice.ACTION_ACL_DISCONNECTED -> { carConnected = false; ignoreCurrentCar = false }
            }
            evaluate()
        }
    }

    @SuppressLint("MissingPermission")
    private fun registerBluetooth() {
        val f = IntentFilter().apply {
            addAction(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED)
            addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
        }
        registerReceiver(btReceiver, f, Context.RECEIVER_EXPORTED)
        checkCarNow()
    }

    /** Întreabă sistemul dacă mașina aleasă e conectată acum (A2DP). */
    private fun checkCarNow() {
        val mac = Cfg.teslaMac(this) ?: return
        val adapter: BluetoothAdapter = getSystemService(BluetoothManager::class.java)?.adapter ?: return
        try {
            adapter.getProfileProxy(this, object : BluetoothProfile.ServiceListener {
                override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
                    carConnected = try {
                        proxy.connectedDevices.any { it.address.equals(mac, ignoreCase = true) }
                    } catch (_: SecurityException) { false }
                    adapter.closeProfileProxy(profile, proxy)
                    main.post { if (running) evaluate() }
                }
                override fun onServiceDisconnected(profile: Int) {}
            }, BluetoothProfile.A2DP)
        } catch (e: Exception) {
            Log.w(TAG, "profile proxy", e)
        }
    }

    // ======================= activ / inactiv =======================

    private fun activate() {
        active = true
        val g = ++gen
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "TabAudio:rx").apply { acquire() }
        wifiLock = getSystemService(android.net.wifi.WifiManager::class.java)
            .createWifiLock(android.net.wifi.WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "TabAudio:rx")
            .apply { setReferenceCounted(false); acquire() }
        session?.isActive = true
        createGroup()
        main.postDelayed(groupWatchdog, 30_000)
        startAudioServer(g)
        startUdp(g)
        startCtrlServer(g)
        refreshNotif()
    }

    private fun deactivate() {
        if (!active) return
        active = false
        gen++
        main.removeCallbacks(groupWatchdog)
        try { audioServer?.close() } catch (_: Exception) {}
        try { ctrlServer?.close() } catch (_: Exception) {}
        try { udp?.close() } catch (_: Exception) {}
        try { client?.close() } catch (_: Exception) {}
        try { ctrlClient?.close() } catch (_: Exception) {}
        abandonFocus()
        setPlaying(false)
        session?.isActive = false
        channel?.let { p2p.removeGroup(it, null) }
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        wifiLock?.let { if (it.isHeld) it.release() }
        wifiLock = null
        refreshNotif()
    }

    // ======================= Wi-Fi Direct: telefonul e group owner =======================

    private fun createGroup() {
        val ch = channel ?: return
        setStatus("Creating the Wi-Fi Direct group…")
        p2p.removeGroup(ch, object : WifiP2pManager.ActionListener {
            override fun onSuccess() { main.postDelayed({ doCreateGroup() }, 1000) }
            override fun onFailure(reason: Int) { main.postDelayed({ doCreateGroup() }, 500) }
        })
    }

    @SuppressLint("MissingPermission")
    private fun doCreateGroup() {
        val ch = channel ?: return
        if (!active) return
        val cfg = WifiP2pConfig.Builder()
            .setNetworkName(Cfg.name(this))
            .setPassphrase(Cfg.pass(this))
            .setGroupOperatingBand(
                when (Cfg.band(this)) {
                    1 -> WifiP2pConfig.GROUP_OWNER_BAND_2GHZ
                    2 -> WifiP2pConfig.GROUP_OWNER_BAND_5GHZ
                    else -> WifiP2pConfig.GROUP_OWNER_BAND_AUTO
                }
            )
            .build()
        p2p.createGroup(ch, cfg, object : WifiP2pManager.ActionListener {
            override fun onSuccess() { if (client == null) setStatus("Waiting for the tablet…") }
            override fun onFailure(reason: Int) {
                setStatus("Wi-Fi Direct group error ($reason) – is Wi-Fi on? Retrying…")
                main.postDelayed({ if (active) createGroup() }, 5000)
            }
        })
    }

    private val groupWatchdog = object : Runnable {
        @SuppressLint("MissingPermission")
        override fun run() {
            if (!active) return
            channel?.let { ch -> p2p.requestGroupInfo(ch) { g -> if (g == null && active) createGroup() } }
            main.postDelayed(this, 30_000)
        }
    }

    // ======================= audio (port 48100) =======================

    private fun startAudioServer(g: Int) = thread(name = "rx-audio-srv") {
        try {
            val ss = ServerSocket().apply { reuseAddress = true; bind(InetSocketAddress(Cfg.PORT)) }
            audioServer = ss
            while (active && gen == g) {
                val s = ss.accept()
                thread(name = "rx-audio") {
                    // întâi autentificarea: un străin nu are voie nici măcar să deconecteze tableta
                    val nonce = Auth.server(s, Cfg.pass(this))
                    if (nonce == null || !(active && gen == g)) {
                        authFails++; setStatus("Connection rejected (wrong password) – check the password in Tx")
                        try { s.close() } catch (_: Exception) {}
                        return@thread
                    }
                    expectedSession = Auth.udpSession(Cfg.pass(this), nonce)
                    client?.let { try { it.close() } catch (_: Exception) {} }
                    client = s
                    serveAudio(s)
                }
            }
        } catch (e: Exception) {
            if (active && gen == g) setStatus("Audio server error: ${e.message}")
        }
    }

    // Audio: TCP 48100 doar pentru "sesiune" (antet + heartbeat in ambele sensuri), iar sunetul
    // vine pe UDP 48102 in pachete de 5 ms. Pe Wi-Fi, TCP-ul se poate bloca secunde dupa pierderi
    // (retransmisii cu asteptare dubla); la UDP un pachet pierdut inseamna doar 5 ms de liniste.

    private val jitter = Jitter()
    @Volatile private var opusMode = false
    @Volatile private var opusOffsets = false
    @Volatile private var lastArrival = 0L
    @Volatile private var maxGapWin = 0
    private var lastBytes = 0L
    private var sessStart = 0L
    @Volatile private var sessStartNs = 0L
    @Volatile private var decoder: OpusDec? = null
    private var udp: java.net.DatagramSocket? = null

    private fun startUdp(g: Int) = thread(name = "rx-udp") {
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_AUDIO)
        // Firul UDP nu are voie să moară: înainte, un pachet mai mare de 2 KB (Opus cu 5 copii
        // pe pasaje complexe) era trunchiat, parsarea arunca excepție și firul se oprea ->
        // sesiunea TCP rămânea vie, dar sunetul nu mai venea până la Oprește/Pornește.
        val buf = ByteArray(65536)
        val pkt = java.net.DatagramPacket(buf, buf.size)
        while (active && gen == g) {
            val ds = try {
                java.net.DatagramSocket(null).apply {
                    reuseAddress = true
                    receiveBufferSize = 512 * 1024
                    bind(InetSocketAddress(Cfg.UDP_PORT))
                }
            } catch (e: Exception) {
                Log.w(TAG, "udp bind", e); Thread.sleep(1000); continue
            }
            udp = ds
            try {
                while (active && gen == g) {
                    pkt.setLength(buf.size)
                    ds.receive(pkt)
                    try { handleUdp(buf, pkt.length) } catch (e: Exception) { badPackets++ }
                }
            } catch (e: Exception) {
                if (active && gen == g) { Log.w(TAG, "udp", e); noteFix("UDP restarted") }
            } finally {
                try { ds.close() } catch (_: Exception) {}
            }
        }
    }

    @Volatile private var badPackets = 0L

    @Volatile private var expectedSession = 0
    @Volatile private var authFails = 0

    private fun handleUdp(buf: ByteArray, length: Int) {
        if (length < 9) return
        val bb = java.nio.ByteBuffer.wrap(buf, 0, length)
        val session = bb.int
        if (session != expectedSession) { badPackets++; return }   // pachete străine / sesiune veche
        val seq = bb.int
        if (opusMode) {
            // TAB3: [nr]([len][cadru seq-i])...   TAB4: [nr]([offset][len][cadru seq-offset])...
            val n = bb.get().toInt()
            for (i in 0 until n) {
                if (opusOffsets && bb.remaining() < 1) break
                val off = if (opusOffsets) (bb.get().toInt() and 0xff) else i
                if (bb.remaining() < 2) break
                val len = bb.short.toInt() and 0xffff
                if (len > bb.remaining()) break
                val f = ByteArray(len); bb.get(f)
                jitter.put(session, seq - off, f, primary = off == 0)
            }
        } else {
            val data = ByteArray(length - 8)
            bb.get(data)
            jitter.put(session, seq, data)
        }
        val nowNs = System.nanoTime()
        if (lastArrival != 0L) {
            val gap = ((nowNs - lastArrival) / 1_000_000).toInt()
            if (gap > maxGapWin) maxGapWin = gap
        }
        lastArrival = nowNs
    }

    private fun serveAudio(s: Socket) {
        var t: AudioTrack? = null
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_AUDIO)
        try {
            s.tcpNoDelay = true
            s.soTimeout = 10_000
            val inp = DataInputStream(BufferedInputStream(s.getInputStream()))
            val magic = ByteArray(4).also { inp.readFully(it) }
            val proto = String(magic)
            require(proto == "TAB2" || proto == "TAB3" || proto == "TAB4" || proto == "TAB5") { "unknown protocol (update both apps)" }
            val rate = inp.readInt()
            val channels = inp.readShort().toInt()
            val bits = inp.readShort().toInt()
            val opus = proto == "TAB3" || proto == "TAB4" || proto == "TAB5"
            opusOffsets = proto == "TAB4" || proto == "TAB5"
            if (opus) inp.readInt()   // bitrate (informativ)
            val txUptime = if (proto == "TAB5") inp.readInt() else Int.MAX_VALUE
            val dec = if (opus) OpusDec(rate, channels) else null
            decoder = dec
            jitter.reset()
            opusMode = opus
            codecInfo = if (opus) "Opus" else "PCM"
            require(bits == 16 && channels in 1..2 && rate in 8000..96000) { "format invalid" }

            // heartbeat in ambele sensuri: tableta trimite 1 octet/s, noi la fel
            thread(name = "rx-hb-in") {
                try { while (client === s) { if (inp.read() < 0) break } } catch (_: Exception) {}
                try { s.close() } catch (_: Exception) {}
            }
            thread(name = "rx-hb-out") {
                try {
                    val o = s.getOutputStream()
                    while (!s.isClosed && client === s) { o.write(1); o.flush(); Thread.sleep(1000) }
                } catch (_: Exception) {}
                if (client === s) try { s.close() } catch (_: Exception) {}
            }

            val chMask = if (channels == 2) AudioFormat.CHANNEL_OUT_STEREO else AudioFormat.CHANNEL_OUT_MONO
            val frame = channels * 2
            val minBuf = AudioTrack.getMinBufferSize(rate, chMask, AudioFormat.ENCODING_PCM_16BIT)
            t = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder().setSampleRate(rate).setChannelMask(chMask)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build()
                )
                // rezerva proprie a playerului ≈ toata tinta: o intarziere a firului nostru nu mai golește redarea
                .setBufferSizeInBytes(maxOf(minBuf * 2, rate * frame * Cfg.jitterMs(this) / 1000))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
            jitter.reset()
            jitter.bytes = 0
            sessStart = System.currentTimeMillis()
            sessStartNs = System.nanoTime()
            bootInfo = ""
            track = t
            main.post { requestFocus(); setPlaying(true) }
            setStatus("Tablet connected – playing")

            // Paznic din afara buclei: dacă playerul nu mai avansează, write() rămâne blocat
            // (nimic nu se mai actualizează în buclă). Îl deblocăm și refacem sesiunea.
            val tw = t
            thread(name = "rx-watchdog") {
                var last = -1L; var still = 0
                while (client === s && !s.isClosed) {
                    try { Thread.sleep(1000) } catch (_: Exception) { break }
                    val h = try { tw.playbackHeadPosition.toLong() and 0xffffffffL } catch (_: Exception) { break }
                    val udpAge = (System.nanoTime() - lastArrival) / 1_000_000
                    val gotAudio = lastArrival > sessStartNs   // fără sunet încă = tableta abia pornește captura
                    if (gotAudio && udpAge > 3000 && still == 2) {
                        // nu mai vine sunet pe UDP: refacem și socketul UDP
                        try { udp?.close() } catch (_: Exception) {}
                    }
                    if (playAllowed && gotAudio && h == last) {
                        if (++still == 2) try { tw.play() } catch (_: Exception) {}
                        if (still >= 4) {
                            Log.w(TAG, "player stuck (state=${tw.playState}), restarting session")
                            setStatus("Player stuck – reconnecting")
                            noteFix("player stuck")
                            try { s.close() } catch (_: Exception) {}
                            try { tw.pause(); tw.flush() } catch (_: Exception) {}
                            break
                        }
                    } else still = 0
                    last = h
                }
            }

            val pktMs = if (dec != null) 20 else 5
            val pktBytes = rate * frame * pktMs / 1000
            val silence = ByteArray(pktBytes)
            val baseTargetMs = Cfg.jitterMs(this)
            // tableta abia pornită (procesor încărcat ~1 min): buffer dublu în primele 60 s,
            // apoi ritmul adaptiv coboară încet (neauzit) la ținta normală
            val warm = txUptime < 300
            var targetMs = if (warm) maxOf(baseTargetMs * 2, 1000) else baseTargetMs
            var target = targetMs / pktMs                 // pachete strânse înainte de redare
            if (warm) bootInfo = "tablet up for ${txUptime} s: ${targetMs} ms buffer for the first 60 s"
            // Bufferul REAL = pachetele din jitter + ce e deja scris în AudioTrack și încă neredat.
            // (Versiunea anterioară se uita doar la jitter: AudioTrack își "înghițea" pachetele,
            // jitter-ul părea gol, iar noi opream scrierea degeaba -> goluri.)
            var framesWritten = 0L
            fun queuedMs(): Int {
                val head = t.playbackHeadPosition.toLong() and 0xffffffffL
                return ((framesWritten - head).coerceAtLeast(0) * 1000 / rate).toInt()
            }
            val window = 3000 / pktMs
            var winMin = Int.MAX_VALUE
            var winCount = 0
            // Ritm adaptiv (max ±2%): ține bufferul total în jurul țintei, compensând diferența de ceas.
            var sumBuf = 0L
            var cntBuf = 0
            var rateAdj = 1.0
            var lastGood: ByteArray? = null
            var lossRun = 0
            val pcmQ = ArrayDeque<ByteArray>()
            var pendingPkt: ByteArray? = null
            var rateT = System.currentTimeMillis()
            // pachet pierdut: repetăm de max 2 ori ultimul cadru bun, apoi liniște
            fun conceal(last: ByteArray?, sil: ByteArray): ByteArray = if (lossRun < 2) last ?: sil else sil
            var primed = false
            var inGap = false
            var lvl = 0
            var lvlT = System.currentTimeMillis()
            var wasAllowed = true
            var lastHead = -1L
            var stallSec = 0
            while (active && client === s && !s.isClosed) {
                if (!playAllowed) {               // apel / alt player: nu acumulăm
                    jitter.reset(); primed = false; wasAllowed = false
                    pcmQ.clear(); pendingPkt = null
                    Thread.sleep(20); continue
                }
                if (!wasAllowed) { framesWritten = 0; wasAllowed = true }   // AudioTrack a fost golit (flush)
                // Opus: decodarea nu blochează niciodată bucla; PCM-ul decodat intră în pcmQ.
                if (dec != null) try { dec.drain { pcmQ.addLast(it) } } catch (_: Exception) {}
                val buffered = jitter.buffered()
                val qMs = queuedMs()
                val totalMs = buffered * pktMs + pcmQ.size * pktMs + qMs
                jitterMs = totalMs
                if (!primed) {
                    if (buffered >= target / 2) { primed = true; inGap = false; winMin = Int.MAX_VALUE; winCount = 0 }
                    else { Thread.sleep(pktMs.toLong()); continue }
                }

                // ---- următorul cadru PCM de scris (sau null = încă nimic) ----
                var d: ByteArray? = null
                if (dec != null) {
                    if (pcmQ.isEmpty()) {
                        if (pendingPkt == null && buffered > 0) {
                            val raw = jitter.take()
                            if (raw == null) d = conceal(lastGood, silence).also { lossRun++ }   // pachet pierdut
                            else pendingPkt = raw
                        }
                        pendingPkt?.let { pk ->
                            if (try { dec.submit(pk) } catch (_: Exception) { true }) pendingPkt = null
                        }
                        if (d == null) try { dec.drain { pcmQ.addLast(it) } } catch (_: Exception) {}
                    }
                    if (d == null) d = pcmQ.removeFirstOrNull()
                } else if (buffered > 0) {
                    d = jitter.take() ?: conceal(lastGood, silence).also { lossRun++ }
                }

                if (d == null) {
                    // mai e sunet în player / se decodează: dormim proporțional (înainte 2 ms fix = ~500 treziri/s)
                    if (qMs > 10 || pendingPkt != null) { Thread.sleep(if (pendingPkt != null) 2L else (qMs / 4).coerceIn(2, 20).toLong()); continue }
                    if (buffered == 0 && pcmQ.isEmpty()) {
                        if (!inGap) { jitter.underruns++; inGap = true }   // gol real
                        primed = false
                    } else Thread.sleep(1)
                    continue
                }
                if (lossRun > 0 && d !== lastGood && d !== silence) lossRun = 0
                if (d !== silence) lastGood = d

                if (totalMs < winMin) winMin = totalMs
                sumBuf += totalMs; cntBuf++
                val nowR = System.currentTimeMillis()
                if (nowR - rateT >= 1000) {                    // la ~1 s
                    if (warm && targetMs != baseTargetMs && nowR - sessStart > 60_000) {
                        targetMs = baseTargetMs; target = targetMs / pktMs
                    }
                    val avg = sumBuf.toDouble() / cntBuf.coerceAtLeast(1)
                    val err = ((avg - targetMs) / targetMs).coerceIn(-1.0, 1.0)
                    val want = 1.0 + err * 0.02                // max ±2%
                    rateAdj = rateAdj * 0.7 + want * 0.3
                    try { t.playbackRate = (rate * rateAdj).toInt() } catch (_: Exception) {}
                    playRate = rateAdj
                    trackUnderruns = try { t.underrunCount } catch (_: Exception) { -1 }
                    // redarea blocată (scriem, dar playerul nu avansează 3 s): refacem sesiunea,
                    // tableta se reconectează singură în ~1-2 s (ca un Oprește/Pornește)
                    val head = t.playbackHeadPosition.toLong() and 0xffffffffL
                    if (playAllowed && head == lastHead) {
                        if (++stallSec >= 3) {
                            Log.w(TAG, "playback stalled (state=${t.playState}), restarting session")
                            setStatus("Playback stalled – reconnecting")
                            noteFix("playback stalled")
                            try { s.close() } catch (_: Exception) {}
                        } else if (t.playState != AudioTrack.PLAYSTATE_PLAYING) try { t.play() } catch (_: Exception) {}
                    } else stallSec = 0
                    lastHead = head
                    sumBuf = 0; cntBuf = 0; rateT = nowR
                    // după o întrerupere lungă: dacă 3 s la rând am fost mult peste țintă, tăiem o dată
                    if (++winCount >= 3) {
                        // surplusul obișnuit după o pauză Wi-Fi îl consumă ritmul adaptiv (+2% ≈ 300 ms în 15 s);
                        // tăiem doar dacă rămânem cu peste 1 s în plus (altfel tăietura s-ar auzi degeaba)
                        val extraMs = winMin - targetMs
                        if (extraMs > 1000) jitter.skipTo(minOf((extraMs - targetMs / 2) / pktMs, buffered - 1).coerceAtLeast(0))
                        winMin = Int.MAX_VALUE; winCount = 0
                    }
                }
                var i = 0
                while (i + 1 < d.size) {
                    val v = (d[i].toInt() and 0xff) or (d[i + 1].toInt() shl 8)
                    val a = if (v < 0) -v else v
                    if (a > lvl) lvl = a
                    i += 2
                }
                val now = System.currentTimeMillis()
                if (now - lvlT >= 1000) {
                    level = lvl * 100 / 32768; lvl = 0; lvlT = now
                    kbReceived = jitter.bytes / 1024
                    val rate = (jitter.bytes - lastBytes) / 1024; lastBytes = jitter.bytes
                    val secs = ((System.currentTimeMillis() - sessStart) / 1000).coerceAtLeast(1)
                    netStats = jitter.stats() + "\nReceiving: $rate KB/s, avg ${jitter.bytes / 1024 / secs} KB/s (${if (dec != null) "Opus ~20" else "PCM 187.5"}), max gap: $maxGapWin ms" + (if (badPackets > 0) ", invalid packets: $badPackets" else "")
                    maxGapWin = 0
                }
                val w = t.write(d, 0, d.size)     // blocant: dă ritmul redării
                if (w > 0) framesWritten += w / frame
                else if (w < 0) {
                    // playerul a murit (ex. după un apel Bluetooth, sistemul refăcuse ruta audio):
                    // scrierile eșuează instant, datele „curg” dar nu se aude nimic -> sesiune nouă
                    Log.w(TAG, "AudioTrack.write = $w, restarting session")
                    setStatus("Audio player lost ($w) – reconnecting")
                    noteFix("player lost $w")
                    try { s.close() } catch (_: Exception) {}
                }
            }
        } catch (e: Exception) {
            Log.i(TAG, "audio terminat: ${e.message}")
            if (e.message?.contains("protocol") == true) setStatus(e.message!!)
        } finally {
            try { s.close() } catch (_: Exception) {}
            if (track === t) track = null
            t?.let { try { it.pause(); it.flush(); it.release() } catch (_: Exception) {} }
            decoder?.let { d -> decoder = null; d.release() }
            if (client === s) {
                client = null
                main.post { abandonFocus(); setPlaying(false) }
                if (active) setStatus("Waiting for the tablet…")
            }
        }
    }

    // ======================= control (port 48101): comenzi + metadate =======================

    private fun startCtrlServer(g: Int) = thread(name = "rx-ctrl-srv") {
        try {
            val ss = ServerSocket().apply { reuseAddress = true; bind(InetSocketAddress(Cfg.CTRL_PORT)) }
            ctrlServer = ss
            while (active && gen == g) {
                val s = ss.accept()
                thread(name = "rx-ctrl") {
                    if (Auth.server(s, Cfg.pass(this)) == null || !(active && gen == g)) {
                        authFails++
                        try { s.close() } catch (_: Exception) {}
                        return@thread
                    }
                    ctrlClient?.let { try { it.close() } catch (_: Exception) {} }
                    ctrlClient = s
                    serveCtrl(s)
                }
            }
        } catch (e: Exception) {
            if (active && gen == g) Log.w(TAG, "ctrl server", e)
        }
    }

    private fun serveCtrl(s: Socket) {
        try {
            s.tcpNoDelay = true
            ctrlOut = OutputStreamWriter(s.getOutputStream(), Charsets.UTF_8)
            ctrlConnected = true
            val r = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.UTF_8))
            while (active && ctrlClient === s) {
                val line = r.readLine() ?: break
                try {
                    val j = JSONObject(line)
                    when (j.optString("t")) {
                        "np" -> onNowPlaying(j)
                        // raspuns scris pe tableta la o notificare de pe telefon
                        "reply" -> {
                            val key = j.optString("key")
                            val ok = NotifService.instance?.reply(key, j.optString("text")) ?: false
                            sendLine(JSONObject().put("t", "reply_ok").put("key", key).put("ok", ok).toString())
                        }
                        // butoanele de apel de pe tabletă
                        "call_cmd" -> NotifService.instance?.callCmd(j.optString("key"), j.optString("cmd"))
                        // pagina de apeluri de pe tabletă
                        "calllog_req" -> thread { sendLine(PhoneData.callLog(this)) }
                        "contacts_req" -> thread { sendLine(PhoneData.contacts(this)) }
                        "dial" -> {
                            val ok = PhoneData.dial(this, j.optString("number"))
                            sendLine(JSONObject().put("t", "dial_ok").put("ok", ok).put("number", j.optString("number")).toString())
                        }
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "json", e)
                }
            }
        } catch (_: Exception) {
        } finally {
            try { s.close() } catch (_: Exception) {}
            if (ctrlClient === s) { ctrlClient = null; ctrlOut = null; ctrlConnected = false }
        }
    }

    private fun sendCtrl(cmd: String): Boolean = sendLine("{\"cmd\":\"$cmd\"}")

    fun sendLine(line: String): Boolean {
        val w = ctrlOut ?: return false
        return try {
            synchronized(outLock) { w.write(line); w.write("\n"); w.flush() }
            true
        } catch (_: Exception) { false }
    }

    /** Metadate de la tableta -> MediaSession (Tesla le afiseaza prin AVRCP). */
    private fun onNowPlaying(j: JSONObject) {
        val art: Bitmap? = j.optString("art", "").takeIf { it.isNotEmpty() }?.let {
            try {
                val b = Base64.decode(it, Base64.DEFAULT)
                BitmapFactory.decodeByteArray(b, 0, b.size)
            } catch (_: Exception) { null }
        }
        val pos = j.optLong("pos", PlaybackState.PLAYBACK_POSITION_UNKNOWN)
        // known=false: tableta nu are acces la sesiuni -> nu stim, presupunem ca reda
        val playing = if (j.optBoolean("known", true)) j.optBoolean("playing", false) else true
        main.post {
            mTitle = j.optString("title", "")
            mArtist = j.optString("artist", "")
            mAlbum = j.optString("album", "")
            mDuration = j.optLong("dur", 0)
            if (j.has("art")) mArt = art            // "art":"" = fara coperta
            tabletPlaying = playing
            nowPlaying = if (mTitle.isEmpty()) "-" else "$mArtist – $mTitle"
            applyMetadata()
            setPlaying(playing, pos)
        }
    }

    // ======================= MediaSession: butoanele din Tesla =======================

    private fun command(cmd: String) {
        // In timpul unui apel (focus pierdut temporar) nu trimitem nimic tabletei
        if (focus.startsWith("LOSS_TRANSIENT")) return
        lastCmd = cmd.uppercase()
        thread { if (!sendCtrl(cmd)) lastCmd = "${cmd.uppercase()} (tablet not connected)" }
    }

    private fun setupSession() {
        val ms = MediaSession(this, "TabAudio")
        ms.setCallback(object : MediaSession.Callback() {
            override fun onPlay() {
                if (!playAllowed) requestFocus()
                tabletPlaying = true
                command("play"); setPlaying(true)
            }
            override fun onPause() = toggleFromCar()
            override fun onStop() = toggleFromCar()
            override fun onSkipToNext() { command("next") }
            override fun onSkipToPrevious() { command("prev") }
        }, main)
        session = ms
        applyMetadata()
        setPlaying(false)
    }

    /** PAUSE din masina: daca tableta e deja pe pauza, inseamna ca vrem play. */
    private fun toggleFromCar() {
        if (tabletPlaying) {
            tabletPlaying = false
            command("pause"); setPlaying(false)
        } else {
            if (!playAllowed) requestFocus()
            tabletPlaying = true
            command("play"); setPlaying(true)
        }
    }

    private fun applyMetadata() {
        val ms = session ?: return
        val b = MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, mTitle.ifEmpty { "Tablet" })
            .putString(MediaMetadata.METADATA_KEY_ARTIST, mArtist.ifEmpty { "TabAudio" })
            .putString(MediaMetadata.METADATA_KEY_ALBUM, mAlbum)
        if (mDuration > 0) b.putLong(MediaMetadata.METADATA_KEY_DURATION, mDuration)
        mArt?.let {
            b.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, it)
            b.putBitmap(MediaMetadata.METADATA_KEY_ART, it)
        }
        ms.setMetadata(b.build())
        refreshNotif()
    }

    private fun setPlaying(playing: Boolean, pos: Long = PlaybackState.PLAYBACK_POSITION_UNKNOWN) {
        val ms = session ?: return
        ms.setPlaybackState(
            PlaybackState.Builder()
                .setActions(
                    PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or
                        PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_STOP or
                        PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS
                )
                .setState(
                    if (playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED,
                    pos, if (playing) 1f else 0f, SystemClock.elapsedRealtime()
                )
                .build()
        )
    }

    private fun refreshAudioSession() {
        if (!active) return
        val c = client ?: return
        Log.i(TAG, "car reconnected: restarting audio session")
        noteFix("car reconnected")
        try { c.close() } catch (_: Exception) {}
    }

    // focus refuzat (ex. apel început înainte de tabletă): reîncercăm la 2 s cât timp tableta e conectată
    private val retryFocus = object : Runnable {
        override fun run() {
            if (!active || client == null || playAllowed) return
            requestFocus()
        }
    }

    // A: dacă alt player ne-a luat focusul, îl reluăm singuri când nu mai cântă nimic altceva
    private val reclaimFocus = object : Runnable {
        override fun run() {
            if (!active || client == null || playAllowed || focus.startsWith("LOSS_TRANSIENT")) return
            if (!am.isMusicActive) requestFocus()
            if (!playAllowed) main.postDelayed(this, 3000)
        }
    }

    // ======================= audio focus: apelurile opresc sunetul tabletei =======================

    private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        when (change) {
            AudioManager.AUDIOFOCUS_GAIN -> {
                focus = "GAIN (playing)"
                playAllowed = true
                track?.play()
                if (client != null) setStatus("Tablet connected – playing")
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {   // apel, asistent vocal etc.
                focus = "LOSS_TRANSIENT (paused)"
                playAllowed = false
                track?.let { it.pause(); it.flush() }
                setStatus("Paused (call in progress)")
            }
            AudioManager.AUDIOFOCUS_LOSS -> {             // alt player a pornit pe telefon
                focus = "LOSS (alt player)"
                playAllowed = false
                track?.let { it.pause(); it.flush() }
                setStatus("Paused (another player) – will resume when it stops")
                main.removeCallbacks(reclaimFocus)
                main.postDelayed(reclaimFocus, 3000)
            }
        }
    }

    private fun requestFocus() {
        val req = focusReq ?: AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            .setOnAudioFocusChangeListener(focusListener, main)
            .setWillPauseWhenDucked(false)
            .setAcceptsDelayedFocusGain(true)   // în timpul unui apel: primim GAIN singuri după apel
            .build().also { focusReq = it }
        when (am.requestAudioFocus(req)) {
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED -> focusListener.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN)
            AudioManager.AUDIOFOCUS_REQUEST_DELAYED -> { focus = "delayed (call in progress)"; setStatus("Paused (call in progress) – resuming after the call") }
            AudioManager.AUDIOFOCUS_REQUEST_FAILED -> {
                focus = "denied"; setStatus("Paused (focus denied) – retrying")
                main.removeCallbacks(retryFocus); main.postDelayed(retryFocus, 2000)
            }
        }
    }

    private fun abandonFocus() {
        playAllowed = false
        focus = "-"
        focusReq?.let { am.abandonAudioFocusRequest(it) }
    }

    // ======================= notificare / status =======================

    private fun refreshNotif() {
        if (running) Notif.update(this, status, if (active) session?.sessionToken else null, standby = !active)
    }

    private fun setStatus(s: String) {
        if (status == s) return
        status = s
        main.post { refreshNotif() }
    }
}
