package com.viplhim.app.security

import android.util.Base64
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

class MeshCrypto {
    companion object {
        const val MAC_LEN = 8
        const val GENERAL = 1
        const val MAX_CHANNELS = 16
        private const val TAG_BITS = 128
        private const val FLAGS = Base64.NO_WRAP or Base64.URL_SAFE

        fun randomKey(): ByteArray = ByteArray(32).also { SecureRandom().nextBytes(it) }

        fun enc(b: ByteArray): String = Base64.encodeToString(b, FLAGS)

        fun dec(s: String): ByteArray = Base64.decode(s.trim(), FLAGS).also {
            require(it.size == 32) { "Clave inválida: se esperan 32 bytes" }
        }

        fun decOrNull(s: String): ByteArray? = try { dec(s) } catch (_: Exception) { null }

        fun hex(b: ByteArray): String = b.joinToString("") { "%02x".format(it) }

        /** Huella legible de 12 dígitos para verificar identidad cara a cara. */
        fun fingerprint(pubKey: ByteArray): String {
            val h = MessageDigest.getInstance("SHA-256").digest(pubKey)
            return (0 until 6).joinToString("-") { i ->
                val v = ((h[i * 2].toInt() and 0xFF) shl 8) or (h[i * 2 + 1].toInt() and 0xFF)
                "%04d".format(v % 10000)
            }
        }
    }

    private var kNet: SecretKeySpec? = null
    private var wifiTag: ByteArray? = null
    private var wifiPassphrase: String? = null
    private val material = ConcurrentHashMap<Int, ByteArray>()
    private val audioKeys = ConcurrentHashMap<Int, SecretKeySpec>()

    fun hasNetwork(): Boolean = kNet != null
    fun hasKey(channel: Int): Boolean = audioKeys.containsKey(channel)

    /** El canal 1 (General) sale de la clave de red. Los demás exigen su propio secreto. */
    fun install(master: ByteArray, blindRepeater: Boolean, secrets: Map<Int, ByteArray>) {
        kNet = SecretKeySpec(hkdf(master, "viplhim-net"), "HmacSHA256")
        wifiTag = hkdf(master, "viplhim-room-${GENERAL}").copyOf(8)
        wifiPassphrase = hex(hkdf(master, "viplhim-wifi-aware")).take(63)
        material.clear()
        audioKeys.clear()
        if (blindRepeater) return
        material[GENERAL] = master
        for ((c, s) in secrets) {
            if (c in 2..MAX_CHANNELS) material[c] = s
        }
        for ((c, m) in material) {
            audioKeys[c] = SecretKeySpec(hkdf(m, "viplhim-aud-$c"), "AES")
        }
    }

    fun roomId(channel: Int): String? =
        material[channel]?.let { hex(hkdf(it, "viplhim-room-$channel")).take(16) }

    fun serverKey(channel: Int): ByteArray? =
        material[channel]?.let { hkdf(it, "viplhim-srv-$channel") }

    /** Identificador de descubrimiento no secreto; nunca expone la clave del grupo. */
    fun wifiAwareTag(): ByteArray? = wifiTag?.copyOf()

    /** PSK derivada para cifrar el enlace Wi-Fi Aware, independiente de la clave de mensajes. */
    fun wifiAwarePassphrase(): String? = wifiPassphrase

    private fun hkdf(ikm: ByteArray, info: String): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(ByteArray(32), "HmacSHA256"))
        val prk = mac.doFinal(ikm)
        mac.init(SecretKeySpec(prk, "HmacSHA256"))
        mac.update(info.toByteArray(Charsets.UTF_8))
        mac.update(1.toByte())
        return mac.doFinal()
    }

    private fun nonce(origin: Int, epoch: Short, seq: Int): ByteArray =
        ByteBuffer.allocate(12).putInt(origin).putInt(seq).putShort(epoch).putShort(0).array()

    fun encrypt(channel: Int, plain: ByteArray, aad: ByteArray, origin: Int, epoch: Short, seq: Int): ByteArray? {
        val key = audioKeys[channel] ?: return null
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(TAG_BITS, nonce(origin, epoch, seq)))
        c.updateAAD(aad)
        return c.doFinal(plain)
    }

    fun decrypt(channel: Int, data: ByteArray, aad: ByteArray, origin: Int, epoch: Short, seq: Int): ByteArray? {
        val key = audioKeys[channel] ?: return null
        return try {
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, nonce(origin, epoch, seq)))
            c.updateAAD(aad)
            c.doFinal(data)
        } catch (_: Exception) {
            null
        }
    }

    /** MAC de red: lo verifican todos los nodos, también los repetidores ciegos. */
    fun netMac(data: ByteArray): ByteArray? {
        val key = kNet ?: return null
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(key)
        return mac.doFinal(data).copyOf(MAC_LEN)
    }
}
