package io.github.vicolalex.tabaudio.receiver

import android.media.MediaCodec
import android.media.MediaFormat
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Decoder Opus (MediaCodec): un pachet de 20 ms -> PCM 16-bit. */
class OpusDec(rate: Int, channels: Int) {
    private val codec: MediaCodec = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_AUDIO_OPUS)
    private val info = MediaCodec.BufferInfo()
    private var pts = 0L

    init {
        val preSkip = 312
        // antetul standard "OpusHead" (RFC 7845) + intarzierea codecului + preroll, in ns
        val head = ByteBuffer.allocate(19).order(ByteOrder.LITTLE_ENDIAN)
            .put("OpusHead".toByteArray()).put(1).put(channels.toByte())
            .putShort(preSkip.toShort()).putInt(rate).putShort(0).put(0)
        val delay = ByteBuffer.allocate(8).order(ByteOrder.nativeOrder())
            .putLong(preSkip * 1_000_000_000L / 48000)
        val preroll = ByteBuffer.allocate(8).order(ByteOrder.nativeOrder()).putLong(80_000_000L)
        val f = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_OPUS, rate, channels)
        f.setByteBuffer("csd-0", ByteBuffer.wrap(head.array()))
        f.setByteBuffer("csd-1", ByteBuffer.wrap(delay.array()))
        f.setByteBuffer("csd-2", ByteBuffer.wrap(preroll.array()))
        codec.configure(f, null, null, 0)
        codec.start()
    }

    /** Nu blochează: false dacă decodorul nu are acum buffer de intrare liber. */
    fun submit(pkt: ByteArray): Boolean {
        val idx = codec.dequeueInputBuffer(0)
        if (idx < 0) return false
        val b = codec.getInputBuffer(idx)!!
        b.clear()
        b.put(pkt)
        codec.queueInputBuffer(idx, 0, pkt.size, pts, 0)
        pts += 20_000
        return true
    }

    /** Nu blochează: scoate tot PCM-ul deja decodat. */
    fun drain(out: (ByteArray) -> Unit) {
        while (true) {
            val o = codec.dequeueOutputBuffer(info, 0)
            if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) continue
            if (o < 0) return
            if (info.size > 0) {
                val b = codec.getOutputBuffer(o)!!
                out(ByteArray(info.size).also { b.position(info.offset); b.get(it) })
            }
            codec.releaseOutputBuffer(o, false)
        }
    }

    fun release() {
        try { codec.stop() } catch (_: Exception) {}
        try { codec.release() } catch (_: Exception) {}
    }
}
