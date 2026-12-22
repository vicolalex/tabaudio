package io.github.vicolalex.tabaudio.sender

import android.media.MediaCodec
import android.media.MediaFormat

/** Encoder Opus (MediaCodec, Android 10+): primeste PCM 48 kHz stereo in bucati de 20 ms. */
class OpusEnc(bitrate: Int) {
    private val codec: MediaCodec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_OPUS)
    private val info = MediaCodec.BufferInfo()
    private var pts = 0L

    init {
        val f = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_OPUS, Cfg.RATE, Cfg.CHANNELS)
        f.setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
        f.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, FRAME_BYTES * 4)
        codec.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        codec.start()
    }

    companion object {
        const val FRAME_BYTES = Cfg.RATE * Cfg.CHANNELS * 2 / 50   // 20 ms = 3840 octeti
    }

    /** Un cadru PCM de 20 ms -> zero sau mai multe pachete Opus (prin callback). */
    fun encode(pcm: ByteArray, out: (ByteArray) -> Unit) {
        val idx = codec.dequeueInputBuffer(10_000)
        if (idx >= 0) {
            val b = codec.getInputBuffer(idx)!!
            b.clear()
            b.put(pcm, 0, minOf(pcm.size, b.remaining()))
            codec.queueInputBuffer(idx, 0, pcm.size, pts, 0)
            pts += 20_000
        }
        while (true) {
            val o = codec.dequeueOutputBuffer(info, 0)
            if (o < 0) break
            if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0 && info.size > 0) {
                val b = codec.getOutputBuffer(o)!!
                val a = ByteArray(info.size)
                b.position(info.offset)
                b.get(a)
                out(a)
            }
            codec.releaseOutputBuffer(o, false)
        }
    }

    fun release() {
        try { codec.stop() } catch (_: Exception) {}
        try { codec.release() } catch (_: Exception) {}
    }
}
