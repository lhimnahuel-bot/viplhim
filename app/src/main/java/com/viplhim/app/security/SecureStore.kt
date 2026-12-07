package com.viplhim.app.security

import android.content.Context
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import org.json.JSONArray
import org.json.JSONObject

class SecureStore(ctx: Context) {
    data class GroupSlot(
        val id: String,
        val name: String,
        val master: String,
        val admin: Boolean,
        val blind: Boolean,
        val channel: Int,
        val orgJson: String,
        val secrets: String
    )

    private val p = EncryptedSharedPreferences.create(
        ctx,
        "viplhim_secure",
        MasterKey.Builder(ctx).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
    )

    var master: String?
        get() = p.getString("master", null)
        set(v) { p.edit().putString("master", v).apply() }

    var blind: Boolean
        get() = p.getBoolean("blind", false)
        set(v) { p.edit().putBoolean("blind", v).apply() }

    var admin: Boolean
        get() = p.getBoolean("admin", false)
        set(v) { p.edit().putBoolean("admin", v).apply() }

    var channel: Int
        get() = p.getInt("channel", 1)
        set(v) { p.edit().putInt("channel", v).apply() }

    var orgJson: String?
        get() = p.getString("org", null)
        set(v) { p.edit().putString("org", v).apply() }

    var activeGroupId: String?
        get() = p.getString("active_group", null)
        set(v) { p.edit().putString("active_group", v).apply() }

    var batterySaver: Boolean
        get() = p.getBoolean("battery_saver", false)
        set(v) { p.edit().putBoolean("battery_saver", v).apply() }

    var bleBackup: Boolean
        get() = p.getBoolean("ble_backup", false)
        set(v) { p.edit().putBoolean("ble_backup", v).apply() }

    var shareGpsOnAlert: Boolean
        get() = p.getBoolean("gps_alert", false)
        set(v) { p.edit().putBoolean("gps_alert", v).apply() }

    fun privateMap(): Map<Int, String> =
        (p.getString("secrets", "") ?: "").split(";").mapNotNull {
            val a = it.split(":")
            if (a.size == 2) a[0].toIntOrNull()?.let { c -> c to a[1] } else null
        }.toMap()

    fun setSecret(channel: Int, b64: String) {
        val m = privateMap().toMutableMap()
        m[channel] = b64
        p.edit().putString("secrets", m.entries.joinToString(";") { "${it.key}:${it.value}" }).apply()
    }

    fun clearSecrets() {
        p.edit().putString("secrets", "").apply()
    }

    // ---- Persistencia de épocas anti-repetición (sobrevive reinicios) ----
    fun loadEpochs(): Map<Int, Short> {
        val raw = p.getString("epochs", "") ?: ""
        if (raw.isEmpty()) return emptyMap()
        val out = HashMap<Int, Short>()
        raw.split(";").forEach { entry ->
            val kv = entry.split(":")
            if (kv.size == 2) {
                val id = kv[0].toIntOrNull()
                val ep = kv[1].toIntOrNull()
                if (id != null && ep != null) out[id] = ep.toShort()
            }
        }
        return out
    }

    fun saveEpoch(origin: Int, epoch: Short) {
        val m = loadEpochs().toMutableMap()
        m[origin] = epoch
        // Mantiene hasta 200 nodos recientes para no crecer sin límite
        val trimmed = if (m.size > 200) m.entries.take(200) else m.entries
        p.edit().putString("epochs", trimmed.joinToString(";") { "${it.key}:${it.value.toInt() and 0xFFFF}" }).apply()
    }

    // ---- Historial de mensajes cifrado ----
    fun loadChatLog(): List<String> {
        val raw = p.getString("chat_log", null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { arr.getString(it) }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun saveChatLog(lines: List<String>) {
        val arr = JSONArray()
        lines.takeLast(50).forEach { arr.put(it) }
        p.edit().putString("chat_log", arr.toString()).apply()
    }

    // ---- Multi-grupo / Multi-organización ----
    fun listGroups(): List<GroupSlot> {
        val raw = p.getString("groups_list", null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                GroupSlot(
                    id = o.getString("id"),
                    name = o.getString("name"),
                    master = o.getString("master"),
                    admin = o.getBoolean("admin"),
                    blind = o.optBoolean("blind", false),
                    channel = o.optInt("channel", 1),
                    orgJson = o.getString("orgJson"),
                    secrets = o.optString("secrets", "")
                )
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun writeGroups(list: List<GroupSlot>) {
        val arr = JSONArray()
        for (g in list) {
            arr.put(
                JSONObject()
                    .put("id", g.id)
                    .put("name", g.name)
                    .put("master", g.master)
                    .put("admin", g.admin)
                    .put("blind", g.blind)
                    .put("channel", g.channel)
                    .put("orgJson", g.orgJson)
                    .put("secrets", g.secrets)
            )
        }
        p.edit().putString("groups_list", arr.toString()).apply()
    }

    fun saveCurrentGroup(groupId: String, name: String) {
        val m = master ?: return
        val oj = orgJson ?: return
        val sec = p.getString("secrets", "") ?: ""
        val slot = GroupSlot(groupId, name, m, admin, blind, channel, oj, sec)
        val list = listGroups().filterNot { it.id == groupId }.toMutableList()
        list.add(0, slot)
        writeGroups(list.take(15))
        activeGroupId = groupId
    }

    fun switchGroup(groupId: String): Boolean {
        val g = listGroups().firstOrNull { it.id == groupId } ?: return false
        master = g.master
        admin = g.admin
        blind = g.blind
        channel = g.channel
        orgJson = g.orgJson
        p.edit().putString("secrets", g.secrets).apply()
        activeGroupId = g.id
        return true
    }

    fun deleteGroup(groupId: String) {
        val list = listGroups().filterNot { it.id == groupId }
        writeGroups(list)
        if (activeGroupId == groupId) {
            if (list.isNotEmpty()) {
                switchGroup(list.first().id)
            } else {
                master = null
                orgJson = null
                clearSecrets()
                admin = false
                activeGroupId = null
            }
        }
    }

    fun removeSavedGroup(groupId: String) {
        writeGroups(listGroups().filterNot { it.id == groupId })
    }
}
