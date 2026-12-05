package com.viplhim.app.security

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.security.spec.X509EncodedKeySpec
import java.util.concurrent.ConcurrentHashMap

class Identity(ctx: Context) {
    class Peer(val name: String, val pub: ByteArray, val trusted: Boolean = false)
    enum class Learned { NEW, SAME, CHANGED }

    companion object {
        private const val ALIAS = "viplhim_identity"
    }

    private val prefs = ctx.getSharedPreferences("identity", Context.MODE_PRIVATE)
    private val ks: KeyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    val peers = ConcurrentHashMap<Int, Peer>()
    val userId: Int

    var name: String
        get() = prefs.getString("name", "Sin nombre") ?: "Sin nombre"
        set(v) {
            val clean = v.replace("|", " ").replace(";", " ").trim().take(16)
            if (clean.isNotEmpty()) prefs.edit().putString("name", clean).apply()
        }

    init {
        var id = prefs.getInt("uid", 0)
        if (id == 0) {
            id = SecureRandom().nextInt() or 1
            prefs.edit().putInt("uid", id).apply()
        }
        userId = id
        if (!ks.containsAlias(ALIAS)) {
            val gen = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore")
            gen.initialize(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN)
                    .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                    .setDigests(KeyProperties.DIGEST_SHA256)
                    .build()
            )
            gen.generateKeyPair()
        }
        loadPeers()
    }

    @Synchronized
    fun nextEpoch(): Short {
        val e = (prefs.getInt("epoch", 0) + 1) and 0xFFFF
        prefs.edit().putInt("epoch", e).commit()
        return e.toShort()
    }

    fun publicKey(): ByteArray = ks.getCertificate(ALIAS).publicKey.encoded
    fun myFingerprint(): String = MeshCrypto.fingerprint(publicKey())

    fun sign(data: ByteArray): ByteArray {
        val s = Signature.getInstance("SHA256withECDSA")
        s.initSign(ks.getKey(ALIAS, null) as PrivateKey)
        s.update(data)
        return s.sign()
    }

    fun verify(pub: ByteArray, data: ByteArray, sig: ByteArray): Boolean = try {
        val key = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(pub))
        val s = Signature.getInstance("SHA256withECDSA")
        s.initVerify(key)
        s.update(data)
        s.verify(sig)
    } catch (_: Exception) {
        false
    }

    /** Confianza en el primer uso (TOFU). Si la clave cambia no se pisa automáticamente. */
    fun learn(origin: Int, name: String, pub: ByteArray): Learned {
        val old = peers[origin]
        if (old == null) {
            peers[origin] = Peer(name, pub, false)
            savePeers()
            return Learned.NEW
        }
        if (!old.pub.contentEquals(pub)) return Learned.CHANGED
        if (old.name != name) {
            peers[origin] = Peer(name, pub, old.trusted)
            savePeers()
        }
        return Learned.SAME
    }

    /** Permite aceptar una clave nueva tras verificarla en persona. */
    fun acceptChangedKey(origin: Int, name: String, pub: ByteArray) {
        peers[origin] = Peer(name, pub, true)
        savePeers()
    }

    fun markTrusted(origin: Int, trusted: Boolean = true) {
        val old = peers[origin] ?: return
        peers[origin] = Peer(old.name, old.pub, trusted)
        savePeers()
    }

    private fun loadPeers() {
        val raw = prefs.getString("peers", "") ?: ""
        if (raw.isEmpty()) return
        raw.split(";").forEach { line ->
            val p = line.split("|")
            if (p.size >= 3) {
                try {
                    val uid = p[0].toInt()
                    val pub = Base64.decode(p[2], Base64.NO_WRAP)
                    val trusted = p.getOrNull(3) == "1"
                    peers[uid] = Peer(p[1], pub, trusted)
                } catch (_: Exception) {}
            }
        }
    }

    private fun savePeers() {
        val s = peers.entries.joinToString(";") {
            "${it.key}|${it.value.name}|${Base64.encodeToString(it.value.pub, Base64.NO_WRAP)}|${if (it.value.trusted) "1" else "0"}"
        }
        prefs.edit().putString("peers", s).apply()
    }
}
