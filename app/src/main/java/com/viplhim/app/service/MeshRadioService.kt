package com.viplhim.app.service

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.location.LocationManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import com.viplhim.app.MainActivity
import com.viplhim.app.alert.FieldAlert
import com.viplhim.app.audio.AudioEngine
import com.viplhim.app.mesh.BleTransport
import com.viplhim.app.mesh.MeshRouter
import com.viplhim.app.mesh.NearbyTransport
import com.viplhim.app.mesh.ServerTransport
import com.viplhim.app.mesh.Transport
import com.viplhim.app.mesh.WifiAwareTransport
import com.viplhim.app.org.OrgManager
import com.viplhim.app.security.Identity
import com.viplhim.app.security.MeshCrypto
import com.viplhim.app.security.SecureStore
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList

class MeshRadioService : Service() {
    companion object {
        const val ACTION_RELOAD = "com.viplhim.app.RELOAD"
        const val ACTION_PTT_DOWN = "com.viplhim.app.PTT_DOWN"
        const val ACTION_PTT_UP = "com.viplhim.app.PTT_UP"
        const val ACTION_ALERT = "com.viplhim.app.ALERT"
        @Volatile var instance: MeshRadioService? = null
    }

    private lateinit var store: SecureStore
    lateinit var identity: Identity
        private set
    lateinit var fieldAlert: FieldAlert
        private set

    private val crypto = MeshCrypto()
    private var router: MeshRouter? = null
    private var audio: AudioEngine? = null
    private var wakeLock: PowerManager.WakeLock? = null
    @Volatile private var started = false

    @Volatile var neighbors = 0
    @Volatile var relayed = 0L
    @Volatile var lastAck: String? = null
    @Volatile var warning: String? = null
    @Volatile var moduleVersion = 0L
    @Volatile var micError = false
    val log = CopyOnWriteArrayList<String>()

    override fun onCreate() {
        super.onCreate()
        store = SecureStore(this)
        identity = Identity(this)
        log.addAll(store.loadChatLog())
        fieldAlert = FieldAlert(this) { origin, ch -> router?.sendAck(origin, ch) }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel("viplhim", "VIPLHIM", NotificationManager.IMPORTANCE_LOW)
            )
        }
        instance = this
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val a = intent?.action
        if (a == ACTION_PTT_DOWN || a == ACTION_PTT_UP || a == ACTION_ALERT) {
            if (!started) {
                stopSelf()
                return START_NOT_STICKY
            }
            when (a) {
                ACTION_PTT_DOWN -> audio?.ptt = true
                ACTION_PTT_UP -> audio?.ptt = false
                ACTION_ALERT -> alertTo(null, 1)
            }
            return START_STICKY
        }
        if (!goForeground(store.blind)) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (a == ACTION_RELOAD && started) stopMesh()
        if (!started) startMesh()
        return START_STICKY
    }

    private fun goForeground(blind: Boolean): Boolean {
        val n = notification(blind)
        return try {
            if (Build.VERSION.SDK_INT >= 29) {
                var type = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
                if (!blind && checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) ==
                    android.content.pm.PackageManager.PERMISSION_GRANTED) {
                    type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                }
                startForeground(2001, n, type)
            } else {
                startForeground(2001, n)
            }
            true
        } catch (_: SecurityException) {
            false
        } catch (_: IllegalStateException) {
            false
        }
    }

    private fun startMesh() {
        val m = store.master?.let { MeshCrypto.decOrNull(it) }
        if (m == null) {
            stopSelf()
            return
        }
        val blind = store.blind
        val secrets = store.privateMap().mapNotNull { (k, v) -> MeshCrypto.decOrNull(v)?.let { k to it } }.toMap()
        crypto.install(m, blind, secrets)

        val listener = object : MeshRouter.Listener {
            override fun onVoice(origin: Int, seq: Int, opus: ByteArray) {
                audio?.onRemoteVoice(origin, seq, opus)
            }

            override fun onEot(origin: Int) {
                audio?.onRemoteEot(origin)
            }

            override fun onAlert(
                origin: Int, channel: Int, name: String,
                verified: Boolean, level: Int, lat: Double?, lon: Double?
            ) {
                fieldAlert.trigger(origin, channel, name, verified, level, lat, lon)
            }

            override fun onAck(origin: Int, name: String) {
                lastAck = name
            }

            override fun onText(origin: Int, channel: Int, name: String, text: String) {
                appendLog("[${channelName(channel)}] $name: $text")
            }

            override fun onModuleSync(origin: Int, channel: Int, name: String, jsonPayload: String) {
                try {
                    val j = JSONObject(jsonPayload)
                    val om = OrgManager(store)
                    when (j.optString("op")) {
                        "ck_toggle" -> {
                            om.toggleChecklistItem(j.getString("id"), j.getBoolean("d"))
                            moduleVersion++
                        }
                        "ck_add" -> {
                            om.addChecklistItem(j.getString("t"), j.getString("id"))
                            moduleVersion++
                        }
                    }
                } catch (_: Exception) {}
            }

            override fun onIdentityChanged(origin: Int, name: String) {
                warning = "cambió la identidad de $name"
            }

            override fun onStatus(neighbors: Int, relayed: Long) {
                this@MeshRadioService.neighbors = neighbors
                this@MeshRadioService.relayed = relayed
            }
        }

        val id = identity.userId
        val transports = ArrayList<Transport>()
        val wifiAware = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            WifiAwareTransport(this, id, crypto)
        } else null
        if (wifiAware?.isAvailable() == true) transports.add(wifiAware) else transports.add(NearbyTransport(this, id))
        if (store.bleBackup) transports.add(BleTransport(this, id, store.batterySaver))
        OrgManager(store).org()?.channels?.forEach { c ->
            val url = c.server
            val room = crypto.roomId(c.n)
            val key = crypto.serverKey(c.n)
            if (url != null && room != null && key != null) {
                transports.add(ServerTransport(url, c.n, room, key))
            }
        }

        val r = MeshRouter(
            crypto = crypto,
            identity = identity,
            transports = transports,
            listener = listener,
            initialEpochs = store.loadEpochs(),
            onNewEpoch = { origin, ep -> store.saveEpoch(origin, ep) }
        )
        r.blindRepeater = blind
        r.channel = store.channel
        router = r
        r.start()

        micError = false
        if (!blind) {
            val a = AudioEngine { opus -> router?.sendVoice(opus) }
            a.onTransmissionEnded = { router?.sendEot() }
            try {
                a.startPlayback()
                if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) ==
                    android.content.pm.PackageManager.PERMISSION_GRANTED) {
                    a.startCapture()
                }
                micError = a.micError
                audio = a
            } catch (_: Exception) {
                a.shutdown()
                micError = true
            }
        } else if (!blind) {
            micError = true
        }

        wakeLock = (getSystemService(Context.POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "viplhim:radio")
            .apply { acquire(10 * 60 * 60 * 1000L) }
        started = true
    }

    private fun stopMesh() {
        audio?.shutdown()
        audio = null
        router?.stop()
        router = null
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        neighbors = 0
        started = false
    }

    private fun appendLog(entry: String) {
        val hhmm = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())
        log.add("$hhmm $entry")
        while (log.size > 50) log.removeAt(0)
        store.saveChatLog(log)
    }

    private fun channelName(c: Int): String =
        OrgManager(store).org()?.channels?.firstOrNull { it.n == c }?.name ?: "CH $c"

    @SuppressLint("MissingPermission")
    private fun lastGps(): Pair<Double, Double>? {
        if (!store.shareGpsOnAlert || checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED) return null
        return try {
            val lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
            val loc = listOfNotNull(
                lm.getLastKnownLocation(LocationManager.GPS_PROVIDER),
                lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER)
            ).maxByOrNull { it.time }
            if (loc == null || System.currentTimeMillis() - loc.time > 10 * 60_000L) null
            else loc.latitude to loc.longitude
        } catch (_: Exception) {
            null
        }
    }

    fun setChannel(c: Int) {
        store.channel = c
        router?.channel = c
    }

    fun setVox(on: Boolean) {
        audio?.vox = on
    }

    fun alertTo(userId: Int?, level: Int, onChannel: Int = store.channel) {
        val gps = if (level >= 1) lastGps() else null
        router?.sendAlert(userId, level, onChannel, gps?.first, gps?.second)
    }

    fun sendText(text: String, onChannel: Int = store.channel) {
        val clean = text.trim()
        if (clean.isNotEmpty()) {
            router?.sendText(clean, onChannel)
            appendLog("[${channelName(onChannel)}] Yo: $clean")
        }
    }

    fun syncChecklistToggle(id: String, done: Boolean) {
        val payload = JSONObject().put("op", "ck_toggle").put("id", id).put("d", done).toString()
        router?.sendModuleSync(payload)
    }

    fun syncChecklistAdd(id: String, text: String) {
        val payload = JSONObject().put("op", "ck_add").put("id", id).put("t", text).toString()
        router?.sendModuleSync(payload)
    }

    fun rename(n: String) {
        identity.name = n
        router?.sendIdent()
    }

    fun peers(): List<Pair<Int, String>> =
        identity.peers.map { it.key to it.value.name }.sortedBy { it.second }

    fun transportLinks(): List<Pair<String, Int>> = router?.transportLinks().orEmpty()

    private fun notification(blind: Boolean): Notification {
        val pi = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val alertPi = PendingIntent.getService(
            this, 2,
            Intent(this, MeshRadioService::class.java).setAction(ACTION_ALERT),
            PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, "viplhim")
            .setContentTitle(if (blind) "VIPLHIM: repetidor" else "VIPLHIM activo")
            .setContentText("Red privada en marcha")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .addAction(android.R.drawable.ic_dialog_alert, "ALERTA URGENTE", alertPi)
            .setOngoing(true)
            .setContentIntent(pi)
            .build()
    }

    override fun onDestroy() {
        stopMesh()
        fieldAlert.shutdown()
        instance = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
