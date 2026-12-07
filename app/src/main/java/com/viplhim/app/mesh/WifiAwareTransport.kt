package com.viplhim.app.mesh

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.aware.AttachCallback
import android.net.wifi.aware.DiscoverySession
import android.net.wifi.aware.DiscoverySessionCallback
import android.net.wifi.aware.PeerHandle
import android.net.wifi.aware.PublishConfig
import android.net.wifi.aware.PublishDiscoverySession
import android.net.wifi.aware.SubscribeConfig
import android.net.wifi.aware.SubscribeDiscoverySession
import android.net.wifi.aware.WifiAwareManager
import android.net.wifi.aware.WifiAwareNetworkInfo
import android.net.wifi.aware.WifiAwareSession
import android.net.wifi.aware.WifiAwareNetworkSpecifier
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.content.pm.PackageManager
import com.viplhim.app.security.MeshCrypto
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.Inet6Address
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** Direct local transport using Wi-Fi Aware (NAN); each phone can publish, receive and relay. */
class WifiAwareTransport(
    private val ctx: Context,
    private val myId: Int,
    private val crypto: MeshCrypto
) : Transport {
    companion object {
        private const val SERVICE_NAME = "com.viplhim.mesh.wifi.v1"
        private const val MAX_PEERS = 4
        private const val MAX_PACKET = 8192
        private const val HELLO: Byte = 1
        private const val READY: Byte = 2
    }

    override val name = "Wi-Fi Aware"
    private val manager = ctx.getSystemService(Context.WIFI_AWARE_SERVICE) as? WifiAwareManager
    private val connectivity = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private val main = Handler(Looper.getMainLooper())
    private val running = AtomicBoolean(false)
    private val links = ConcurrentHashMap<Int, PeerLink>()
    private val peers = ConcurrentHashMap<PeerHandle, Int>()
    private val helloSent = ConcurrentHashMap.newKeySet<Int>()
    private val pending = ConcurrentHashMap.newKeySet<Int>()
    private val callbacks = ConcurrentHashMap<Int, ConnectivityManager.NetworkCallback>()
    @Volatile private var onPacket: ((String, ByteArray) -> Unit)? = null
    @Volatile private var onChanged: (() -> Unit)? = null
    @Volatile private var aware: WifiAwareSession? = null
    @Volatile private var publish: PublishDiscoverySession? = null
    @Volatile private var subscribe: SubscribeDiscoverySession? = null
    @Volatile private var listenerSocket: ServerSocket? = null
    @Volatile private var worker: ExecutorService = Executors.newCachedThreadPool()
    private val groupTag = crypto.wifiAwareTag()
    private val psk = crypto.wifiAwarePassphrase()

    override fun isAvailable(): Boolean = try {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
            manager?.isAvailable == true &&
            ctx.packageManager.hasSystemFeature(PackageManager.FEATURE_WIFI_AWARE) &&
            groupTag != null && psk != null
    } catch (_: Exception) {
        false
    }

    override fun neighborCount(): Int = links.size

    override fun start(onPacket: (fromId: String, data: ByteArray) -> Unit, onNeighborsChanged: () -> Unit) {
        if (!running.compareAndSet(false, true)) return
        if (!isAvailable()) { running.set(false); return }
        this.onPacket = onPacket
        this.onChanged = onNeighborsChanged
        worker = Executors.newCachedThreadPool()
        try {
            val server = ServerSocket(0)
            server.reuseAddress = true
            listenerSocket = server
            worker.execute { acceptLoop(server) }
            manager?.attach(object : AttachCallback() {
                override fun onAttached(session: WifiAwareSession) {
                    if (!running.get()) { session.close(); return }
                    aware = session
                    startSessions(session)
                }

                override fun onAttachFailed() {
                    stop()
                }
            }, main)
        } catch (_: SecurityException) {
            stop()
        } catch (_: Exception) {
            stop()
        }
    }

    private fun startSessions(session: WifiAwareSession) {
        if (!running.get()) return
        val info = ByteArray(12).also { bytes ->
            System.arraycopy(groupTag!!, 0, bytes, 0, 8)
            java.nio.ByteBuffer.wrap(bytes, 8, 4).putInt(myId)
        }
        try {
            session.publish(
                PublishConfig.Builder().setServiceName(SERVICE_NAME).setServiceSpecificInfo(info).build(),
                SessionCallbacks(isPublisher = true), main
            )
            session.subscribe(
                SubscribeConfig.Builder().setServiceName(SERVICE_NAME).build(),
                SessionCallbacks(isPublisher = false), main
            )
        } catch (_: SecurityException) {
            stop()
        } catch (_: Exception) {
            stop()
        }
    }

    private inner class SessionCallbacks(private val isPublisher: Boolean) : DiscoverySessionCallback() {
        override fun onPublishStarted(session: PublishDiscoverySession) {
            publish = session
        }

        override fun onSubscribeStarted(session: SubscribeDiscoverySession) {
            subscribe = session
        }

        override fun onServiceDiscovered(peerHandle: PeerHandle, serviceSpecificInfo: ByteArray?, matchFilter: MutableList<ByteArray>?) {
            val info = serviceSpecificInfo ?: return
            val tag = groupTag ?: return
            if (info.size != 12 || !info.copyOfRange(0, 8).contentEquals(tag)) return
            val peerId = java.nio.ByteBuffer.wrap(info, 8, 4).int
            if (peerId == myId) return
            peers[peerHandle] = peerId
            if (!isPublisher && java.lang.Integer.compareUnsigned(myId, peerId) > 0 && helloSent.add(peerId)) {
                subscribe?.sendMessage(peerHandle, peerId, byteArrayOf(HELLO))
            }
        }

        override fun onMessageReceived(peerHandle: PeerHandle, message: ByteArray) {
            val peerId = peers[peerHandle] ?: return
            if (!running.get()) return
            when (message.firstOrNull()) {
                HELLO -> {
                    if (!isPublisher || java.lang.Integer.compareUnsigned(myId, peerId) >= 0) return
                    if (links.size + pending.size >= MAX_PEERS || !pending.add(peerId)) return
                    val pub = publish ?: run { pending.remove(peerId); return }
                    requestPath(peerId, pub, peerHandle, server = true)
                    pub.sendMessage(peerHandle, peerId, byteArrayOf(READY))
                }
                READY -> {
                    if (isPublisher || java.lang.Integer.compareUnsigned(myId, peerId) <= 0) return
                    if (links.size + pending.size >= MAX_PEERS || !pending.add(peerId)) return
                    val sub = subscribe ?: run { pending.remove(peerId); return }
                    requestPath(peerId, sub, peerHandle, server = false)
                }
            }
        }

        override fun onServiceLost(peerHandle: PeerHandle, reason: Int) {
            val peerId = peers.remove(peerHandle) ?: return
            helloSent.remove(peerId)
            closePeer(peerId)
        }

        override fun onSessionTerminated() {
            if (isPublisher) publish = null else subscribe = null
        }
    }

    private fun requestPath(peerId: Int, discovery: DiscoverySession, peer: PeerHandle, server: Boolean) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || !running.get()) {
            pending.remove(peerId)
            return
        }
        try {
            var spec = WifiAwareNetworkSpecifier.Builder(discovery, peer).setPskPassphrase(psk!!)
            if (server) spec = spec.setPort(listenerSocket?.localPort ?: 0)
            val request = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI_AWARE)
                .setNetworkSpecifier(spec.build())
                .build()
            val callback = object : ConnectivityManager.NetworkCallback() {
                private var network: Network? = null
                private var connected = AtomicBoolean(false)

                override fun onAvailable(network: Network) {
                    this.network = network
                }

                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                    this.network = network
                    if (server || !connected.compareAndSet(false, true)) return
                    val remote = caps.transportInfo as? WifiAwareNetworkInfo
                    val address = remote?.peerIpv6Addr as? Inet6Address
                    val port = remote?.port ?: 0
                    if (address == null || port !in 1..65535) { connected.set(false); return }
                    worker.execute {
                        try {
                            val socket = network.socketFactory.createSocket(address, port)
                            DataOutputStream(BufferedOutputStream(socket.getOutputStream())).apply { writeInt(myId); flush() }
                            installLink(peerId, socket)
                        } catch (_: Exception) {
                            connected.set(false)
                        }
                    }
                }

                override fun onUnavailable() {
                    pending.remove(peerId)
                    callbacks.remove(peerId)
                    helloSent.remove(peerId)
                    onChanged?.invoke()
                }

                override fun onLost(network: Network) {
                    callbacks.remove(peerId)
                    pending.remove(peerId)
                    helloSent.remove(peerId)
                    closePeer(peerId)
                }
            }
            callbacks[peerId] = callback
            connectivity.requestNetwork(request, callback, 15_000)
        } catch (_: SecurityException) {
            pending.remove(peerId)
            helloSent.remove(peerId)
        } catch (_: Exception) {
            pending.remove(peerId)
            helloSent.remove(peerId)
        }
    }

    private fun acceptLoop(server: ServerSocket) {
        while (running.get()) {
            val socket = try { server.accept() } catch (_: Exception) { break }
            worker.execute {
                try {
                    socket.soTimeout = 5000
                    val input = DataInputStream(BufferedInputStream(socket.getInputStream()))
                    val peerId = input.readInt()
                    socket.soTimeout = 0
                    if (!pending.contains(peerId) || peerId == myId || links.size >= MAX_PEERS) {
                        socket.close()
                        return@execute
                    }
                    installLink(peerId, socket, input)
                } catch (_: Exception) {
                    try { socket.close() } catch (_: Exception) {}
                }
            }
        }
    }

    private fun installLink(peerId: Int, socket: Socket, input: DataInputStream? = null) {
        if (!running.get()) { try { socket.close() } catch (_: Exception) {}; return }
        val link = PeerLink(peerId, socket, input)
        val previous = links.putIfAbsent(peerId, link)
        if (previous != null) { link.close(); return }
        pending.remove(peerId)
        onChanged?.invoke()
        worker.execute { link.readLoop() }
    }

    private inner class PeerLink(private val peerId: Int, private val socket: Socket, private val input: DataInputStream? = null) {
        private val output = DataOutputStream(BufferedOutputStream(socket.getOutputStream()))
        private val writeLock = Any()

        fun send(data: ByteArray) {
            if (data.isEmpty() || data.size > MAX_PACKET) return
            try {
                synchronized(writeLock) { output.writeInt(data.size); output.write(data); output.flush() }
            } catch (_: Exception) { closePeer(peerId) }
        }

        fun readLoop() {
            try {
                val source = input ?: DataInputStream(BufferedInputStream(socket.getInputStream()))
                while (running.get() && !socket.isClosed) {
                    val size = source.readInt()
                    if (size !in 1..MAX_PACKET) break
                    val packet = ByteArray(size)
                    source.readFully(packet)
                    onPacket?.invoke(peerId.toString(), packet)
                }
            } catch (_: Exception) {
            } finally {
                closePeer(peerId)
            }
        }

        fun close() { try { socket.close() } catch (_: Exception) {} }
    }

    override fun send(data: ByteArray, exceptId: String?) {
        for ((peerId, link) in links) if (peerId.toString() != exceptId) link.send(data)
    }

    private fun closePeer(peerId: Int) {
        pending.remove(peerId)
        links.remove(peerId)?.close()
        callbacks.remove(peerId)?.let { callback -> try { connectivity.unregisterNetworkCallback(callback) } catch (_: Exception) {} }
        onChanged?.invoke()
    }

    override fun stop() {
        if (!running.getAndSet(false)) return
        for (callback in callbacks.values) try { connectivity.unregisterNetworkCallback(callback) } catch (_: Exception) {}
        callbacks.clear()
        links.values.forEach { it.close() }
        links.clear()
        pending.clear()
        helloSent.clear()
        peers.clear()
        try { listenerSocket?.close() } catch (_: Exception) {}
        listenerSocket = null
        try { publish?.close() } catch (_: Exception) {}
        try { subscribe?.close() } catch (_: Exception) {}
        publish = null
        subscribe = null
        try { aware?.close() } catch (_: Exception) {}
        aware = null
        worker.shutdownNow()
        onChanged?.invoke()
    }
}
