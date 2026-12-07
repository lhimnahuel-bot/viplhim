package com.viplhim.app

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.MotionEvent
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import com.viplhim.app.invite.InviteHost
import com.viplhim.app.invite.InviteJoiner
import com.viplhim.app.org.ChannelDef
import com.viplhim.app.org.InviteCodec
import com.viplhim.app.org.OrgManager
import com.viplhim.app.org.Templates
import com.viplhim.app.security.Identity
import com.viplhim.app.security.MeshCrypto
import com.viplhim.app.security.SecureStore
import com.viplhim.app.service.MeshRadioService
import java.io.File

class MainActivity : AppCompatActivity() {
    private val inviteBase: String get() = BuildConfig.INVITE_BASE

    private lateinit var store: SecureStore
    private lateinit var orgs: OrgManager
    private lateinit var identity: Identity
    private val ui = Handler(Looper.getMainLooper())
    private val svc: MeshRadioService? get() = MeshRadioService.instance

    private var host: InviteHost? = null
    private var joiner: InviteJoiner? = null
    private var channels: List<ChannelDef> = emptyList()
    private var shownPeers: List<Pair<Int, String>> = emptyList()
    private var lastModVer = -1L

    private lateinit var titleView: TextView
    private lateinit var status: TextView
    private lateinit var qrView: ImageView
    private lateinit var nameBox: EditText
    private lateinit var onboarding: LinearLayout
    private lateinit var main: LinearLayout
    private lateinit var modulesBox: LinearLayout
    private lateinit var adminBox: LinearLayout
    private lateinit var orgBox: EditText
    private lateinit var tplSpinner: Spinner
    private lateinit var chanSpinner: Spinner
    private lateinit var roleSpinner: Spinner
    private lateinit var peerSpinner: Spinner
    private lateinit var textBox: EditText
    private lateinit var logView: TextView

    private val perms = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (store.master != null && svc == null) reload()
    }

    private val scan = registerForActivityResult(ScanContract()) { r ->
        r.contents?.let { confirmAndApply(it) }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        store = SecureStore(this)
        orgs = OrgManager(store)
        identity = Identity(this)
        requestPermissions()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(36, 48, 36, 48)
            setBackgroundColor(Color.rgb(9, 23, 34))
        }

        titleView = TextView(this).apply {
            text = "VIPLHIM"
            textSize = 24f
            setTypeface(null, Typeface.BOLD)
        }
        status = TextView(this).apply {
            textSize = 15f
            setPadding(0, 6, 0, 16)
        }
        nameBox = EditText(this).apply {
            hint = "Tu nombre o apodo"
            setText(if (identity.name == "Sin nombre") "" else identity.name)
        }
        qrView = ImageView(this)

        root.addView(titleView)
        root.addView(status)
        root.addView(btn("Manual de uso, modos e ideas") { manualDialog() })
        root.addView(nameBox)
        root.addView(btn("Guardar nombre") {
            saveName()
            svc?.rename(identity.name)
            toast("Nombre guardado")
        })

        // ---- Sin organización ----
        onboarding = column()
        orgBox = EditText(this).apply { hint = "Nombre del grupo, PyME u hogar" }
        tplSpinner = Spinner(this).apply { adapter = adapterOf(Templates.all.map { it.title }) }

        onboarding.addView(label("Crear grupo privado o red"))
        onboarding.addView(orgBox)
        onboarding.addView(tplSpinner)
        onboarding.addView(btn("Crear ahora (1 toque)") { createOrg() })

        onboarding.addView(label("Unirme a una red existente"))
        onboarding.addView(btn("Buscar cerca por Bluetooth") { startJoin() })
        onboarding.addView(btn("Invitar a VIPLHIM por WhatsApp") { shareDownload() })
        onboarding.addView(btn("Escanear QR de invitación") {
            scan.launch(ScanOptions().setBeepEnabled(false).setPrompt("Escaneá el QR de invitación"))
        })
        onboarding.addView(btn("Pegar enlace de invitación") { askLink() })
        root.addView(onboarding)

        // ---- Con organización ----
        main = column()
        chanSpinner = Spinner(this)
        peerSpinner = Spinner(this)
        roleSpinner = Spinner(this)
        textBox = EditText(this).apply { hint = "Mensaje corto cifrado al canal" }
        logView = TextView(this).apply {
            textSize = 14f
            setPadding(16, 16, 16, 16)
        }
        modulesBox = column()

        val vox = Switch(this).apply { text = "Manos libres (VOX)" }
        val blind = Switch(this).apply {
            text = "Modo repetidor ciego (no escucha)"
            isChecked = store.blind
        }
        val saver = Switch(this).apply {
            text = "Modo ahorro de batería (BLE)"
            isChecked = store.batterySaver
        }
        val gpsSwitch = Switch(this).apply {
            text = "Incluir ubicación GPS en alerta urgente"
            isChecked = store.shareGpsOnAlert
        }
        val talk = Button(this).apply {
            text = "MANTENER PARA HABLAR"
            tag = "primary_ptt"
            textSize = 20f
            minimumHeight = dp(260)
            setBackground(roundedSurface(Color.rgb(31, 110, 212), Color.rgb(115, 178, 255)))
            setTextColor(Color.WHITE)
        }

        main.addView(btn("Mis grupos / Cambiar red") { groupSwitcherDialog() })
        main.addView(label("Canal activo"))
        main.addView(chanSpinner)
        main.addView(vox)
        main.addView(talk)

        main.addView(modulesBox)
        main.addView(btn("Editar módulos (PyME / Empresa / Hogar)") { moduleEditorDialog() })

        main.addView(label("Llamar o alertar"))
        main.addView(peerSpinner)
        main.addView(btn("LLAMAR (aviso corto)") { svc?.alertTo(selectedPeer(), 0) })
        main.addView(btn("URGENTE a persona (sirena, flash y voz)") { svc?.alertTo(selectedPeer(), 1) })
        main.addView(btn("ALERTA URGENTE A TODOS EN EL CANAL") { svc?.alertTo(null, 1) })

        main.addView(label("Mensajes de texto"))
        main.addView(textBox)
        main.addView(btn("Enviar mensaje") {
            svc?.sendText(textBox.text.toString())
            textBox.setText("")
        })
        main.addView(logView)

        main.addView(label("Seguridad y difusión"))
        main.addView(btn("Huella de seguridad y contactos") { securityDialog() })
        main.addView(btn("Invitar al equipo por WhatsApp") { shareDownload() })
        main.addView(btn("Compartir app instalada (APK)") { shareApk() })
        main.addView(btn("Activar botones de volumen (accesibilidad)") {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        })
        main.addView(gpsSwitch)
        main.addView(saver)
        main.addView(blind)

        adminBox = column()
        adminBox.addView(label("Administración"))
        adminBox.addView(roleSpinner)
        adminBox.addView(btn("Compartir enlace de invitación (WhatsApp)") { showInvite(true) })
        adminBox.addView(btn("Mostrar QR de invitación") { showInvite(false) })
        adminBox.addView(btn("Puerta abierta 10 min (aprobar a mano)") { toggleDoor(null) })
        adminBox.addView(btn("Puerta abierta 10 min (rol automático)") { pickAutoRole() })
        adminBox.addView(btn("+ Agregar canal personalizado") { addChannelDialog() })
        adminBox.addView(btn("+ Crear rol personalizado") { addRoleDialog() })
        adminBox.addView(btn("Servidor de este canal") { serverDialog() })
        adminBox.addView(btn("Renovar clave de este canal") { rotateChannel() })
        main.addView(adminBox)

        root.addView(main)
        root.addView(qrView)
        styleTree(root)
        setContentView(ScrollView(this).apply { addView(root) })

        chanSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                channels.getOrNull(pos)?.let { svc?.setChannel(it.n) }
            }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }

        vox.setOnCheckedChangeListener { _, on -> svc?.setVox(on) }
        blind.setOnCheckedChangeListener { _, on -> store.blind = on; reload() }
        saver.setOnCheckedChangeListener { _, on -> store.batterySaver = on; reload() }
        gpsSwitch.setOnCheckedChangeListener { _, on -> store.shareGpsOnAlert = on }

        talk.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> send(MeshRadioService.ACTION_PTT_DOWN)
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> send(MeshRadioService.ACTION_PTT_UP)
            }
            true
        }

        handleIntent(intent)
        refresh()
        if (store.master != null && svc == null) reload()
        ui.post(poll)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private val poll = object : Runnable {
        override fun run() {
            val s = svc
            if (s == null) {
                status.text = if (store.master == null) "Sin grupo activo" else "Red detenida (tocá para iniciar)"
            } else {
                val ack = s.lastAck?.let { " | OK: $it confirmó" } ?: ""
                val warn = s.warning?.let { " | AVISO: $it" } ?: ""
                val mic = if (s.micError) " | Micrófono sin permiso o no disponible" else ""
                status.text = "Vecinos: ${s.neighbors} | Retransmitidos: ${s.relayed}$ack$warn$mic"
                logView.text = s.log.takeLast(8).joinToString(System.lineSeparator())
                val p = s.peers()
                if (p != shownPeers) {
                    shownPeers = p
                    peerSpinner.adapter = adapterOf(p.map { it.second })
                }
                if (s.moduleVersion != lastModVer) {
                    lastModVer = s.moduleVersion
                    renderModules()
                }
            }
            ui.postDelayed(this, 1000)
        }
    }

    private fun column() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(18, 10, 18, 10)
        background = roundedSurface(Color.rgb(15, 34, 46), Color.rgb(32, 57, 68))
    }
    private fun label(t: String) = TextView(this).apply {
        text = t
        textSize = 17f
        setTextColor(Color.rgb(105, 201, 219))
        setTypeface(null, Typeface.BOLD)
        setPadding(0, 24, 0, 8)
    }
    private fun btn(t: String, f: () -> Unit) = Button(this).apply {
        text = t
        isAllCaps = false
        setTextColor(Color.rgb(228, 241, 245))
        background = roundedSurface(Color.rgb(23, 54, 68), Color.rgb(49, 88, 101))
        setPadding(dp(16), dp(8), dp(16), dp(8))
        minimumHeight = dp(52)
        setOnClickListener { f() }
    }
    private fun roundedSurface(fill: Int, stroke: Int): RippleDrawable {
        val shape = GradientDrawable().apply {
            this.shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(18).toFloat()
            setColor(fill)
            setStroke(dp(1), stroke)
        }
        return RippleDrawable(
            android.content.res.ColorStateList.valueOf(Color.argb(38, 255, 255, 255)),
            shape,
            null
        )
    }
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
    private fun styleTree(view: View) {
        when (view) {
            is EditText -> {
                view.setTextColor(Color.rgb(239, 247, 249))
                view.setHintTextColor(Color.rgb(151, 174, 185))
                view.setPadding(dp(16), dp(14), dp(16), dp(14))
                view.background = roundedSurface(Color.rgb(17, 39, 52), Color.rgb(57, 91, 103))
            }
            is android.widget.CompoundButton -> {
                view.setTextColor(Color.rgb(228, 239, 243))
                view.buttonTintList = android.content.res.ColorStateList.valueOf(Color.rgb(105, 201, 219))
                if (view is Switch) {
                    view.thumbTintList = android.content.res.ColorStateList.valueOf(Color.rgb(105, 201, 219))
                    view.trackTintList = android.content.res.ColorStateList.valueOf(Color.rgb(55, 102, 105))
                }
            }
            is Button -> {
                view.isAllCaps = false
                val prominent = view.tag == "primary_ptt"
                view.setTextColor(if (prominent) Color.WHITE else Color.rgb(228, 241, 245))
                view.background = if (prominent) roundedSurface(Color.rgb(31, 110, 212), Color.rgb(115, 178, 255))
                    else roundedSurface(Color.rgb(23, 54, 68), Color.rgb(49, 88, 101))
                view.setPadding(dp(16), dp(8), dp(16), dp(8))
                view.minimumHeight = dp(52)
            }
            is TextView -> view.setTextColor(Color.rgb(228, 239, 243))
        }
        if (view is LinearLayout) for (i in 0 until view.childCount) styleTree(view.getChildAt(i))
    }
    private fun adapterOf(items: List<String>) =
        ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, items)
    private fun toast(t: String) = Toast.makeText(this, t, Toast.LENGTH_LONG).show()
    private fun selectedPeer(): Int? = shownPeers.getOrNull(peerSpinner.selectedItemPosition)?.first

    private fun send(action: String) {
        val i = Intent(this, MeshRadioService::class.java).setAction(action)
        if (svc != null) startService(i) else ContextCompat.startForegroundService(this, i)
    }

    private fun saveName() {
        val n = nameBox.text.toString().trim()
        if (n.isNotEmpty()) identity.name = n
    }

    private fun reload() {
        ContextCompat.startForegroundService(
            this,
            Intent(this, MeshRadioService::class.java).setAction(MeshRadioService.ACTION_RELOAD)
        )
    }

    private fun refresh() {
        val o = orgs.org()
        val linked = store.master != null && o != null
        titleView.text = if (linked) "VIPLHIM — ${o!!.name}" else "VIPLHIM"
        onboarding.visibility = if (linked) View.GONE else View.VISIBLE
        main.visibility = if (linked) View.VISIBLE else View.GONE
        adminBox.visibility = if (store.admin) View.VISIBLE else View.GONE
        if (o == null) return
        channels = o.channels.sortedBy { it.n }
        chanSpinner.adapter = adapterOf(channels.map { "${it.n}. ${it.name}" })
        val idx = channels.indexOfFirst { it.n == store.channel }
        if (idx >= 0) chanSpinner.setSelection(idx)
        roleSpinner.adapter = adapterOf(orgs.roles())
        renderModules()
    }

    // ---- Manual interactivo de uso, modos e ideas ----
    private fun manualDialog() {
        val sections = arrayOf(
            "1. ¿Cómo funciona sin internet?",
            "2. Modos de voz, alertas y repetidor",
            "3. Módulos y roles a medida",
            "4. Ideas para PyMEs, hogar y campo"
        )
        val contents = arrayOf(
            "VIPLHIM conecta teléfonos cercanos por Bluetooth y Wi-Fi Direct formando una cadena (malla).\n\n" +
                "• Cada celular repite los mensajes cifrados para llegar más lejos, sin gastar datos ni depender de señal celular.\n" +
                "• Si querés unir dos lugares lejanos (ej. sucursal y depósito), podés conectar un canal a tu propio servidor relé.\n" +
                "• Todas las voces, textos y alertas viajan cifrados de punta a punta.",
            "• MANTENER PARA HABLAR (PTT): funciona como un handie/walkie-talkie.\n" +
                "• Manos libres (VOX): transmite automáticamente cuando hablás.\n" +
                "• Botones de volumen: activando Accesibilidad, Volumen + habla y Volumen - mantenido envía Alerta Urgente.\n" +
                "• Modo Campo / Urgente: hace sonar sirena, parpadear la linterna, leer el nombre en voz alta y enviar tu GPS (sin internet).\n" +
                "• Repetidor ciego: dejá un teléfono viejo enchufado ampliando la cobertura sin poder escuchar ningún canal.",
            "Desde 'Editar módulos' podés adaptar la app en segundos sin programar:\n\n" +
                "• Botones rápidos: creá botones de 1 toque para avisos frecuentes (con o sin alerta urgente).\n" +
                "• Tareas / Turno compartido: lista interactiva que se tilda y sincroniza entre todos los miembros.\n" +
                "• Canales y roles propios: el administrador crea canales privados y decide qué canales ve cada rol al invitar por enlace o QR.\n" +
                "• Mis grupos: podés estar en varios grupos (ej. Familia y Comercio) y cambiar con 1 toque.",
            "Inspirate para armar tus propios botones y canales:\n\n" +
                "• PyME / Comercio / Gastronomía: 'Pedido listo', 'Falta stock', 'Asistencia en caja', 'Delivery saliendo', checklist de apertura y cierre.\n" +
                "• Hogar / Familia: 'Llegué bien', 'Ya salgo', 'Necesito ayuda' (con GPS), lista de compras o medicación.\n" +
                "• Campo / Fábrica / Obra: 'Parada de máquina', 'Auxilio mecánico', 'Portón abierto', aviso de fin de turno.\n" +
                "• Barrio / Viajes / Eventos: 'Alerta vecinal', 'Parada en ruta', coordinación de caravana."
        )
        AlertDialog.Builder(this)
            .setTitle("Manual sencillo de VIPLHIM")
            .setItems(sections) { _, i ->
                AlertDialog.Builder(this)
                    .setTitle(sections[i])
                    .setMessage(contents[i])
                    .setPositiveButton("Entendido", null)
                    .setNeutralButton("Volver al índice") { _, _ -> manualDialog() }
                    .show()
            }
            .setNegativeButton("Cerrar", null)
            .show()
    }

    // ---- Motor visual de módulos configurables ----
    private fun renderModules() {
        modulesBox.removeAllViews()
        val o = orgs.org() ?: return
        val m = o.modules

        if (m.quickButtonsEnabled && m.quickButtons.isNotEmpty()) {
            modulesBox.addView(label("Botones rápidos"))
            for (qb in m.quickButtons) {
                modulesBox.addView(btn(qb.label) {
                    svc?.sendText(qb.message, qb.channel)
                    if (qb.isUrgent) svc?.alertTo(null, 1, qb.channel)
                    toast("Enviado: ${qb.label}")
                })
            }
        }

        if (m.checklistEnabled) {
            modulesBox.addView(label("Tareas / Turno compartido"))
            for (item in m.checklist) {
                val cb = CheckBox(this).apply {
                    text = item.text
                    isChecked = item.done
                    setOnCheckedChangeListener { _, checked ->
                        orgs.toggleChecklistItem(item.id, checked)
                        svc?.syncChecklistToggle(item.id, checked)
                    }
                }
                modulesBox.addView(cb)
            }
            modulesBox.addView(btn("+ Agregar tarea al tablero") { addChecklistDialog() })
        }
    }

    private fun moduleEditorDialog() {
        val o = orgs.org() ?: return
        val m = o.modules
        val options = mutableListOf(
            "Botones rápidos: ${if (m.quickButtonsEnabled) "ACTIVO" else "OCULTO"} (tocar para cambiar)",
            "Tareas compartidas: ${if (m.checklistEnabled) "ACTIVO" else "OCULTO"} (tocar para cambiar)",
            "+ Agregar botón rápido personalizado"
        )
        m.quickButtons.forEach { qb -> options.add("Eliminar botón: ${qb.label}") }

        AlertDialog.Builder(this)
            .setTitle("Constructor de módulos")
            .setItems(options.toTypedArray()) { _, idx ->
                when (idx) {
                    0 -> {
                        orgs.updateModules { it.copy(quickButtonsEnabled = !it.quickButtonsEnabled) }
                        renderModules()
                    }
                    1 -> {
                        orgs.updateModules { it.copy(checklistEnabled = !it.checklistEnabled) }
                        renderModules()
                    }
                    2 -> addQuickButtonDialog()
                    else -> {
                        val qb = m.quickButtons.getOrNull(idx - 3) ?: return@setItems
                        orgs.removeQuickButton(qb.id)
                        renderModules()
                        toast("Botón eliminado")
                    }
                }
            }
            .setNegativeButton("Cerrar", null)
            .show()
    }

    private fun addQuickButtonDialog() {
        val lay = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(32, 16, 32, 0) }
        val lblBox = EditText(this).apply { hint = "Texto del botón (ej. Pedido listo)" }
        val msgBox = EditText(this).apply { hint = "Mensaje a enviar al tocarlo" }
        val chSpin = Spinner(this).apply { adapter = adapterOf(channels.map { "${it.n}. ${it.name}" }) }
        val urgentCb = CheckBox(this).apply { text = "Disparar también alerta urgente" }
        lay.addView(lblBox); lay.addView(msgBox); lay.addView(chSpin); lay.addView(urgentCb)

        AlertDialog.Builder(this)
            .setTitle("Nuevo botón rápido")
            .setView(lay)
            .setPositiveButton("Agregar") { _, _ ->
                val ch = channels.getOrNull(chSpin.selectedItemPosition)?.n ?: 1
                orgs.addQuickButton(lblBox.text.toString(), msgBox.text.toString(), ch, urgentCb.isChecked)
                renderModules()
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun addChecklistDialog() {
        val box = EditText(this).apply { hint = "Ej. Cerrar depósito / Controlar stock" }
        AlertDialog.Builder(this)
            .setTitle("Nueva tarea compartida")
            .setView(box)
            .setPositiveButton("Agregar") { _, _ ->
                val txt = box.text.toString().trim()
                if (txt.isNotEmpty()) {
                    val id = "ck_${java.util.UUID.randomUUID()}"
                    orgs.addChecklistItem(txt, id)
                    svc?.syncChecklistAdd(id, txt)
                    renderModules()
                }
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun addRoleDialog() {
        val lay = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(32, 16, 32, 0) }
        val nameInput = EditText(this).apply { hint = "Nombre del rol (ej. Supervisor)" }
        lay.addView(nameInput)
        val checks = channels.map { ch ->
            CheckBox(this).apply {
                text = "${ch.n}. ${ch.name}"
                isChecked = ch.n == 1
                isEnabled = ch.n != 1
            }.also { lay.addView(it) }
        }
        AlertDialog.Builder(this)
            .setTitle("Crear rol personalizado")
            .setView(lay)
            .setPositiveButton("Crear") { _, _ ->
                val selectedCh = channels.filterIndexed { i, _ -> checks[i].isChecked }.map { it.n }
                orgs.addCustomRole(nameInput.text.toString(), selectedCh)
                refresh()
                toast("Rol agregado")
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    // ---- Grupos múltiples ----
    private fun groupSwitcherDialog() {
        val groups = store.listGroups()
        val items = groups.map {
            val active = if (it.id == store.activeGroupId) " (Activo)" else ""
            val rol = if (it.admin) "Admin" else "Miembro"
            "${it.name} [$rol]$active"
        } + listOf("+ Crear o unirse a otro grupo")
        AlertDialog.Builder(this)
            .setTitle("Mis grupos privados")
            .setItems(items.toTypedArray()) { _, i ->
                if (i == groups.size) {
                    store.master = null
                    store.orgJson = null
                    refresh()
                } else {
                    store.switchGroup(groups[i].id)
                    reload()
                    refresh()
                    toast("Cambiado a ${groups[i].name}")
                }
            }
            .setNegativeButton("Cerrar", null)
            .show()
    }

    // ---- Seguridad y Huella ----
    private fun securityDialog() {
        val sb = StringBuilder("Tu huella personal:\n${identity.myFingerprint()}\n\nContactos conocidos:\n")
        if (identity.peers.isEmpty()) {
            sb.append("(Todavía no hay contactos cercanos registrados)")
        } else {
            identity.peers.forEach { (_, peer) ->
                val mark = if (peer.trusted) " [Verificado]" else " [Sin verificar]"
                sb.append("• ${peer.name}$mark\n  ${MeshCrypto.fingerprint(peer.pub)}\n")
            }
        }
        AlertDialog.Builder(this)
            .setTitle("Seguridad e Identidad")
            .setMessage(sb.toString())
            .setPositiveButton("OK", null)
            .show()
    }

    // ---- Crear y unirse ----
    private fun createOrg() {
        val nm = orgBox.text.toString().trim()
        if (nm.isEmpty()) {
            toast("Poné un nombre al grupo u organización")
            return
        }
        saveName()
        orgs.create(Templates.all[tplSpinner.selectedItemPosition].id, nm)
        reload()
        refresh()
    }

    private fun startJoin() {
        saveName()
        joiner?.stop()
        val j = InviteJoiner(
            this,
            identity.name,
            onFound = { id, org ->
                runOnUiThread {
                    AlertDialog.Builder(this)
                        .setTitle("¿Unirme a $org?")
                        .setPositiveButton("Unirme") { _, _ -> joiner?.request(id) }
                        .setNegativeButton("No", null)
                        .show()
                }
            },
            onDigits = { d -> runOnUiThread { toast("Código $d. Tiene que ser el mismo que ve el anfitrión") } },
            onInvite = { bytes -> runOnUiThread { applyInvite(String(bytes, Charsets.UTF_8)) } }
        )
        joiner = j
        j.start()
        toast("Buscando organizaciones cerca...")
    }

    private fun askLink() {
        val box = EditText(this).apply { hint = "Pegá el enlace o código" }
        AlertDialog.Builder(this)
            .setTitle("Enlace de invitación")
            .setView(box)
            .setPositiveButton("Unirme") { _, _ -> confirmAndApply(box.text.toString()) }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun handleIntent(i: Intent?) {
        val d = i?.dataString ?: return
        if (InviteCodec.decode(d) != null) confirmAndApply(d)
    }

    private fun confirmAndApply(text: String) {
        saveName()
        if (store.master == null) {
            applyInvite(text)
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Unirse a este grupo")
            .setMessage("Se guardará tu grupo actual en 'Mis grupos' y pasarás al nuevo. ¿Seguir?")
            .setPositiveButton("Seguir") { _, _ -> applyInvite(text) }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun applyInvite(text: String) {
        val inv = InviteCodec.decode(text)
        if (inv == null || !orgs.join(inv)) {
            toast("Invitación inválida o vencida")
            return
        }
        joiner?.stop()
        joiner = null
        reload()
        refresh()
        toast("Unido a ${inv.org.name} como ${inv.role}")
    }

    // ---- Administración ----
    private fun showInvite(share: Boolean) {
        val role = orgs.roles().getOrNull(roleSpinner.selectedItemPosition) ?: return
        val inv = orgs.invite(role) ?: return
        val link = InviteCodec.link(inviteBase, inv)
        if (share) {
            val i = Intent(Intent.ACTION_SEND)
                .setType("text/plain")
                .putExtra(
                    Intent.EXTRA_TEXT,
                    "Te invito al grupo ${inv.org.name} en VIPLHIM. " +
                        "Hablá, mandá mensajes breves y alertas con el equipo cuando están cerca, sin datos móviles.\n\n" +
                        "Descargá la app para Android y abrí esta invitación: $link"
                )
            startActivity(Intent.createChooser(i, "Compartir invitación"))
        } else {
            qrView.setImageBitmap(qr(link))
        }
    }

    private fun addChannelDialog() {
        val box = EditText(this).apply { hint = "Nombre del nuevo canal" }
        AlertDialog.Builder(this)
            .setTitle("Agregar canal privado")
            .setView(box)
            .setPositiveButton("Crear") { _, _ ->
                val ch = orgs.addChannel(box.text.toString())
                if (ch != null) {
                    reload()
                    refresh()
                    toast("Canal ${ch.name} creado")
                } else {
                    toast("No se pudo crear (máximo 16 canales)")
                }
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun toggleDoor(auto: String?) {
        host?.let {
            if (it.running) {
                it.stop()
                host = null
                toast("Puerta cerrada")
                return
            }
        }
        val o = orgs.org() ?: return
        val h = InviteHost(
            this,
            ask = { id, who, digits -> runOnUiThread { askApprove(id, who, digits) } },
            make = { role -> orgs.invite(role)?.let { InviteCodec.encode(it).toByteArray(Charsets.UTF_8) } }
        )
        h.autoRole = auto
        host = h
        h.start(o.name)
        toast("Puerta abierta por 10 minutos")
        ui.postDelayed({ if (host === h) { h.stop(); host = null } }, 10 * 60_000L)
    }

    private fun pickAutoRole() {
        val roles = orgs.roles()
        AlertDialog.Builder(this)
            .setTitle("Rol para quienes entren solos")
            .setItems(roles.toTypedArray()) { _, i -> toggleDoor(roles[i]) }
            .show()
    }

    private fun askApprove(id: String, who: String, digits: String) {
        val roles = orgs.roles()
        AlertDialog.Builder(this)
            .setTitle("$who quiere unirse. Código $digits. Elegí su rol")
            .setItems(roles.toTypedArray()) { _, i -> host?.approve(id, roles[i]) }
            .setNegativeButton("Rechazar") { _, _ -> host?.reject(id) }
            .show()
    }

    private fun serverDialog() {
        val ch = channels.getOrNull(chanSpinner.selectedItemPosition) ?: return
        val box = EditText(this).apply {
            hint = "wss://tu-servidor:puerto (vacío = sin servidor)"
            setText(ch.server ?: "")
        }
        val cfg = orgs.serverConfig(ch.n)
        val lay = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32, 16, 32, 0)
        }
        lay.addView(box)
        lay.addView(TextView(this).apply {
            setTextIsSelectable(true)
            text = if (cfg != null) "Datos para el servidor:\nROOM=${cfg.first}\nKEY=${cfg.second}" else ""
        })
        AlertDialog.Builder(this)
            .setTitle("Servidor del canal ${ch.name}")
            .setView(lay)
            .setPositiveButton("Guardar") { _, _ ->
                orgs.setServer(ch.n, box.text.toString().trim())
                reload()
                refresh()
            }
            .setNegativeButton("Cerrar", null)
            .show()
    }

    private fun rotateChannel() {
        val ch = channels.getOrNull(chanSpinner.selectedItemPosition) ?: return
        if (ch.n == 1) {
            toast("El canal General depende de la clave de la red y no se renueva solo")
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Renovar ${ch.name}")
            .setMessage("Quien no reciba una invitación nueva queda afuera de este canal.")
            .setPositiveButton("Renovar") { _, _ ->
                orgs.rotate(ch.n)
                reload()
                toast("Listo. Volvé a invitar a quienes deban seguir.")
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun shareApk() {
        val dir = File(cacheDir, "apk").apply { mkdirs() }
        val out = File(dir, "VIPLHIM.apk")
        File(applicationInfo.sourceDir).copyTo(out, overwrite = true)
        val uri = FileProvider.getUriForFile(this, "$packageName.files", out)
        val i = Intent(Intent.ACTION_SEND)
            .setType("application/vnd.android.package-archive")
            .putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        startActivity(Intent.createChooser(i, "Compartir VIPLHIM"))
    }

    private fun shareDownload() {
        if (inviteBase.contains("TU-DOMINIO.com", ignoreCase = true)) {
            AlertDialog.Builder(this)
                .setTitle("Falta publicar el enlace de descarga")
                .setMessage("Cuando publiques VIPLHIM, este botón compartirá la página de descarga. Por ahora podés compartir el APK instalado como archivo.")
                .setPositiveButton("Compartir APK") { _, _ -> shareApk() }
                .setNegativeButton("Ahora no", null)
                .show()
            return
        }
        val url = "${inviteBase.trimEnd('/')}/j/"
        val message = "Cuando se cae la señal, seguís en contacto. VIPLHIM permite hablar y mandar mensajes breves entre teléfonos Android cercanos, sin datos móviles. Ideal para equipos, comercios, viajes y familia.\n\nDescargá y armá tu grupo: $url"
        val send = Intent(Intent.ACTION_SEND)
            .setType("text/plain")
            .putExtra(Intent.EXTRA_TEXT, message)
        startActivity(Intent.createChooser(send, "Invitar a VIPLHIM"))
    }

    private fun qr(text: String): Bitmap {
        val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 700, 700)
        val bmp = Bitmap.createBitmap(700, 700, Bitmap.Config.RGB_565)
        for (x in 0 until 700) for (y in 0 until 700) {
            bmp.setPixel(x, y, if (m[x, y]) Color.BLACK else Color.WHITE)
        }
        return bmp
    }

    private fun requestPermissions() {
        val p = mutableListOf(
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION,
            Manifest.permission.CAMERA
        )
        if (Build.VERSION.SDK_INT >= 31) {
            p += listOf(
                Manifest.permission.BLUETOOTH_SCAN,
                Manifest.permission.BLUETOOTH_ADVERTISE,
                Manifest.permission.BLUETOOTH_CONNECT
            )
        }
        if (Build.VERSION.SDK_INT >= 33) {
            p += listOf(
                Manifest.permission.NEARBY_WIFI_DEVICES,
                Manifest.permission.POST_NOTIFICATIONS
            )
        }
        perms.launch(p.toTypedArray())
    }

    override fun onDestroy() {
        ui.removeCallbacksAndMessages(null)
        host?.stop()
        joiner?.stop()
        super.onDestroy()
    }
}
