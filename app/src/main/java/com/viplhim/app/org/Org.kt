package com.viplhim.app.org

import android.util.Base64
import com.viplhim.app.security.MeshCrypto
import com.viplhim.app.security.SecureStore
import org.json.JSONArray
import org.json.JSONObject

class ChannelDef(val n: Int, val name: String, val server: String?)

data class QuickButtonDef(
    val id: String,
    val label: String,
    val message: String,
    val channel: Int = 1,
    val isUrgent: Boolean = false
)

data class ChecklistItemDef(
    val id: String,
    val text: String,
    val done: Boolean = false
)

data class ModuleConfig(
    val quickButtonsEnabled: Boolean = true,
    val checklistEnabled: Boolean = true,
    val customRoles: List<Templates.Role> = emptyList(),
    val quickButtons: List<QuickButtonDef> = emptyList(),
    val checklist: List<ChecklistItemDef> = emptyList()
)

class Org(
    val name: String,
    val template: String,
    val channels: List<ChannelDef>,
    val modules: ModuleConfig = ModuleConfig()
)

class Invite(
    val org: Org,
    val master: ByteArray,
    val secrets: Map<Int, ByteArray>,
    val expires: Long,
    val role: String
)

object Templates {
    class Role(val name: String, val channels: List<Int>)
    class Tpl(
        val id: String,
        val title: String,
        val channels: List<String>,
        val roles: List<Role>,
        val defaultButtons: List<QuickButtonDef> = emptyList(),
        val description: String = "",
        val defaultChecklist: List<ChecklistItemDef> = emptyList()
    )

    val all: List<Tpl> = listOf(
        Tpl(
            "grupo", "Grupo privado rápido",
            listOf("General", "Privado", "Emergencias"),
            listOf(
                Role("Miembro (todos los canales)", listOf(1, 2, 3)),
                Role("Solo General y Emergencias", listOf(1, 3))
            ),
            listOf(
                QuickButtonDef("b1", "Llegué bien", "Confirmo que llegué bien.", 1, false),
                QuickButtonDef("b2", "Necesito ayuda", "Necesito asistencia en mi ubicación.", 3, true)
            )
        ),
        Tpl(
            "pyme", "Empresa / PyME / Comercio",
            listOf("General", "Caja / Ventas", "Depósito / Stock", "Reparto", "Gerencia"),
            listOf(
                Role("Dueño / Encargado", listOf(1, 2, 3, 4, 5)),
                Role("Vendedor / Caja", listOf(1, 2, 3)),
                Role("Depósito / Reparto", listOf(1, 3, 4))
            ),
            listOf(
                QuickButtonDef("p1", "Pedido listo", "Pedido listo para retirar o entregar.", 1, false),
                QuickButtonDef("p2", "Falta stock", "Se requiere reposición urgente de mercadería.", 3, false),
                QuickButtonDef("p3", "Asistencia en caja", "Se solicita encargado en caja.", 2, false)
            ),
            description = "Canales por sector, roles para cada puesto y avisos rápidos para ventas, depósito y reparto.",
            defaultChecklist = listOf(
                ChecklistItemDef("p_open_1", "Apertura: revisar caja y medios de pago"),
                ChecklistItemDef("p_open_2", "Apertura: verificar stock prioritario"),
                ChecklistItemDef("p_close_1", "Cierre: informar ventas y faltantes")
            )
        ),
        Tpl(
            "vecinos", "Barrio / Vecinos",
            listOf("General", "Seguridad / Alerta", "Comisión"),
            listOf(
                Role("Coordinador", listOf(1, 2, 3)),
                Role("Vecino", listOf(1, 2))
            ),
            listOf(
                QuickButtonDef("v1", "Movimiento sospechoso", "Alerta vecinal: movimiento inusual en la cuadra.", 2, true),
                QuickButtonDef("v2", "Corte de servicio", "Aviso de corte de luz/agua en la zona.", 1, false)
            )
        ),
        Tpl(
            "viaje", "Viaje / Salida / Ruta",
            listOf("General", "Coordinación", "Emergencias"),
            listOf(
                Role("Guía / Líder", listOf(1, 2, 3)),
                Role("Participante", listOf(1, 3))
            ),
            listOf(
                QuickButtonDef("r1", "Parada técnica", "Detenemos marcha por parada técnica.", 1, false),
                QuickButtonDef("r2", "Auxilio en ruta", "Solicito auxilio mecánico o médico.", 3, true)
            )
        ),
        Tpl(
            "hogar", "Hogar / Familia",
            listOf("Familia", "Adultos"),
            listOf(Role("Adulto", listOf(1, 2)), Role("Familia", listOf(1))),
            listOf(
                QuickButtonDef("h1", "Ya salgo", "Estoy saliendo hacia casa.", 1, false),
                QuickButtonDef("h2", "Emergencia familiar", "Atención urgente en el hogar.", 1, true)
            )
        ),
        Tpl(
            "hotel", "Hotel",
            listOf("General", "Gerencia", "Recepción", "Limpieza", "Mantenimiento", "Cocina y salón", "Seguridad"),
            listOf(
                Role("Gerencia", listOf(1, 2, 3, 4, 5, 6, 7)),
                Role("Recepción", listOf(1, 3, 4, 5)),
                Role("Limpieza", listOf(1, 4)),
                Role("Mantenimiento", listOf(1, 5)),
                Role("Cocina y salón", listOf(1, 6)),
                Role("Seguridad", listOf(1, 3, 7))
            )
        ),
        Tpl(
            "restaurante", "Restaurante / Gastronomía",
            listOf("General", "Gerencia", "Cocina", "Salón", "Barra", "Delivery"),
            listOf(
                Role("Gerencia", listOf(1, 2, 3, 4, 5, 6)),
                Role("Cocina", listOf(1, 3)),
                Role("Salón", listOf(1, 4, 5)),
                Role("Barra", listOf(1, 5)),
                Role("Delivery", listOf(1, 6))
            ),
            defaultButtons = listOf(
                QuickButtonDef("r_food_1", "Pedido a cocina", "Nuevo pedido. Revisar detalle en el sistema de comandas.", 3),
                QuickButtonDef("r_food_2", "Pedido listo", "Pedido listo para retirar.", 3),
                QuickButtonDef("r_floor_1", "Apoyo en salón", "Se necesita apoyo en salón.", 4),
                QuickButtonDef("r_bar_1", "Reposición de barra", "Solicito reposición en barra.", 5),
                QuickButtonDef("r_delivery_1", "Delivery listo", "Pedido listo para salir.", 6),
                QuickButtonDef("r_manager_1", "Llamar a gerencia", "Solicito contacto de gerencia.", 2, true)
            ),
            description = "Cocina, salón, barra, delivery y gerencia con canales y avisos de un toque. El rol limita qué canales y botones recibe cada puesto.",
            defaultChecklist = listOf(
                ChecklistItemDef("r_open_1", "Apertura: revisar cocina y estaciones"),
                ChecklistItemDef("r_open_2", "Apertura: verificar salón y baños"),
                ChecklistItemDef("r_close_1", "Cierre: confirmar limpieza y equipos"),
                ChecklistItemDef("r_close_2", "Cierre: informar faltantes para el próximo turno")
            )
        ),
        Tpl(
            "estancia", "Estancia / Campo",
            listOf("General", "Administración", "Maquinaria", "Ganadería", "Casa y cocina", "Emergencias"),
            listOf(
                Role("Administración", listOf(1, 2, 3, 4, 5, 6)),
                Role("Maquinaria", listOf(1, 3, 6)),
                Role("Ganadería", listOf(1, 4, 6)),
                Role("Casa y cocina", listOf(1, 5, 6)),
                Role("Peón", listOf(1, 6))
            )
        ),
        Tpl(
            "empresa", "Empresa / Operaciones",
            listOf("General", "Dirección", "Gerentes", "Administración", "Ventas", "Soporte técnico"),
            listOf(
                Role("CEO / Dirección", listOf(1, 2, 3, 4, 5, 6)),
                Role("Gerente", listOf(1, 3, 4, 5, 6)),
                Role("Administración", listOf(1, 4)),
                Role("Ventas", listOf(1, 5)),
                Role("Soporte técnico", listOf(1, 6))
            ),
            defaultButtons = listOf(
                QuickButtonDef("e_start", "Inicio de turno", "Inicio mi turno.", 1),
                QuickButtonDef("e_help", "Pedir apoyo", "Solicito apoyo en mi puesto.", 1),
                QuickButtonDef("e_incident", "Incidencia operativa", "Hay una incidencia operativa; revisar el canal del sector.", 1, true),
                QuickButtonDef("e_close", "Fin de turno", "Finalizo mi turno.", 1)
            ),
            description = "Dirección, gerencia, administración, ventas y soporte. Cada rol recibe sus canales y avisos de trabajo.",
            defaultChecklist = listOf(
                ChecklistItemDef("e_open_1", "Apertura: revisar pendientes del turno"),
                ChecklistItemDef("e_open_2", "Confirmar responsables y disponibilidad"),
                ChecklistItemDef("e_close_1", "Cierre: dejar novedades para el próximo turno")
            )
        ),
        Tpl(
            "fabrica", "Fábrica",
            listOf("General", "Dirección", "Producción", "Mantenimiento", "Calidad", "Seguridad e higiene", "Logística"),
            listOf(
                Role("Dirección", listOf(1, 2, 3, 4, 5, 6, 7)),
                Role("Jefe de planta", listOf(1, 3, 4, 5, 6, 7)),
                Role("Operario", listOf(1, 3)),
                Role("Mantenimiento", listOf(1, 4, 6)),
                Role("Logística", listOf(1, 7))
            )
        ),
        Tpl(
            "escuela", "Escuela",
            listOf("General", "Dirección", "Docentes", "Preceptores", "Administración", "Emergencias"),
            listOf(
                Role("Directivo", listOf(1, 2, 3, 4, 5, 6)),
                Role("Docente", listOf(1, 3, 6)),
                Role("Preceptor", listOf(1, 3, 4, 6)),
                Role("Administrativo", listOf(1, 5, 6))
            )
        )
    )

    fun get(id: String): Tpl = all.firstOrNull { it.id == id } ?: all.first()
}

class OrgManager(private val store: SecureStore) {
    fun org(): Org? = store.orgJson?.let { fromJson(it) }

    fun allRoles(): List<Templates.Role> {
        val o = org() ?: return emptyList()
        return Templates.get(o.template).roles + o.modules.customRoles
    }

    fun roles(): List<String> = allRoles().map { it.name }

    fun create(tplId: String, name: String) {
        val t = Templates.get(tplId)
        val masterBytes = MeshCrypto.randomKey()
        store.master = MeshCrypto.enc(masterBytes)
        store.clearSecrets()
        t.channels.forEachIndexed { i, _ ->
            if (i >= 1) store.setSecret(i + 1, MeshCrypto.enc(MeshCrypto.randomKey()))
        }
        store.admin = true
        store.channel = 1
        val modules = ModuleConfig(
            quickButtonsEnabled = true,
            checklistEnabled = true,
            quickButtons = t.defaultButtons,
            checklist = t.defaultChecklist
        )
        store.orgJson = toJson(
            Org(name, t.id, t.channels.mapIndexed { i, nm -> ChannelDef(i + 1, nm, null) }, modules)
        )
        val gid = MeshCrypto.hex(masterBytes).take(12)
        store.saveCurrentGroup(gid, name)
    }

    fun updateModules(update: (ModuleConfig) -> ModuleConfig) {
        val o = org() ?: return
        val next = Org(o.name, o.template, o.channels, update(o.modules))
        store.orgJson = toJson(next)
        store.activeGroupId?.let { store.saveCurrentGroup(it, o.name) }
    }

    fun addQuickButton(label: String, message: String, channel: Int, isUrgent: Boolean) {
        if (label.isBlank() || message.isBlank()) return
        updateModules { m ->
            val id = "qb_${System.currentTimeMillis() % 100000}"
            m.copy(quickButtons = m.quickButtons + QuickButtonDef(id, label.trim().take(24), message.trim().take(120), channel, isUrgent))
        }
    }

    fun removeQuickButton(id: String) {
        updateModules { m -> m.copy(quickButtons = m.quickButtons.filterNot { it.id == id }) }
    }

    fun addChecklistItem(text: String, id: String = "ck_${System.currentTimeMillis()}_${(0..9999).random()}") {
        if (text.isBlank() || id.isBlank()) return
        updateModules { m ->
            if (m.checklist.any { it.id == id }) return@updateModules m
            m.copy(checklist = m.checklist + ChecklistItemDef(id, text.trim().take(60), false))
        }
    }

    fun toggleChecklistItem(id: String, done: Boolean) {
        updateModules { m ->
            m.copy(checklist = m.checklist.map { if (it.id == id) it.copy(done = done) else it })
        }
    }

    fun addCustomRole(name: String, channels: List<Int>) {
        if (!store.admin || name.isBlank()) return
        val cleanCh = (channels + 1).distinct().sorted()
        updateModules { m ->
            m.copy(customRoles = m.customRoles + Templates.Role(name.trim().take(24), cleanCh))
        }
    }

    fun addChannel(name: String): ChannelDef? {
        if (!store.admin) return null
        val o = org() ?: return null
        val nextN = (o.channels.maxOfOrNull { it.n } ?: 1) + 1
        if (nextN > MeshCrypto.MAX_CHANNELS || name.isBlank()) return null
        store.setSecret(nextN, MeshCrypto.enc(MeshCrypto.randomKey()))
        val ch = ChannelDef(nextN, name.trim().take(24), null)
        store.orgJson = toJson(Org(o.name, o.template, o.channels + ch, o.modules))
        store.activeGroupId?.let { store.saveCurrentGroup(it, o.name) }
        return ch
    }

    fun invite(role: String, ttlHours: Int = 48): Invite? {
        if (!store.admin) return null
        val o = org() ?: return null
        val roleList = allRoles()
        val baseChs = roleList.firstOrNull { it.name == role }?.channels ?: listOf(1)
        val chs = if (role == roleList.firstOrNull()?.name) o.channels.map { it.n } else baseChs
        val secrets = store.privateMap()
            .filterKeys { it in chs && it != 1 }
            .mapNotNull { (k, v) -> MeshCrypto.decOrNull(v)?.let { k to it } }
            .toMap()
        val defs = o.channels.filter { it.n in chs }
        val master = store.master?.let { MeshCrypto.decOrNull(it) } ?: return null
        val roleModules = o.modules.copy(
            quickButtons = o.modules.quickButtons.filter { it.channel in chs }
        )
        return Invite(
            Org(o.name, o.template, defs, roleModules),
            master,
            secrets,
            System.currentTimeMillis() + ttlHours * 3600_000L,
            role
        )
    }

    fun join(inv: Invite): Boolean {
        if (inv.expires in 1 until System.currentTimeMillis()) return false
        store.master = MeshCrypto.enc(inv.master)
        store.clearSecrets()
        inv.secrets.forEach { (c, k) -> store.setSecret(c, MeshCrypto.enc(k)) }
        store.admin = false
        store.channel = 1
        store.orgJson = toJson(inv.org)
        val gid = MeshCrypto.hex(inv.master).take(12)
        store.saveCurrentGroup(gid, inv.org.name)
        return true
    }

    fun setServer(channel: Int, url: String?) {
        val o = org() ?: return
        store.orgJson = toJson(
            Org(
                o.name,
                o.template,
                o.channels.map {
                    if (it.n == channel) ChannelDef(it.n, it.name, url?.trim()?.ifBlank { null }) else it
                },
                o.modules
            )
        )
        store.activeGroupId?.let { store.saveCurrentGroup(it, o.name) }
    }

    fun rotate(channel: Int) {
        if (!store.admin || channel !in 2..MeshCrypto.MAX_CHANNELS) return
        store.setSecret(channel, MeshCrypto.enc(MeshCrypto.randomKey()))
        org()?.let { o -> store.activeGroupId?.let { store.saveCurrentGroup(it, o.name) } }
    }

    fun rotateAll(): Boolean {
        if (!store.admin) return false
        val o = org() ?: return false
        val oldGroupId = store.activeGroupId ?: return false
        val master = MeshCrypto.randomKey()
        store.master = MeshCrypto.enc(master)
        store.clearSecrets()
        o.channels.filter { it.n != MeshCrypto.GENERAL }.forEach { channel ->
            store.setSecret(channel.n, MeshCrypto.enc(MeshCrypto.randomKey()))
        }
        store.removeSavedGroup(oldGroupId)
        val newGroupId = MeshCrypto.hex(master).take(12)
        store.saveCurrentGroup(newGroupId, o.name)
        return true
    }

    fun serverConfig(channel: Int): Pair<String, String>? {
        val m = store.master?.let { MeshCrypto.decOrNull(it) } ?: return null
        val c = MeshCrypto()
        val secMap = store.privateMap().mapNotNull { (k, v) -> MeshCrypto.decOrNull(v)?.let { k to it } }.toMap()
        c.install(m, false, secMap)
        val room = c.roomId(channel) ?: return null
        val key = c.serverKey(channel) ?: return null
        return room to MeshCrypto.hex(key)
    }

    internal fun modulesToJson(m: ModuleConfig): JSONObject {
        val qArr = JSONArray()
        for (b in m.quickButtons) {
            qArr.put(JSONObject().put("id", b.id).put("l", b.label).put("m", b.message).put("c", b.channel).put("u", b.isUrgent))
        }
        val cArr = JSONArray()
        for (item in m.checklist) {
            cArr.put(JSONObject().put("id", item.id).put("t", item.text).put("d", item.done))
        }
        val rArr = JSONArray()
        for (r in m.customRoles) {
            rArr.put(JSONObject().put("n", r.name).put("ch", JSONArray(r.channels)))
        }
        return JSONObject()
            .put("qbOn", m.quickButtonsEnabled)
            .put("ckOn", m.checklistEnabled)
            .put("qb", qArr)
            .put("ck", cArr)
            .put("cr", rArr)
    }

    internal fun modulesFromJson(j: JSONObject?): ModuleConfig {
        if (j == null) return ModuleConfig()
        val qArr = j.optJSONArray("qb") ?: JSONArray()
        val qbs = (0 until qArr.length()).map { i ->
            val o = qArr.getJSONObject(i)
            QuickButtonDef(o.getString("id"), o.getString("l"), o.getString("m"), o.optInt("c", 1), o.optBoolean("u", false))
        }
        val cArr = j.optJSONArray("ck") ?: JSONArray()
        val cks = (0 until cArr.length()).map { i ->
            val o = cArr.getJSONObject(i)
            ChecklistItemDef(o.getString("id"), o.getString("t"), o.optBoolean("d", false))
        }
        val rArr = j.optJSONArray("cr") ?: JSONArray()
        val crs = (0 until rArr.length()).map { i ->
            val o = rArr.getJSONObject(i)
            val chA = o.getJSONArray("ch")
            Templates.Role(o.getString("n"), (0 until chA.length()).map { idx -> chA.getInt(idx) })
        }
        return ModuleConfig(
            quickButtonsEnabled = j.optBoolean("qbOn", true),
            checklistEnabled = j.optBoolean("ckOn", true),
            customRoles = crs,
            quickButtons = qbs,
            checklist = cks
        )
    }

    private fun toJson(o: Org): String {
        val a = JSONArray()
        for (c in o.channels) {
            val j = JSONObject().put("n", c.n).put("nm", c.name)
            c.server?.let { j.put("s", it) }
            a.put(j)
        }
        return JSONObject()
            .put("o", o.name)
            .put("t", o.template)
            .put("c", a)
            .put("mod", modulesToJson(o.modules))
            .toString()
    }

    private fun fromJson(s: String): Org? = try {
        val j = JSONObject(s)
        val a = j.getJSONArray("c")
        Org(
            j.getString("o"),
            j.getString("t"),
            (0 until a.length()).map { i ->
                val o = a.getJSONObject(i)
                ChannelDef(o.getInt("n"), o.getString("nm"), o.optString("s", "").ifEmpty { null })
            },
            modulesFromJson(j.optJSONObject("mod"))
        )
    } catch (_: Exception) {
        null
    }
}

object InviteCodec {
    private const val F = Base64.NO_WRAP or Base64.URL_SAFE or Base64.NO_PADDING

    fun encode(inv: Invite): String {
        val ch = JSONArray()
        for (c in inv.org.channels) {
            val o = JSONObject().put("n", c.n).put("nm", c.name)
            c.server?.let { o.put("s", it) }
            inv.secrets[c.n]?.let { o.put("k", MeshCrypto.enc(it)) }
            ch.put(o)
        }
        val qArr = JSONArray()
        for (b in inv.org.modules.quickButtons) {
            qArr.put(JSONObject().put("id", b.id).put("l", b.label).put("m", b.message).put("c", b.channel).put("u", b.isUrgent))
        }
        val cArr = JSONArray()
        for (item in inv.org.modules.checklist) {
            cArr.put(JSONObject().put("id", item.id).put("t", item.text).put("d", item.done))
        }
        val mod = JSONObject()
            .put("qbOn", inv.org.modules.quickButtonsEnabled)
            .put("ckOn", inv.org.modules.checklistEnabled)
            .put("qb", qArr)
            .put("ck", cArr)

        val j = JSONObject()
            .put("o", inv.org.name)
            .put("t", inv.org.template)
            .put("r", inv.role)
            .put("m", MeshCrypto.enc(inv.master))
            .put("x", inv.expires)
            .put("c", ch)
            .put("mod", mod)
        return Base64.encodeToString(j.toString().toByteArray(Charsets.UTF_8), F)
    }

    fun link(base: String, inv: Invite): String = "${base.trimEnd('/')}/j#${encode(inv)}"

    fun decode(text: String): Invite? = try {
        val t = text.trim()
        val payload = when {
            t.contains("d=") -> t.substringAfter("d=").substringBefore("&").substringBefore("#")
            t.contains("#") -> t.substringAfterLast("#")
            else -> t
        }
        val j = JSONObject(String(Base64.decode(payload, F), Charsets.UTF_8))
        val arr = j.getJSONArray("c")
        val defs = ArrayList<ChannelDef>()
        val secrets = HashMap<Int, ByteArray>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val n = o.getInt("n")
            require(n in 1..MeshCrypto.MAX_CHANNELS)
            defs.add(ChannelDef(n, o.getString("nm"), o.optString("s", "").ifEmpty { null }))
            if (o.has("k")) secrets[n] = MeshCrypto.dec(o.getString("k"))
        }
        val modJ = j.optJSONObject("mod")
        val modules = if (modJ != null) {
            val qA = modJ.optJSONArray("qb") ?: JSONArray()
            val qbs = (0 until qA.length()).map { i ->
                val o = qA.getJSONObject(i)
                QuickButtonDef(o.getString("id"), o.getString("l"), o.getString("m"), o.optInt("c", 1), o.optBoolean("u", false))
            }
            val cA = modJ.optJSONArray("ck") ?: JSONArray()
            val cks = (0 until cA.length()).map { i ->
                val o = cA.getJSONObject(i)
                ChecklistItemDef(o.getString("id"), o.getString("t"), o.optBoolean("d", false))
            }
            ModuleConfig(modJ.optBoolean("qbOn", true), modJ.optBoolean("ckOn", true), emptyList(), qbs, cks)
        } else ModuleConfig()

        Invite(
            Org(j.getString("o"), j.getString("t"), defs, modules),
            MeshCrypto.dec(j.getString("m")),
            secrets,
            j.getLong("x"),
            j.getString("r")
        )
    } catch (_: Exception) {
        null
    }
}
