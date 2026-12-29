package app.puente.avisos

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.content.Context
import java.io.Closeable
import java.io.IOException
import java.io.OutputStream
import java.util.UUID
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Conexión abierta con un aparato. */
class Conexion(val salida: OutputStream, private val cierre: Closeable) : Closeable by cierre

/**
 * Mantiene el enlace Bluetooth con un aparato (la pantalla o la luz) y le manda líneas de texto.
 * Todo ocurre en un solo hilo; lo que llega sin enlace no se guarda.
 */
abstract class Enlace(private val abrir: (direccion: String) -> Conexion, private val latidoMs: Long) {
    private val cola = LinkedBlockingQueue<String>()
    @Volatile private var viva = true
    @Volatile private var conexion: Conexion? = null
    private var hilo: Thread? = null

    /** Dirección del aparato, o vacío si este destino está apagado. */
    protected abstract fun direccion(): String

    /** Lo que se manda al conectar y en cada latido. */
    protected abstract fun latido(): String

    /** El estado actual, cuando llegó o se leyó algo. */
    protected abstract fun pendientes(): String

    /** Lo que deja el aparato sin avisos al apagar el destino. */
    protected abstract val apagar: String

    protected abstract val consejo: String
    protected abstract fun publicar(estado: String)

    abstract fun enviar(a: Aviso)

    protected val conectado get() = conexion != null
    protected fun encolar(linea: String) { cola.offer(linea) }

    fun iniciar() { hilo = thread(name = javaClass.simpleName) { bucle() } }

    fun detener() {
        viva = false
        cerrar()
        hilo?.interrupt()
        publicar(APAGADO)
    }

    fun refrescar() { if (conectado && CONTAR !in cola) cola.offer(CONTAR) }

    private fun bucle() {
        var pausa = PAUSA_MIN
        while (viva) {
            try {
                val destino = direccion()
                if (destino.isEmpty()) {
                    publicar(APAGADO)
                    Thread.sleep(2_000)
                    continue
                }
                publicar("Connecting…")
                val c = abrir(destino)
                conexion = c
                cola.clear()
                escribir(c, latido())
                publicar(CONECTADO)
                pausa = PAUSA_MIN
                atender(c, destino)
            } catch (e: InterruptedException) {
                return
            } catch (e: SecurityException) {
                publicar("Bluetooth permission is missing")
                dormir(pausa)
            } catch (e: Exception) {
                publicar("Not connected, retrying. $consejo")
                dormir(pausa)
                pausa = minOf(pausa * 2, 60_000)
            } finally {
                cerrar()
            }
        }
    }

    private fun atender(c: Conexion, destino: String) {
        while (viva && direccion() == destino) {
            when (val linea = cola.poll(latidoMs, TimeUnit.MILLISECONDS)) {
                null -> escribir(c, latido())
                CONTAR -> escribir(c, pendientes())
                else -> escribir(c, linea)
            }
        }
        escribir(c, apagar)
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
        const val LATIDO_MS = 10_000L
        private const val CONTAR = ""
        private const val PAUSA_MIN = 5_000L
        private val SPP = UUID.fromString("00001101-0000-1000-8000-00805f9b34fb")

        /** Puerto serie Bluetooth. Si el aparato no responde en 15 s, se cierra y falla. */
        @SuppressLint("MissingPermission") // Sin permiso lanza SecurityException, que se trata arriba.
        fun porBluetooth(contexto: Context, direccion: String): Conexion {
            val radio = contexto.getSystemService(BluetoothManager::class.java)?.adapter
                ?: throw IOException("sin Bluetooth")
            val s = radio.getRemoteDevice(direccion).createRfcommSocketToServiceRecord(SPP)
            val vigia = thread(name = "bluetooth-espera") {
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
