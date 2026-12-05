package com.viplhim.app.mesh

import android.annotation.SuppressLint
import android.bluetooth.*
import android.bluetooth.le.*
import android.content.Context
import android.os.Build
import android.os.ParcelUuid
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

@SuppressLint("MissingPermission")
class BleTransport(
    private val ctx: Context,
    private val myId: Int,
    private val batterySaver: Boolean = false
) : Transport {
    companion object {
        val SERVICE: UUID = UUID.fromString("7f3a1c10-5b2e-4d7a-9c11-0a1b2c3d4e5f")
        val CHAR: UUID = UUID.fromString("7f3a1c11-5b2e-4d7a-9c11-0a1b2c3d4e5f")
        private val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        private const val COMPANY = 0xFFFF
        private const val MAX_LINKS = 3
        private const val DEFAULT_CHUNK = 180
    }

    override val name = "BLE"
    private val manager = ctx.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    private val adapter get() = manager?.adapter
    private var server: BluetoothGattServer? = null
    private var serverChar: BluetoothGattCharacteristic? = null
    private val clients = ConcurrentHashMap<String, Pair<BluetoothGatt, BluetoothGattCharacteristic>>()
    private val inbound = ConcurrentHashMap<String, BluetoothDevice>()
    private val connecting = ConcurrentHashMap.newKeySet<String>()
    private val mtus = ConcurrentHashMap<String, Int>()
    private val reassembly = ConcurrentHashMap<String, Pair<Int, ByteArrayOutputStream>>()
    private val msgSeq = AtomicInteger(0)
    private var io = Executors.newSingleThreadExecutor()
    private var onPacket: ((String, ByteArray) -> Unit)? = null
    private var onChanged: (() -> Unit)? = null
    @Volatile private var running = false

    override fun isAvailable(): Boolean = try {
        val a = adapter
        a != null && a.isEnabled && a.bluetoothLeAdvertiser != null
    } catch (_: SecurityException) {
        false
    }

    override fun neighborCount(): Int = clients.size + inbound.size

    override fun start(onPacket: (fromId: String, data: ByteArray) -> Unit, onNeighborsChanged: () -> Unit) {
        this.onPacket = onPacket
        this.onChanged = onNeighborsChanged
        if (io.isShutdown) io = Executors.newSingleThreadExecutor()
        running = true
        try {
            startServer()
            startAdvertising()
            startScan()
        } catch (_: SecurityException) {
            running = false
        } catch (_: Exception) {}
    }

    override fun stop() {
        running = false
        try { adapter?.bluetoothLeScanner?.stopScan(scanCallback) } catch (_: Exception) {}
        try { adapter?.bluetoothLeAdvertiser?.stopAdvertising(advCallback) } catch (_: Exception) {}
        for ((_, link) in clients) {
            try { link.first.close() } catch (_: Exception) {}
        }
        clients.clear()
        inbound.clear()
        connecting.clear()
        mtus.clear()
        reassembly.clear()
        try { server?.close() } catch (_: Exception) {}
        server = null
        io.shutdownNow()
        onChanged?.invoke()
    }

    override fun send(data: ByteArray, exceptId: String?) {
        if (!running || io.isShutdown) return
        val id = msgSeq.incrementAndGet() and 0x3F
        try {
            io.execute {
                for ((addr, link) in clients) {
                    if (addr == exceptId || !running) continue
                    val chunkSize = ((mtus[addr] ?: 23) - 4).coerceIn(18, DEFAULT_CHUNK)
                    for (chunk in chunkPacket(id, data, chunkSize)) {
                        write(link.first, link.second, chunk)
                    }
                }
                for ((addr, dev) in inbound) {
                    if (addr == exceptId || !running) continue
                    val chunkSize = ((mtus[addr] ?: 23) - 4).coerceIn(18, DEFAULT_CHUNK)
                    for (chunk in chunkPacket(id, data, chunkSize)) {
                        notify(dev, chunk)
                    }
                }
            }
        } catch (_: Exception) {}
    }

    private fun chunkPacket(msgId: Int, data: ByteArray, maxChunk: Int): List<ByteArray> {
        if (data.isEmpty()) return emptyList()
        val out = ArrayList<ByteArray>()
        var offset = 0
        while (offset < data.size) {
            val end = minOf(offset + maxChunk, data.size)
            val isStart = offset == 0
            val isEnd = end == data.size
            val hdr = (msgId and 0x3F) or (if (isStart) 0x80 else 0) or (if (isEnd) 0x40 else 0)
            val slice = ByteArray(1 + (end - offset))
            slice[0] = hdr.toByte()
            System.arraycopy(data, offset, slice, 1, end - offset)
            out.add(slice)
            offset = end
        }
        return out
    }

    private fun handleChunk(fromAddr: String, raw: ByteArray) {
        if (raw.size < 2) return
        val hdr = raw[0].toInt() and 0xFF
        val isStart = (hdr and 0x80) != 0
        val isEnd = (hdr and 0x40) != 0
        val msgId = hdr and 0x3F
        if (isStart && isEnd) {
            onPacket?.invoke(fromAddr, raw.copyOfRange(1, raw.size))
            return
        }
        if (isStart) {
            val buf = ByteArrayOutputStream()
            buf.write(raw, 1, raw.size - 1)
            reassembly[fromAddr] = msgId to buf
            return
        }
        val current = reassembly[fromAddr] ?: return
        if (current.first != msgId) {
            reassembly.remove(fromAddr)
            return
        }
        if (current.second.size() + raw.size > 4096) {
            reassembly.remove(fromAddr)
            return
        }
        current.second.write(raw, 1, raw.size - 1)
        if (isEnd) {
            reassembly.remove(fromAddr)
            onPacket?.invoke(fromAddr, current.second.toByteArray())
        }
    }

    private fun write(g: BluetoothGatt, c: BluetoothGattCharacteristic, data: ByteArray) {
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                g.writeCharacteristic(c, data, BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE)
            } else {
                @Suppress("DEPRECATION")
                c.writeType = BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
                @Suppress("DEPRECATION")
                c.value = data
                @Suppress("DEPRECATION")
                g.writeCharacteristic(c)
            }
        } catch (_: Exception) {}
    }

    private fun notify(d: BluetoothDevice, data: ByteArray) {
        val c = serverChar ?: return
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                server?.notifyCharacteristicChanged(d, c, false, data)
            } else {
                @Suppress("DEPRECATION")
                c.value = data
                @Suppress("DEPRECATION")
                server?.notifyCharacteristicChanged(d, c, false)
            }
        } catch (_: Exception) {}
    }

    private fun startServer() {
        val m = manager ?: return
        server = m.openGattServer(ctx, serverCallback)
        val ch = BluetoothGattCharacteristic(
            CHAR,
            BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE or BluetoothGattCharacteristic.PROPERTY_NOTIFY,
            BluetoothGattCharacteristic.PERMISSION_WRITE
        )
        ch.addDescriptor(
            BluetoothGattDescriptor(
                CCCD,
                BluetoothGattDescriptor.PERMISSION_READ or BluetoothGattDescriptor.PERMISSION_WRITE
            )
        )
        val svc = BluetoothGattService(SERVICE, BluetoothGattService.SERVICE_TYPE_PRIMARY)
        svc.addCharacteristic(ch)
        server?.addService(svc)
        serverChar = ch
    }

    private val serverCallback = object : BluetoothGattServerCallback() {
        override fun onMtuChanged(device: BluetoothDevice, mtu: Int) {
            mtus[device.address] = mtu
        }

        override fun onConnectionStateChange(device: BluetoothDevice, status: Int, newState: Int) {
            if (newState != BluetoothProfile.STATE_CONNECTED) {
                mtus.remove(device.address)
                reassembly.remove(device.address)
                if (inbound.remove(device.address) != null) onChanged?.invoke()
            }
        }

        override fun onDescriptorWriteRequest(
            device: BluetoothDevice,
            requestId: Int,
            descriptor: BluetoothGattDescriptor,
            preparedWrite: Boolean,
            responseNeeded: Boolean,
            offset: Int,
            value: ByteArray
        ) {
            if (responseNeeded) server?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, 0, null)
            if (value.contentEquals(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)) {
                inbound[device.address] = device
                onChanged?.invoke()
            }
        }

        override fun onCharacteristicWriteRequest(
            device: BluetoothDevice,
            requestId: Int,
            characteristic: BluetoothGattCharacteristic,
            preparedWrite: Boolean,
            responseNeeded: Boolean,
            offset: Int,
            value: ByteArray
        ) {
            if (responseNeeded) server?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, 0, null)
            handleChunk(device.address, value)
        }
    }

    private val advCallback = object : AdvertiseCallback() {}

    private fun startAdvertising() {
        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(if (batterySaver) AdvertiseSettings.ADVERTISE_MODE_BALANCED else AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
            .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH)
            .setConnectable(true)
            .build()
        val data = AdvertiseData.Builder().setIncludeDeviceName(false).addServiceUuid(ParcelUuid(SERVICE)).build()
        val resp = AdvertiseData.Builder().setIncludeDeviceName(false)
            .addManufacturerData(COMPANY, ByteBuffer.allocate(4).putInt(myId).array()).build()
        adapter?.bluetoothLeAdvertiser?.startAdvertising(settings, data, resp, advCallback)
    }

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            if (!running) return
            val md = result.scanRecord?.getManufacturerSpecificData(COMPANY) ?: return
            if (md.size < 4) return
            val theirId = ByteBuffer.wrap(md).int
            val addr = result.device.address
            if (myId <= theirId) return
            if (clients.size + inbound.size + connecting.size >= MAX_LINKS) return
            if (clients.containsKey(addr) || !connecting.add(addr)) return
            try {
                result.device.connectGatt(ctx, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
            } catch (_: Exception) {
                connecting.remove(addr)
            }
        }
    }

    private fun startScan() {
        val filter = ScanFilter.Builder().setServiceUuid(ParcelUuid(SERVICE)).build()
        val settings = ScanSettings.Builder()
            .setScanMode(if (batterySaver) ScanSettings.SCAN_MODE_BALANCED else ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()
        adapter?.bluetoothLeScanner?.startScan(listOf(filter), settings, scanCallback)
    }

    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                g.requestMtu(247)
            } else {
                connecting.remove(g.device.address)
                clients.remove(g.device.address)
                mtus.remove(g.device.address)
                reassembly.remove(g.device.address)
                try { g.close() } catch (_: Exception) {}
                onChanged?.invoke()
            }
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
            mtus[g.device.address] = mtu
            g.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH)
            g.discoverServices()
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            val ch = g.getService(SERVICE)?.getCharacteristic(CHAR)
            if (ch == null) {
                g.disconnect()
                return
            }
            g.setCharacteristicNotification(ch, true)
            val d = ch.getDescriptor(CCCD)
            clients[g.device.address] = g to ch
            if (d == null) {
                connecting.remove(g.device.address)
                onChanged?.invoke()
                return
            }
            if (Build.VERSION.SDK_INT >= 33) {
                g.writeDescriptor(d, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
            } else {
                @Suppress("DEPRECATION")
                d.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                @Suppress("DEPRECATION")
                g.writeDescriptor(d)
            }
        }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
            connecting.remove(g.device.address)
            onChanged?.invoke()
        }

        @Deprecated("Android 12 y anteriores")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            @Suppress("DEPRECATION")
            c.value?.let { handleChunk(g.device.address, it) }
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
            handleChunk(g.device.address, value)
        }
    }
}
