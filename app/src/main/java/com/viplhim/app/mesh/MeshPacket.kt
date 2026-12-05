package com.viplhim.app.mesh

import java.nio.ByteBuffer

object PacketType {
    const val VOICE: Byte = 0
    const val EOT: Byte = 1
    const val ALERT: Byte = 2
    const val IDENT: Byte = 3
    const val ACK: Byte = 4
    const val TEXT: Byte = 5
    const val MODULE: Byte = 6
}

class MeshPacket(
    val type: Byte,
    val channel: Byte,
    val ttl: Byte,
    val origin: Int,
    val seq: Int,
    val epoch: Short,
    val payload: ByteArray,
    val mac: ByteArray
) {
    companion object {
        const val VERSION: Byte = 1
        private const val HEADER_LEN = 16

        fun parse(raw: ByteArray, macLen: Int): MeshPacket? {
            if (raw.size < HEADER_LEN + macLen) return null
            val b = ByteBuffer.wrap(raw)
            val ver = b.get()
            if (ver != VERSION) return null
            val type = b.get()
            val ch = b.get()
            val ttl = b.get()
            val origin = b.int
            val seq = b.int
            val epoch = b.short
            val plen = b.short.toInt() and 0xFFFF
            if (raw.size != HEADER_LEN + plen + macLen) return null
            val payload = ByteArray(plen)
            b.get(payload)
            val mac = ByteArray(macLen)
            b.get(mac)
            return MeshPacket(type, ch, ttl, origin, seq, epoch, payload, mac)
        }
    }

    fun authHeader(): ByteArray =
        ByteBuffer.allocate(13)
            .put(VERSION)
            .put(type)
            .put(channel)
            .putInt(origin)
            .putInt(seq)
            .putShort(epoch)
            .array()

    fun macInput(): ByteArray =
        ByteBuffer.allocate(15 + payload.size)
            .put(VERSION)
            .put(type)
            .put(channel)
            .putInt(origin)
            .putInt(seq)
            .putShort(epoch)
            .putShort(payload.size.toShort())
            .put(payload)
            .array()

    fun withTtl(newTtl: Byte): MeshPacket =
        MeshPacket(type, channel, newTtl, origin, seq, epoch, payload, mac)

    fun toBytes(): ByteArray =
        ByteBuffer.allocate(HEADER_LEN + payload.size + mac.size)
            .put(VERSION)
            .put(type)
            .put(channel)
            .put(ttl)
            .putInt(origin)
            .putInt(seq)
            .putShort(epoch)
            .putShort(payload.size.toShort())
            .put(payload)
            .put(mac)
            .array()
}
