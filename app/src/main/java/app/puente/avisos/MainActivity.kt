package app.puente.avisos

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.DialogInterface
import android.content.Intent
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.view.View
import android.widget.Button
import android.widget.CompoundButton
import android.widget.EditText
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.NotificationManagerCompat
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import app.puente.avisos.databinding.DialogoConjuntoBinding
import app.puente.avisos.databinding.FilaAppBinding
import app.puente.avisos.databinding.FilaConjuntoBinding
import app.puente.avisos.databinding.PantallaBinding
import com.google.android.material.checkbox.MaterialCheckBox
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlin.concurrent.thread
import kotlin.reflect.KMutableProperty0

class MainActivity : AppCompatActivity() {
    private lateinit var v: PantallaBinding
    private lateinit var ajustes: Ajustes
    private val permisoSms = registerForActivityResult(ActivityResultContracts.RequestPermission()) { dado ->
        if (!dado) avisar("SMS can’t be sent without that permission")
    }

    private val permisoBluetooth = registerForActivityResult(ActivityResultContracts.RequestPermission()) { dado ->
        if (dado) elegirAparato() else {
            pidiendo.interruptor.isChecked = false
            avisar("This can’t be used without the Bluetooth permission")
        }
    }

    /** Un aparato Bluetooth: la pantalla o la luz. */
    private class Aparato(
        val interruptor: CompoundButton, val boton: Button, val titulo: Int, val sinVincular: Int, val prefijo: String,
        val direccion: KMutableProperty0<String>, val nombre: KMutableProperty0<String>,
    )
    private lateinit var pantalla: Aparato
    private lateinit var luz: Aparato
    private lateinit var pidiendo: Aparato
    private val reloj = Handler(Looper.getMainLooper())
    private val refrescarEstado = object : Runnable {
        override fun run() {
            v.estadoEsp32.text = MiniOs.estado
            v.estadoLuz.text = Luz.estado
            reloj.postDelayed(this, 1_000)
        }
    }

    override fun onPause() {
        reloj.removeCallbacks(refrescarEstado)
        super.onPause()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ajustes = Ajustes(this)
        v = PantallaBinding.inflate(layoutInflater)
        setContentView(v.root)

        v.activo.setOnCheckedChangeListener { _, si -> ajustes.activo = si }
        v.grupos.setOnCheckedChangeListener { _, si -> ajustes.grupos = si }

        v.btnAcceso.setOnClickListener { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
        v.btnInfo.setOnClickListener {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        }
        v.btnBateria.setOnClickListener { pedirBateria() }

        prepararCanal()
        prepararAparatos()
        v.btnOtras.setOnClickListener { elegirOtras() }
        v.btnGrupos.setOnClickListener { elegirGrupos() }
        v.btnConjunto.setOnClickListener { editarConjunto(null) }
        v.btnProbar.setOnClickListener { probar() }
    }

    override fun onResume() {
        super.onResume()
        val acceso = packageName in NotificationManagerCompat.getEnabledListenerPackages(this)
        v.estadoAcceso.text = getString(if (acceso) R.string.acceso_si else R.string.acceso_no)
        v.btnAcceso.isVisible = !acceso
        v.btnInfo.isVisible = !acceso
        val libre = getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)
        v.estadoBateria.text = getString(if (libre) R.string.bateria_si else R.string.bateria_no)
        v.btnBateria.isVisible = !libre
        // Pudieron cambiar desde Telegram.
        v.activo.isChecked = ajustes.activo
        v.grupos.isChecked = ajustes.grupos
        v.aIphone.isChecked = ajustes.aIphone
        v.aEsp32.isChecked = ajustes.aEsp32
        v.aLuz.isChecked = ajustes.aLuz
        reloj.removeCallbacks(refrescarEstado)
        refrescarEstado.run()
        v.apps.removeAllViews()
        Tipo.entries.forEach(::agregarFila)
        mostrarGrupos()
        mostrarConjuntos()
        mostrarHistorial()
    }

    @SuppressLint("BatteryLife") // Uso personal: la app no se publica en Google Play.
    private fun pedirBateria() = startActivity(
        Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))
    )

    private fun prepararCanal() {
        enlazar(v.ntfyTema, ajustes::ntfyTema)
        enlazar(v.ntfyServidor, ajustes::ntfyServidor)
        enlazar(v.ntfyToken, ajustes::ntfyToken)
        enlazar(v.telegramBot, ajustes::telegramBot)
        enlazar(v.telegramChat, ajustes::telegramChat)
        enlazar(v.pushoverApp, ajustes::pushoverApp)
        enlazar(v.pushoverUsuario, ajustes::pushoverUsuario)
        enlazar(v.smsNumero, ajustes::smsNumero)

        val botones = mapOf(
            Canal.NTFY to v.canalNtfy, Canal.TELEGRAM to v.canalTelegram,
            Canal.PUSHOVER to v.canalPushover, Canal.SMS to v.canalSms,
        )
        v.canales.check(botones.getValue(ajustes.canal).id)
        mostrarCanal()
        v.canales.setOnCheckedChangeListener { _, id ->
            ajustes.canal = botones.entries.first { it.value.id == id }.key
            mostrarCanal()
            if (ajustes.canal == Canal.SMS &&
                checkSelfPermission(Manifest.permission.SEND_SMS) != PackageManager.PERMISSION_GRANTED
            ) permisoSms.launch(Manifest.permission.SEND_SMS)
        }

        v.btnCopiar.setOnClickListener {
            getSystemService(ClipboardManager::class.java)
                .setPrimaryClip(ClipData.newPlainText("topic", ajustes.ntfyTema))
            avisar("Topic copied")
        }
        v.btnDetectar.setOnClickListener {
            enSegundoPlano({
                val envio = Envio(this, ajustes)
                envio.detectarChat().also { ajustes.telegramChat = it; Mando(ajustes, envio).enviarMenu() }
            }) { v.telegramChat.setText(it); avisar("Chat found. Check the buttons in Telegram.") }
        }
    }

    private fun prepararAparatos() {
        v.aIphone.setOnCheckedChangeListener { _, si -> ajustes.aIphone = si }
        pantalla = Aparato(
            v.aEsp32, v.btnEsp32, R.string.esp32_elegir, R.string.esp32_sin_vincular, "ESP32",
            ajustes::esp32Direccion, ajustes::esp32Nombre,
        )
        luz = Aparato(
            v.aLuz, v.btnLuz, R.string.luz_elegir, R.string.luz_sin_vincular, "HC-0",
            ajustes::luzDireccion, ajustes::luzNombre,
        )
        preparar(pantalla, ajustes::aEsp32)
        preparar(luz, ajustes::aLuz)
        v.soloMenciones.isChecked = ajustes.soloMenciones
        v.nombreMencion.isVisible = ajustes.soloMenciones
        v.soloMenciones.setOnCheckedChangeListener { _, si ->
            ajustes.soloMenciones = si
            v.nombreMencion.isVisible = si
        }
        enlazar(v.nombreMencion, ajustes::nombreMencion)
    }

    private fun preparar(a: Aparato, encendido: KMutableProperty0<Boolean>) {
        a.interruptor.setOnCheckedChangeListener { _, si ->
            encendido.set(si)
            if (si && (a.direccion.get().isEmpty() || !puedeBluetooth())) pedirAparato(a)
        }
        a.boton.setOnClickListener { pedirAparato(a) }
        a.boton.text = a.nombre.get().ifEmpty { getString(a.titulo) }
    }

    private fun puedeBluetooth() = Build.VERSION.SDK_INT < 31 ||
        checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    private fun pedirAparato(a: Aparato) {
        pidiendo = a
        if (puedeBluetooth()) elegirAparato()
        else permisoBluetooth.launch(Manifest.permission.BLUETOOTH_CONNECT)
    }

    @SuppressLint("MissingPermission") // Solo se llama con el permiso concedido.
    private fun elegirAparato() {
        val a = pidiendo
        val vinculados = getSystemService(BluetoothManager::class.java)?.adapter?.bondedDevices.orEmpty()
            .map { (it.name ?: it.address) to it.address }.sortedBy { !it.first.startsWith(a.prefijo) }
        val dialogo = MaterialAlertDialogBuilder(this).setTitle(a.titulo)
        val cancelar = { if (a.direccion.get().isEmpty()) a.interruptor.isChecked = false }
        if (vinculados.isEmpty()) dialogo.setMessage(a.sinVincular)
        else dialogo.setItems(vinculados.map { it.first }.toTypedArray()) { _, i ->
            a.nombre.set(vinculados[i].first)
            a.direccion.set(vinculados[i].second)
            a.interruptor.isChecked = true
            a.boton.text = vinculados[i].first
        }
        dialogo.setNegativeButton("Cancel") { _, _ -> cancelar() }.setOnCancelListener { cancelar() }
            .setNeutralButton("Bluetooth settings") { _, _ ->
                cancelar()
                startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
            }
            .show()
    }

    private fun mostrarCanal() {
        v.panelNtfy.isVisible = ajustes.canal == Canal.NTFY
        v.panelTelegram.isVisible = ajustes.canal == Canal.TELEGRAM
        v.panelPushover.isVisible = ajustes.canal == Canal.PUSHOVER
        v.panelSms.isVisible = ajustes.canal == Canal.SMS
    }

    private fun enlazar(campo: EditText, valor: KMutableProperty0<String>) {
        campo.setText(valor.get())
        campo.doAfterTextChanged { valor.set(it.toString().trim()) }
    }

    private fun agregarFila(tipo: Tipo) {
        val f = FilaAppBinding.inflate(layoutInflater, v.apps, true)
        f.reenviar.text = tipo.nombreEnMenu
        f.reenviar.isChecked = ajustes.reenviar(tipo)
        f.contenido.isChecked = ajustes.contenido(tipo)
        f.contenido.isEnabled = f.reenviar.isChecked
        // Una llamada no tiene contenido que ocultar.
        f.contenido.visibility = if (tipo == Tipo.LLAMADAS) View.GONE else View.VISIBLE
        f.reenviar.setOnCheckedChangeListener { _, si -> ajustes.reenviar(tipo, si); f.contenido.isEnabled = si }
        f.contenido.setOnCheckedChangeListener { _, si -> ajustes.contenido(tipo, si) }
    }

    private fun elegirOtras() {
        val conocidas = Clasificador(null, null)
        // Incluye las apps del perfil de trabajo, si lo hay.
        val apps = getSystemService(LauncherApps::class.java).run {
            profiles.flatMap { perfil -> getActivityList(null, perfil) }
        }
            .map { it.applicationInfo.packageName to it.label.toString() }
            .distinctBy { it.first }
            .filter { it.first != packageName && conocidas.tipo(it.first) == null }
            .sortedBy { it.second.lowercase() }
        val elegidas = ajustes.otras.toMutableSet()
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.otras)
            .setMultiChoiceItems(
                apps.map { it.second }.toTypedArray(), apps.map { it.first in elegidas }.toBooleanArray(),
            ) { _, i, si -> if (si) elegidas.add(apps[i].first) else elegidas.remove(apps[i].first) }
            .setPositiveButton("Save") { _, _ -> ajustes.otras = elegidas }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun mostrarGrupos() {
        val n = ajustes.gruposVistos.count { it.bloqueado }
        v.btnGrupos.text = if (n == 0) getString(R.string.grupos) else getString(R.string.grupos_n, n)
    }

    private fun elegirGrupos() {
        val vistos = ajustes.gruposVistos.sortedWith(compareBy({ !it.bloqueado }, { it.grupo.nombre.lowercase() }))
        val dialogo = MaterialAlertDialogBuilder(this).setTitle(R.string.grupos_titulo)
        if (vistos.isEmpty()) {
            dialogo.setMessage(R.string.grupos_vacio).setPositiveButton("OK", null).show()
            return
        }
        val apagados = ajustes.conjuntos.filter { !it.activo }
        val nombres = vistos.map { g ->
            val apagado = apagados.find { g.grupo.clave in it.miembros }
            nombreDe(g.grupo) + if (apagado == null) "" else getString(R.string.apagado_por, apagado.nombre)
        }
        val cambios = mutableMapOf<Grupo, Boolean>()
        dialogo
            .setMultiChoiceItems(nombres.toTypedArray(), vistos.map { it.bloqueado }.toBooleanArray()) { _, i, si ->
                cambios[vistos[i].grupo] = si
            }
            .setPositiveButton("Save") { _, _ -> ajustes.bloquearGrupos(cambios); mostrarGrupos() }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun nombreDe(g: Grupo): String {
        val tipo = Clasificador(null, null).tipo(g.paquete)
        return if (tipo == null) g.nombre else "${g.nombre} (${tipo.etiqueta})"
    }

    private fun mostrarConjuntos() {
        v.conjuntos.removeAllViews()
        for (c in ajustes.conjuntos) {
            val f = FilaConjuntoBinding.inflate(layoutInflater, v.conjuntos, true)
            f.activo.text = getString(R.string.conjunto_fila, c.nombre, c.miembros.size)
            f.activo.isChecked = c.activo
            f.activo.setOnCheckedChangeListener { _, si -> ajustes.activarConjunto(c.id, si) }
            f.editar.contentDescription = getString(R.string.conjunto_editar_cual, c.nombre)
            f.editar.setOnClickListener { editarConjunto(c.id) }
        }
    }

    private fun editarConjunto(id: Int?) {
        val actual = ajustes.conjuntos.find { it.id == id }
        val d = DialogoConjuntoBinding.inflate(layoutInflater)
        d.nombre.setText(actual?.nombre.orEmpty())
        val grupos = ajustes.gruposVistos.map { it.grupo }
            .sortedWith(compareBy({ it.clave !in actual?.miembros.orEmpty() }, { it.nombre.lowercase() }))
        d.vacio.isVisible = grupos.isEmpty()
        val casillas = grupos.map { g ->
            MaterialCheckBox(this).also {
                it.text = nombreDe(g)
                it.isChecked = g.clave in actual?.miembros.orEmpty()
                d.grupos.addView(it)
            }
        }
        val dialogo = MaterialAlertDialogBuilder(this)
            .setTitle(if (actual == null) R.string.conjunto_nuevo else R.string.conjunto_editar)
            .setView(d.root)
            .setPositiveButton("Save", null)
            .setNegativeButton("Cancel", null)
            .apply {
                if (actual != null) setNeutralButton("Delete") { _, _ ->
                    ajustes.borrarConjunto(actual.id)
                    mostrarConjuntos()
                }
            }
            .show()
        // Con el botón enlazado aquí, el diálogo no se cierra si falta el nombre.
        dialogo.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener {
            val nombre = d.nombre.text.toString().trim()
            if (nombre.isEmpty()) {
                d.nombre.error = getString(R.string.conjunto_sin_nombre)
                return@setOnClickListener
            }
            val elegidos = grupos.filterIndexed { i, _ -> casillas[i].isChecked }.map { it.clave }.toSet()
            ajustes.guardarConjunto(actual?.id, nombre, elegidos)
            mostrarConjuntos()
            dialogo.dismiss()
        }
    }

    private fun probar() {
        val prueba = Aviso("Test", "It works", "This alert came from your Android phone", false, System.currentTimeMillis())
        enSegundoPlano({ Envio(this, ajustes).enviar(prueba) }) {
            ajustes.anotar("Test", "sent")
            mostrarHistorial()
            avisar("Sent. Check your iPhone.")
        }
    }

    private fun <T> enSegundoPlano(tarea: () -> T, listo: (T) -> Unit) {
        thread {
            val r = runCatching(tarea)
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                r.onSuccess(listo).onFailure { avisar("Failed: ${Reenvio.motivo(it as Exception)}") }
            }
        }
    }

    private fun mostrarHistorial() {
        v.historial.text = ajustes.historial.joinToString("\n").ifEmpty { getString(R.string.historial_vacio) }
    }

    private fun avisar(texto: String) = Toast.makeText(this, texto, Toast.LENGTH_LONG).show()
}
