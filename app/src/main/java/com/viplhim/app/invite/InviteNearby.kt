package com.viplhim.app.invite

import android.content.Context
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

private const val INVITE_SERVICE = "com.viplhim.app.invite.v1"

class InviteHost(
    ctx: Context,
    private val ask: (id: String, who: String, digits: String) -> Unit,
    private val make: (role: String) -> ByteArray?
) {
    private val client = Nearby.getConnectionsClient(ctx)
    private val approved = ConcurrentHashMap<String, String>()

    @Volatile var autoRole: String? = null
    @Volatile var running = false

    fun start(orgName: String) {
        running = true
        try {
            client.startAdvertising(
                orgName,
                INVITE_SERVICE,
                lifecycle,
                AdvertisingOptions.Builder().setStrategy(Strategy.P2P_STAR).build()
            )
        } catch (_: SecurityException) {
            running = false
        } catch (_: Exception) {}
    }

    fun stop() {
        running = false
        autoRole = null
        try { client.stopAdvertising() } catch (_: Exception) {}
        try { client.stopAllEndpoints() } catch (_: Exception) {}
        approved.clear()
    }

    fun approve(id: String, role: String) {
        approved[id] = role
        try { client.acceptConnection(id, noPayload) } catch (_: Exception) { approved.remove(id) }
    }

    fun reject(id: String) {
        try { client.rejectConnection(id) } catch (_: Exception) {}
    }

    private val noPayload = object : PayloadCallback() {
        override fun onPayloadReceived(id: String, payload: Payload) {}
        override fun onPayloadTransferUpdate(id: String, update: PayloadTransferUpdate) {}
    }

    private val lifecycle = object : ConnectionLifecycleCallback() {
        override fun onConnectionInitiated(id: String, info: ConnectionInfo) {
            val auto = autoRole
            if (auto != null) approve(id, auto) else ask(id, info.endpointName, info.authenticationDigits)
        }

        override fun onConnectionResult(id: String, result: ConnectionResolution) {
            val role = approved.remove(id) ?: return
            if (result.status.isSuccess) {
                make(role)?.let { client.sendPayload(id, Payload.fromBytes(it)) }
            }
        }

        override fun onDisconnected(id: String) {
            approved.remove(id)
        }
    }
}

class InviteJoiner(
    ctx: Context,
    private val myName: String,
    private val onFound: (id: String, org: String) -> Unit,
    private val onDigits: (digits: String) -> Unit,
    private val onInvite: (bytes: ByteArray) -> Unit
) {
    private val client = Nearby.getConnectionsClient(ctx)
    private val seen = ConcurrentHashMap.newKeySet<String>()

    fun start() {
        try {
            client.startDiscovery(
                INVITE_SERVICE,
                discovery,
                DiscoveryOptions.Builder().setStrategy(Strategy.P2P_STAR).build()
            )
        } catch (_: SecurityException) {
        } catch (_: Exception) {}
    }

    fun stop() {
        try { client.stopDiscovery() } catch (_: Exception) {}
        try { client.stopAllEndpoints() } catch (_: Exception) {}
        seen.clear()
    }

    fun request(id: String) {
        try { client.requestConnection(myName, id, lifecycle) } catch (_: Exception) {}
    }

    private val discovery = object : EndpointDiscoveryCallback() {
        override fun onEndpointFound(id: String, info: DiscoveredEndpointInfo) {
            if (seen.add(id)) onFound(id, info.endpointName)
        }

        override fun onEndpointLost(id: String) {
            seen.remove(id)
        }
    }

    private val payloads = object : PayloadCallback() {
        override fun onPayloadReceived(id: String, payload: Payload) {
            payload.asBytes()?.let {
                onInvite(it)
                try { client.disconnectFromEndpoint(id) } catch (_: Exception) {}
            }
        }

        override fun onPayloadTransferUpdate(id: String, update: PayloadTransferUpdate) {}
    }

    private val lifecycle = object : ConnectionLifecycleCallback() {
        override fun onConnectionInitiated(id: String, info: ConnectionInfo) {
            onDigits(info.authenticationDigits)
            try { client.acceptConnection(id, payloads) } catch (_: Exception) {}
        }

        override fun onConnectionResult(id: String, result: ConnectionResolution) {}
        override fun onDisconnected(id: String) {}
    }
}
