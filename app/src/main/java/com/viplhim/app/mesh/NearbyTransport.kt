package com.viplhim.app.mesh

import android.content.Context
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.nearby.Nearby
import com.google.android.gms.nearby.connection.AdvertisingOptions
import com.google.android.gms.nearby.connection.ConnectionInfo
import com.google.android.gms.nearby.connection.ConnectionLifecycleCallback
import com.google.android.gms.nearby.connection.ConnectionResolution
import com.google.android.gms.nearby.connection.DiscoveredEndpointInfo
import com.google.android.gms.nearby.connection.DiscoveryOptions
import com.google.android.gms.nearby.connection.EndpointDiscoveryCallback
import com.google.android.gms.nearby.connection.Payload
import com.google.android.gms.nearby.connection.PayloadCallback
import com.google.android.gms.nearby.connection.PayloadTransferUpdate
import com.google.android.gms.nearby.connection.Strategy
import java.util.concurrent.ConcurrentHashMap

class NearbyTransport(private val ctx: Context, private val myId: Int) : Transport {
    companion object {
        private const val SERVICE_ID = "com.viplhim.app.v3"
        private const val MAX_PEERS = 6
    }

    override val name = "Nearby"
    private val client = Nearby.getConnectionsClient(ctx)
    private val connected = ConcurrentHashMap.newKeySet<String>()
    private val pending = ConcurrentHashMap.newKeySet<String>()
    private var onPacket: ((String, ByteArray) -> Unit)? = null
    private var onChanged: (() -> Unit)? = null
    @Volatile private var running = false

    override fun isAvailable(): Boolean = try {
        GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(ctx) == ConnectionResult.SUCCESS
    } catch (_: Exception) {
        false
    }

    override fun neighborCount(): Int = connected.size

    override fun start(onPacket: (fromId: String, data: ByteArray) -> Unit, onNeighborsChanged: () -> Unit) {
        this.onPacket = onPacket
        this.onChanged = onNeighborsChanged
        running = true
        val myName = Integer.toHexString(myId)
        try {
            client.startAdvertising(
                myName,
                SERVICE_ID,
                lifecycle,
                AdvertisingOptions.Builder().setStrategy(Strategy.P2P_CLUSTER).build()
            )
            client.startDiscovery(
                SERVICE_ID,
                discovery,
                DiscoveryOptions.Builder().setStrategy(Strategy.P2P_CLUSTER).build()
            )
        } catch (_: SecurityException) {
            running = false
        } catch (_: Exception) {
        }
    }

    override fun stop() {
        running = false
        try { client.stopAdvertising() } catch (_: Exception) {}
        try { client.stopDiscovery() } catch (_: Exception) {}
        try { client.stopAllEndpoints() } catch (_: Exception) {}
        connected.clear()
        pending.clear()
        onChanged?.invoke()
    }

    override fun send(data: ByteArray, exceptId: String?) {
        if (!running || connected.isEmpty()) return
        val targets = connected.filter { it != exceptId }
        if (targets.isEmpty()) return
        try {
            client.sendPayload(targets, Payload.fromBytes(data))
        } catch (_: Exception) {}
    }

    private val payloads = object : PayloadCallback() {
        override fun onPayloadReceived(id: String, payload: Payload) {
            payload.asBytes()?.let { onPacket?.invoke(id, it) }
        }
        override fun onPayloadTransferUpdate(id: String, update: PayloadTransferUpdate) {}
    }

    private val discovery = object : EndpointDiscoveryCallback() {
        override fun onEndpointFound(id: String, info: DiscoveredEndpointInfo) {
            if (!running || connected.size + pending.size >= MAX_PEERS) return
            val theirId = info.endpointName.toLongOrNull(16)?.toInt() ?: 0
            // Desempate determinista para evitar colisiones simultáneas
            if (myId <= theirId && theirId != 0) return
            if (connected.contains(id) || !pending.add(id)) return
            try {
                client.requestConnection(Integer.toHexString(myId), id, lifecycle)
            } catch (_: Exception) {
                pending.remove(id)
            }
        }

        override fun onEndpointLost(id: String) {
            pending.remove(id)
        }
    }

    private val lifecycle = object : ConnectionLifecycleCallback() {
        override fun onConnectionInitiated(id: String, info: ConnectionInfo) {
            try {
                client.acceptConnection(id, payloads)
            } catch (_: Exception) {
                pending.remove(id)
            }
        }

        override fun onConnectionResult(id: String, result: ConnectionResolution) {
            pending.remove(id)
            if (result.status.isSuccess) {
                connected.add(id)
                onChanged?.invoke()
            }
        }

        override fun onDisconnected(id: String) {
            pending.remove(id)
            if (connected.remove(id)) onChanged?.invoke()
        }
    }
}
