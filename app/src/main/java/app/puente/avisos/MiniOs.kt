package app.puente.avisos

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.content.Context
import java.io.Closeable
import java.io.IOException
import java.io.OutputStream
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.UUID
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Lo que queda sin leer en el teléfono, ya filtrado: decide el LED de la pantalla. */
data class Pendientes(val whatsapp: Int = 0, val teams: Int = 0, val outlook: Int = 0)

/** Líneas que entiende el firmware ESP32_MiniOS2: ASCII, una por mensaje. */
object Protocolo {
    fun mensaje(a: Aviso, hora: LocalTime = LocalTime.now()) =
        "WA|${recortar(ascii(a.remitente).replace('|', '/'), 40)}|${hora.format(HM)}|${recortar(ascii(a.texto), 112)}\n"

    fun pendientes(p: Pendientes) = "MENC|${p.whatsapp}\nTEAM|${p.teams}\nOUTL|${p.outlook}\n"
    fun hora(hora: LocalTime = LocalTime.now()) = "HORA|${hora.format(HMS)}\n"
    const val LATIDO = "PING\n"
    const val NUEVO_TEAMS = "NEW|T\n"
    const val NUEVO_OUTLOOK = "NEW|O\n"

    private val HM = DateTimeFormatter.ofPattern("HH:mm", java.util.Locale.ROOT)
    private val HMS = DateTimeFormatter.ofPattern("HH:mm:ss", java.util.Locale.ROOT)
    private fun ascii(s: String) = Remitente.sinAdornos(s)
        .replace(Regex("\\s+"), " ").replace(Regex("[^ -~]+"), "?").trim().ifEmpty { "?" }
    private fun recortar(s: String, max: Int) = if (s.length <= max) s else s.take(max - 3) + "..."
}

/** Conexión abierta con la pantalla. */
class Conexion(val salida: OutputStream, private val cierre: Closeable) : Closeable by cierre

/**
 * Mantiene el enlace Bluetooth con la pantalla Mini OS y le manda los avisos.
 * Todo ocurre en un solo hilo; los avisos que llegan sin enlace no se guardan.
 */
class MiniOs(
    private val ajustes: Ajustes,
    private val contar: () -> Pendientes,
    private val abrir: () -> Conexion,
    private val latidoMs: Long = 10_000,
) {
    private val cola = LinkedBlockingQueue<String>()
    @Volatile private var viva = true
    @Volatile private var conexion: Conexion? = null
    private var hilo: Thread? = null

    fun iniciar() { hilo = thread(name = "mini-os") { bucle() } }

    fun detener() {
        viva = false
        cerrar()
        hilo?.interrupt()
        estado = APAGADO
    }

    fun enviar(a: Aviso) {
        if (conexion == null || a.urgente) return // la pantalla no muestra llamadas
        when (a.tipo) {
            Tipo.WHATSAPP -> if (!ajustes.soloMenciones || a.meMenciona) {
                cola.offer(Protocolo.mensaje(a))
                ajustes.anotar(a.app, "sent to Mini OS")
            }
            Tipo.TEAMS -> cola.offer(Protocolo.NUEVO_TEAMS)
            Tipo.OUTLOOK -> cola.offer(Protocolo.NUEVO_OUTLOOK)
            else -> Unit
        }
    }

    /** Vuelve a contar los pendientes: llegó o se leyó algo. */
    fun refrescar() { if (conexion != null && CONTAR !in cola) cola.offer(CONTAR) }

    private fun bucle() {
        var pausa = PAUSA_MIN
        while (viva) {
            try {
                if (!ajustes.aEsp32 || ajustes.esp32Direccion.isEmpty()) {
                    estado = APAGADO
                    Thread.sleep(2_000)
                    continue
                }
                estado = "Connecting…"
                val c = abrir()
                conexion = c
                cola.clear()
                escribir(c, Protocolo.LATIDO + Protocolo.hora() + Protocolo.pendientes(contar()))
                estado = CONECTADO
                pausa = PAUSA_MIN
                atender(c)
            } catch (e: InterruptedException) {
                return
            } catch (e: SecurityException) {
                estado = "Bluetooth permission is missing"
                dormir(pausa)
            } catch (e: Exception) {
                estado = "Not connected, retrying. Check that the screen is on and disconnect the Mini OS 2.0 app."
                dormir(pausa)
                pausa = minOf(pausa * 2, 60_000)
            } finally {
                cerrar()
            }
        }
    }

    private fun atender(c: Conexion) {
        val direccion = ajustes.esp32Direccion
        while (viva && ajustes.aEsp32 && ajustes.esp32Direccion == direccion) {
            when (val linea = cola.poll(latidoMs, TimeUnit.MILLISECONDS)) {
                null -> escribir(c, Protocolo.LATIDO + Protocolo.hora() + Protocolo.pendientes(contar()))
                CONTAR -> escribir(c, Protocolo.pendientes(contar()))
                else -> escribir(c, linea)
            }
        }
        // Al apagar el envío, la pantalla no debe quedarse con el LED avisando.
        escribir(c, Protocolo.pendientes(Pendientes()))
        Thread.sleep(200)
    }

    private fun escribir(c: Conexion, lineas: String) {
        c.salida.write(lineas.toByteArray(Charsets.US_ASCII))
        c.salida.flush()
    }

    private fun dormir(ms: Long) = try { Thread.sleep(ms) } catch (e: InterruptedException) { viva = false }

    private fun cerrar() {
        val c = conexion ?: return
        conexion = null
        try { c.close() } catch (e: IOException) { /* ya estaba cerrada */ }
    }

    companion object {
        const val APAGADO = "Off"
        const val CONECTADO = "✓ Connected"
        private const val CONTAR = ""
        private const val PAUSA_MIN = 5_000L
        private val SPP = UUID.fromString("00001101-0000-1000-8000-00805f9b34fb")

        /** Para mostrarlo en la app. */
        @Volatile var estado = APAGADO
            private set

        /** Puerto serie Bluetooth. Si la pantalla no responde en 15 s, se cierra y falla. */
        @SuppressLint("MissingPermission") // Sin permiso lanza SecurityException, que se trata arriba.
        fun porBluetooth(contexto: Context, direccion: String): Conexion {
            val radio = contexto.getSystemService(BluetoothManager::class.java)?.adapter
                ?: throw IOException("sin Bluetooth")
            val s = radio.getRemoteDevice(direccion).createRfcommSocketToServiceRecord(SPP)
            val vigia = thread(name = "mini-os-espera") {
                try { Thread.sleep(15_000); s.close() } catch (e: InterruptedException) { /* conectó a tiempo */ }
            }
            try {
                s.connect()
            } catch (e: Exception) {
                s.close()
                throw e
            } finally {
                vigia.interrupt()
            }
            return Conexion(s.outputStream, s)
        }
    }
}
