package com.viplhim.app.mesh

import com.viplhim.app.security.Identity
import com.viplhim.app.security.MeshCrypto
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

class MeshRouter(
    private val crypto: MeshCrypto,
    private val identity: Identity,
    private val transports: List<Transport>,
    private val listener: Listener,
    initialEpochs: Map<Int, Short> = emptyMap(),
    onNewEpoch: ((Int, Short) -> Unit)? = null
) {
    interface Listener {
        fun onVoice(origin: Int, seq: Int, opus: ByteArray)
        fun onEot(origin: Int)
        fun onAlert(origin: Int, channel: Int, name: String, verified: Boolean, level: Int, lat: Double?, lon: Double?)
        fun onAck(origin: Int, name: String)
        fun onText(origin: Int, channel: Int, name: String, text: String)
        fun onModuleSync(origin: Int, channel: Int, name: String, jsonPayload: String)
        fun onIdentityChanged(origin: Int, name: String)
        fun onStatus(neighbors: Int, relayed: Long)
    }

    companion object {
        const val DEFAULT_TTL: Byte = 8
        const val MAX_TEXT = 160
        const val MAX_MODULE_JSON = 512
    }

    val myId: Int = identity.userId
    private val epoch: Short = identity.nextEpoch()
    private val seq = AtomicInteger(0)
    private val window = ReplayWindow(initialEpochs, onNewEpoch)
    private val pool = Executors.newSingleThreadExecutor()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Volatile var channel: Int = 1
    @Volatile var blindRepeater: Boolean = false
    @Volatile private var relayed = 0L

    fun start() {
        for (t in transports) {
            if (!t.isAvailable()) continue
            t.start(
                { from, data -> if (!pool.isShutdown) pool.execute { handle(t, from, data) } },
                { listener.onStatus(neighbors(), relayed) }
            )
        }
        scope.launch {
            delay(4_000)
            while (isActive) {
                if (!blindRepeater) sendIdent()
                delay(45_000)
            }
        }
    }

    fun stop() {
        scope.cancel()
        transports.forEach { it.stop() }
        pool.shutdownNow()
    }

    fun neighbors(): Int = transports.sumOf { it.neighborCount() }

    fun transportLinks(): List<Pair<String, Int>> = transports.mapNotNull { transport ->
        try {
            if (transport.isAvailable()) transport.name to transport.neighborCount() else null
        } catch (_: Exception) {
            null
        }
    }

    fun sendVoice(opus: ByteArray) = originate(PacketType.VOICE, channel) { opus }
    fun sendEot() = originate(PacketType.EOT, channel) { ByteArray(0) }

    fun sendText(text: String, onChannel: Int = channel) {
        val raw = text.toByteArray(Charsets.UTF_8)
        val b = if (raw.size > MAX_TEXT) raw.copyOf(MAX_TEXT) else raw
        originate(PacketType.TEXT, onChannel) { b }
    }

    fun sendModuleSync(jsonPayload: String, onChannel: Int = MeshCrypto.GENERAL) {
        val raw = jsonPayload.toByteArray(Charsets.UTF_8)
        if (raw.size > MAX_MODULE_JSON) return
        originate(PacketType.MODULE, onChannel) { raw }
    }

    fun sendAlert(destUser: Int?, level: Int, onChannel: Int = channel, lat: Double? = null, lon: Double? = null) =
        originate(PacketType.ALERT, onChannel) { n ->
            val kind: Byte = if (destUser == null) 0 else 1
            val dest = destUser ?: 0
            val lv = level.toByte()
            val sig = identity.sign(signed("ALERT", onChannel, myId, epoch, n, kind, dest, lv))
            val hasGps = lat != null && lon != null
            val buf = ByteBuffer.allocate(7 + sig.size + (if (hasGps) 17 else 0))
                .put(kind)
                .putInt(dest)
                .put(lv)
                .put(sig.size.toByte())
                .put(sig)
            if (hasGps) {
                buf.put(1.toByte()).putDouble(lat!!).putDouble(lon!!)
            }
            buf.array()
        }

    fun sendAck(toUser: Int, onChannel: Int) =
        originate(PacketType.ACK, onChannel) { n ->
            val kind: Byte = 1
            val lv: Byte = 0
            val sig = identity.sign(signed("ACK00", onChannel, myId, epoch, n, kind, toUser, lv))
            ByteBuffer.allocate(7 + sig.size)
                .put(kind)
                .putInt(toUser)
                .put(lv)
                .put(sig.size.toByte())
                .put(sig)
                .array()
        }

    fun sendIdent() {
        val nameB = identity.name.toByteArray(Charsets.UTF_8).let { if (it.size > 16) it.copyOf(16) else it }
        val pub = identity.publicKey()
        originate(PacketType.IDENT, MeshCrypto.GENERAL) {
            ByteBuffer.allocate(1 + nameB.size + pub.size)
                .put(nameB.size.toByte())
                .put(nameB)
                .put(pub)
                .array()
        }
    }

    private fun originate(type: Byte, ch: Int, build: (seq: Int) -> ByteArray) {
        if (!crypto.hasKey(ch)) return
        val n = seq.incrementAndGet()
        val plain = build(n)
        val c = ch.toByte()
        val draft = MeshPacket(type, c, DEFAULT_TTL, myId, n, epoch, ByteArray(0), ByteArray(0))
        val cipher = crypto.encrypt(ch, plain, draft.authHeader(), myId, epoch, n) ?: return
        val unsigned = MeshPacket(type, c, DEFAULT_TTL, myId, n, epoch, cipher, ByteArray(0))
        val mac = crypto.netMac(unsigned.macInput()) ?: return
        val bytes = MeshPacket(type, c, DEFAULT_TTL, myId, n, epoch, cipher, mac).toBytes()
        window.accept(myId, epoch, n, true)
        for (t in transports) t.send(bytes, null)
    }

    private fun signed(
        tag: String, ch: Int, origin: Int, epoch: Short, seq: Int,
        kind: Byte, dest: Int, level: Byte
    ): ByteArray = ByteBuffer.allocate(22)
        .put(tag.toByteArray(Charsets.US_ASCII))
        .put(ch.toByte())
        .putInt(origin)
        .putShort(epoch)
        .putInt(seq)
        .put(kind)
        .putInt(dest)
        .put(level)
        .array()

    private fun nameOf(origin: Int): String =
        identity.peers[origin]?.name ?: ("ID " + Integer.toHexString(origin))

    private fun handle(from: Transport, fromId: String, raw: ByteArray) {
        val p = MeshPacket.parse(raw, MeshCrypto.MAC_LEN) ?: return
        if (p.origin == myId) return

        val expected = crypto.netMac(p.macInput()) ?: return
        if (!MessageDigest.isEqual(expected, p.mac)) return

        val ch = p.channel.toInt() and 0xFF
        val canRead = !blindRepeater && crypto.hasKey(ch)
        if (canRead && !window.accept(p.origin, p.epoch, p.seq, false)) return
        val plain = if (canRead) crypto.decrypt(ch, p.payload, p.authHeader(), p.origin, p.epoch, p.seq) else null
        if (!window.accept(p.origin, p.epoch, p.seq, true)) return

        if (p.ttl > 1) {
            val next = p.withTtl((p.ttl - 1).toByte()).toBytes()
            for (t in transports) t.send(next, if (t === from) fromId else null)
            relayed++
            listener.onStatus(neighbors(), relayed)
        }

        if (plain == null) return
        when (p.type) {
            PacketType.VOICE -> if (ch == channel || ch == MeshCrypto.GENERAL) listener.onVoice(p.origin, p.seq, plain)
            PacketType.EOT -> if (ch == channel || ch == MeshCrypto.GENERAL) listener.onEot(p.origin)
            PacketType.IDENT -> handleIdent(p, plain)
            PacketType.ALERT -> handleAlert(p, ch, plain)
            PacketType.ACK -> handleAck(p, ch, plain)
            PacketType.TEXT -> if (plain.size <= MAX_TEXT) {
                listener.onText(p.origin, ch, nameOf(p.origin), String(plain, Charsets.UTF_8))
            }
            PacketType.MODULE -> if (plain.size <= MAX_MODULE_JSON) {
                listener.onModuleSync(p.origin, ch, nameOf(p.origin), String(plain, Charsets.UTF_8))
            }
        }
    }

    private fun handleIdent(p: MeshPacket, plain: ByteArray) {
        if (plain.isEmpty() || plain.size > 256) return
        val nl = plain[0].toInt() and 0xFF
        if (nl !in 1..16 || 1 + nl + 60 > plain.size) return
        val name = String(plain, 1, nl, Charsets.UTF_8)
        val pub = plain.copyOfRange(1 + nl, plain.size)
        if (pub.size !in 60..160) return
        if (identity.learn(p.origin, name, pub) == Identity.Learned.CHANGED) {
            listener.onIdentityChanged(p.origin, name)
        }
    }

    private fun handleAlert(p: MeshPacket, ch: Int, plain: ByteArray) {
        if (plain.size !in 7..256) return
        val b = ByteBuffer.wrap(plain)
        val kind = b.get()
        val dest = b.int
        val lv = b.get()
        val sl = b.get().toInt() and 0xFF
        if (sl !in 1..128 || sl > b.remaining()) return
        val sig = ByteArray(sl)
        b.get(sig)

        var lat: Double? = null
        var lon: Double? = null
        if (b.remaining() >= 17 && b.get().toInt() == 1) {
            lat = b.double
            lon = b.double
            if (!lat.isFinite() || !lon.isFinite() || lat !in -90.0..90.0 || lon !in -180.0..180.0) return
        }
        if (kind.toInt() !in 0..1 || lv.toInt() !in 0..3) return

        val peer = identity.peers[p.origin]
        var verified = false
        if (peer != null) {
            verified = identity.verify(peer.pub, signed("ALERT", ch, p.origin, p.epoch, p.seq, kind, dest, lv), sig)
            if (!verified) return
        }
        if (kind.toInt() == 0 || dest == myId) {
            listener.onAlert(p.origin, ch, nameOf(p.origin), verified, lv.toInt(), lat, lon)
        }
    }

    private fun handleAck(p: MeshPacket, ch: Int, plain: ByteArray) {
        if (plain.size !in 7..160) return
        val b = ByteBuffer.wrap(plain)
        val kind = b.get()
        val dest = b.int
        val lv = b.get()
        val sl = b.get().toInt() and 0xFF
        if (dest != myId || kind.toInt() != 1 || lv.toInt() != 0 || sl !in 1..128 || sl > b.remaining()) return
        val sig = ByteArray(sl)
        b.get(sig)
        val peer = identity.peers[p.origin]
        if (peer == null || !identity.verify(peer.pub, signed("ACK00", ch, p.origin, p.epoch, p.seq, kind, dest, lv), sig)) return
        listener.onAck(p.origin, nameOf(p.origin))
    }
}
