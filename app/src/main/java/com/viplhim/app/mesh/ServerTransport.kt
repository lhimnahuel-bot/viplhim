package com.viplhim.app.mesh

import android.os.Handler
import android.os.Looper
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import java.util.concurrent.TimeUnit
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

class ServerTransport(
    private val url: String,
    private val channel: Int,
    private val room: String,
    private val key: ByteArray
) : Transport {
    override val name = "Servidor canal $channel"
    private val http = OkHttpClient.Builder().pingInterval(25, TimeUnit.SECONDS).build()
    private val handler = Handler(Looper.getMainLooper())
    private var ws: WebSocket? = null
    @Volatile private var up = false
    @Volatile private var running = false
    private var backoff = 2000L
    private var onPacket: ((String, ByteArray) -> Unit)? = null
    private var onChanged: (() -> Unit)? = null

    override fun isAvailable(): Boolean = url.startsWith("ws://") || url.startsWith("wss://")
    override fun neighborCount(): Int = if (up) 1 else 0

    override fun start(onPacket: (fromId: String, data: ByteArray) -> Unit, onNeighborsChanged: () -> Unit) {
        this.onPacket = onPacket
        this.onChanged = onNeighborsChanged
        running = true
        connect()
    }

    override fun stop() {
        running = false
        handler.removeCallbacksAndMessages(null)
        ws?.close(1000, null)
        ws = null
        up = false
        onChanged?.invoke()
    }

    override fun send(data: ByteArray, exceptId: String?) {
        if (!up || exceptId == "srv" || data.size < 3 || (data[2].toInt() and 0xFF) != channel) return
        ws?.send(data.toByteString())
    }

    private fun auth(ts: Long): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal("$room|$ts".toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }

    private fun connect() {
        if (!running) return
        try {
            ws = http.newWebSocket(Request.Builder().url(url).build(), object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    val ts = System.currentTimeMillis() / 1000
                    webSocket.send("AUTH $room $ts ${auth(ts)}")
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    if (text == "OK") {
                        up = true
                        backoff = 2000L
                        onChanged?.invoke()
                    }
                }

                override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                    onPacket?.invoke("srv", bytes.toByteArray())
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    lost()
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    lost()
                }
            })
        } catch (_: Exception) {
            lost()
        }
    }

    private fun lost() {
        val was = up
        up = false
        if (was) onChanged?.invoke()
        if (running) {
            handler.removeCallbacksAndMessages(null)
            handler.postDelayed({ connect() }, backoff)
            backoff = minOf(backoff * 2, 60_000L)
        }
    }
}
