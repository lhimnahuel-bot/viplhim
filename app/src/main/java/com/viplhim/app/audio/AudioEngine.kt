package com.viplhim.app.audio

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import org.concentus.OpusApplication
import org.concentus.OpusDecoder
import org.concentus.OpusEncoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class AudioEngine(private val onOpusFrame: (ByteArray) -> Unit) {
    companion object {
        private const val RATE = 16_000
        private const val FRAME_SAMPLES = 320 // 20 ms a 16 kHz
        private const val BITRATE = 16_000
        private const val VOX_THRESHOLD = 950
        private const val VOX_HANG_MS = 650L
    }

    @Volatile var ptt: Boolean = false
    @Volatile var vox: Boolean = false
    var onTransmissionEnded: (() -> Unit)? = null

    @Volatile private var captureRunning = false
    @Volatile private var playbackRunning = false
    @Volatile var micError = true
        private set
    private var recorder: AudioRecord? = null
    private var player: AudioTrack? = null
    private var aec: AcousticEchoCanceler? = null
    private var ns: NoiseSuppressor? = null
    private val decoders = ConcurrentHashMap<Int, OpusDecoder>()
    private val captureExec = Executors.newSingleThreadExecutor()
    private val playLock = Any()

    @SuppressLint("MissingPermission")
    fun startCapture() {
        if (captureRunning) return
        val rec = try {
            val minBuf = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val bufBytes = maxOf(minBuf, FRAME_SAMPLES * 2 * 4)
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufBytes
            )
        } catch (_: Exception) {
            null
        } ?: return

        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            rec.release()
            return
        }

        captureRunning = true
        micError = false

        try {
            if (AcousticEchoCanceler.isAvailable()) {
                aec = AcousticEchoCanceler.create(rec.audioSessionId)?.apply { enabled = true }
            }
            if (NoiseSuppressor.isAvailable()) {
                ns = NoiseSuppressor.create(rec.audioSessionId)?.apply { enabled = true }
            }
        } catch (_: Exception) {}

        recorder = rec
        try {
            rec.startRecording()
        } catch (_: Exception) {
            micError = true
            captureRunning = false
            recorder = null
            rec.release()
            return
        }

        captureExec.execute {
            val enc = OpusEncoder(RATE, 1, OpusApplication.OPUS_APPLICATION_VOIP).apply {
                bitrate = BITRATE
                complexity = 5
            }
            val pcm = ShortArray(FRAME_SAMPLES)
            val out = ByteArray(256)
            var transmitting = false
            var lastVoiceMs = 0L

            while (captureRunning) {
                val read = rec.read(pcm, 0, FRAME_SAMPLES)
                if (read < 0) {
                    micError = true
                    captureRunning = false
                    break
                }
                if (read != FRAME_SAMPLES) continue

                val now = System.currentTimeMillis()
                val active = if (ptt) {
                    true
                } else if (vox) {
                    var peak = 0
                    for (s in pcm) {
                        val a = abs(s.toInt())
                        if (a > peak) peak = a
                    }
                    if (peak >= VOX_THRESHOLD) lastVoiceMs = now
                    now - lastVoiceMs < VOX_HANG_MS
                } else {
                    false
                }

                if (active) {
                    transmitting = true
                    val len = try {
                        enc.encode(pcm, 0, FRAME_SAMPLES, out, 0, out.size)
                    } catch (_: Exception) {
                        0
                    }
                    if (len > 0) onOpusFrame(out.copyOf(len))
                } else if (transmitting) {
                    transmitting = false
                    onTransmissionEnded?.invoke()
                }
            }
        }
    }

    fun startPlayback() {
        val minBuf = AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setBufferSizeInBytes(maxOf(minBuf, FRAME_SAMPLES * 2 * 6))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        track.play()
        player = track
        playbackRunning = true
    }

    fun onRemoteVoice(origin: Int, seq: Int, opus: ByteArray) {
        val track = player ?: return
        val dec = decoders.getOrPut(origin) { OpusDecoder(RATE, 1) }
        val pcm = ShortArray(FRAME_SAMPLES)
        val n = try {
            dec.decode(opus, 0, opus.size, pcm, 0, FRAME_SAMPLES, false)
        } catch (_: Exception) {
            0
        }
        if (n > 0) {
            synchronized(playLock) {
                if (playbackRunning) track.write(pcm, 0, n)
            }
        }
    }

    /** Roger beep corto al finalizar la transmisión del emisor. */
    fun onRemoteEot(origin: Int) {
        val track = player ?: return
        val samples = RATE / 16 // ~62 ms
        val beep = ShortArray(samples) { i ->
            (sin(2.0 * PI * 1050.0 * i / RATE) * 5000).toInt().toShort()
        }
        synchronized(playLock) {
            if (playbackRunning) track.write(beep, 0, beep.size)
        }
    }

    fun shutdown() {
        captureRunning = false
        playbackRunning = false
        captureExec.shutdownNow()
        try { aec?.release() } catch (_: Exception) {}
        try { ns?.release() } catch (_: Exception) {}
        try { recorder?.stop(); recorder?.release() } catch (_: Exception) {}
        synchronized(playLock) {
            try { player?.stop(); player?.release() } catch (_: Exception) {}
            player = null
        }
        decoders.clear()
    }
}
