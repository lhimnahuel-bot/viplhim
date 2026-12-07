package com.viplhim.app.alert

import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.VibrationEffect
import android.os.Vibrator
import android.speech.tts.TextToSpeech
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.PI
import kotlin.math.sin

class FieldAlert(
    private val ctx: Context,
    private val onConfirmed: (origin: Int, channel: Int) -> Unit
) {
    companion object {
        private const val CH = "viplhim_alert"
        private const val NOTIF = 3001
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var job: Job? = null
    private var siren: AudioTrack? = null
    private var tts: TextToSpeech? = null
    @Volatile private var ttsReady = false
    @Volatile var active = false
        private set
    private var currentOrigin = 0
    private var currentChannel = 1

    private val audioManager = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val vibrator: Vibrator? = ctx.getSystemService(Vibrator::class.java)
    private val cam = ctx.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    private val torchId: String? = try {
        cam.cameraIdList.firstOrNull {
            cam.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        }
    } catch (_: Exception) {
        null
    }

    private val alarmAttrs = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ALARM)
        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
        .build()

    init {
        tts = TextToSpeech(ctx) { status ->
            if (status == TextToSpeech.SUCCESS) {
                tts?.setLanguage(Locale("es", "AR"))
                tts?.setAudioAttributes(alarmAttrs)
                ttsReady = true
            }
        }
    }

    fun trigger(
        origin: Int,
        channel: Int,
        name: String,
        verified: Boolean,
        level: Int,
        lat: Double? = null,
        lon: Double? = null
    ) {
        stopEffects()
        currentOrigin = origin
        currentChannel = channel
        active = true
        val urgent = level >= 1
        showScreen(name, verified, urgent, lat, lon)
        if (urgent) {
            startSiren()
            vibrator?.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 500, 250), 0))
        } else {
            vibrator?.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 300, 200, 300), -1))
        }
        val maxMs = if (urgent) 90_000L else 8_000L
        val phrase = if (urgent) "Alerta de $name" else "Te llama $name"
        job = scope.launch {
            val t0 = System.currentTimeMillis()
            var on = false
            var tick = 0
            while (isActive && System.currentTimeMillis() - t0 < maxMs) {
                on = !on
                setTorch(on)
                if (tick % 16 == 0) speak(phrase)
                tick++
                delay(250)
            }
            stopEffects()
        }
    }

    fun confirm() {
        val o = currentOrigin
        val c = currentChannel
        stopEffects()
        onConfirmed(o, c)
    }

    fun shutdown() {
        stopEffects()
        tts?.shutdown()
        scope.cancel()
    }

    private fun showScreen(name: String, verified: Boolean, urgent: Boolean, lat: Double?, lon: Double?) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(
                NotificationChannel(CH, "Alertas", NotificationManager.IMPORTANCE_HIGH).apply {
                    setSound(null, null)
                    enableVibration(false)
                }
            )
        }
        val i = Intent(ctx, AlertActivity::class.java)
            .putExtra("name", name)
            .putExtra("verified", verified)
            .putExtra("urgent", urgent)
            .apply {
                if (lat != null && lon != null) {
                    putExtra("hasGps", true)
                    putExtra("lat", lat)
                    putExtra("lon", lon)
                }
            }
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val pi = PendingIntent.getActivity(ctx, 1, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        nm.notify(
            NOTIF,
            NotificationCompat.Builder(ctx, CH)
                .setSmallIcon(android.R.drawable.ic_dialog_alert)
                .setContentTitle(if (urgent) "ALERTA URGENTE de $name" else "$name te llama")
                .setPriority(NotificationCompat.PRIORITY_MAX)
                .setCategory(NotificationCompat.CATEGORY_ALARM)
                .setFullScreenIntent(pi, true)
                .setContentIntent(pi)
                .setOngoing(true)
                .build()
        )
    }

    private fun startSiren() {
        try {
            audioManager.setStreamVolume(AudioManager.STREAM_ALARM, audioManager.getStreamMaxVolume(AudioManager.STREAM_ALARM), 0)
        } catch (_: Exception) {}
        val rate = 22050
        val data = ShortArray(rate)
        for (i in data.indices) {
            val f = if ((i / (rate / 4)) % 2 == 0) 400.0 else 560.0
            data[i] = (sin(2 * PI * f * i / rate) * 29000).toInt().toShort()
        }
        val t = AudioTrack.Builder()
            .setAudioAttributes(alarmAttrs)
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(rate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setBufferSizeInBytes(data.size * 2)
            .setTransferMode(AudioTrack.MODE_STATIC)
            .build()
        t.write(data, 0, data.size)
        t.setLoopPoints(0, data.size, -1)
        t.play()
        siren = t
    }

    private fun speak(text: String) {
        if (ttsReady) tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "viplhim_alert")
    }

    private fun setTorch(on: Boolean) {
        val id = torchId ?: return
        try { cam.setTorchMode(id, on) } catch (_: Exception) {}
    }

    private fun stopEffects() {
        job?.cancel()
        job = null
        setTorch(false)
        try { siren?.stop(); siren?.release() } catch (_: Exception) {}
        siren = null
        tts?.stop()
        vibrator?.cancel()
        ctx.getSystemService(NotificationManager::class.java).cancel(NOTIF)
        active = false
    }
}
