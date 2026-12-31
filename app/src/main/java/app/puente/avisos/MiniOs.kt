package app.puente.avisos

import java.time.LocalTime
import java.time.format.DateTimeFormatter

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

/** La pantalla Mini OS: muestra los WhatsApp y enciende su LED con Teams y Outlook. */
class MiniOs(
    private val ajustes: Ajustes, private val contar: () -> Pendientes,
    abrir: (String) -> Conexion, latidoMs: Long = LATIDO_MS,
) : Enlace(abrir, latidoMs) {
    override fun direccion() = if (ajustes.aEsp32) ajustes.esp32Direccion else ""
    override fun latido() = Protocolo.LATIDO + Protocolo.hora() + pendientes()
    override fun pendientes() = Protocolo.pendientes(contar())
    override val apagar = Protocolo.pendientes(Pendientes())
    override val consejo = "Check that the screen is on and disconnect the Mini OS 2.0 app."
    override fun publicar(estado: String) { MiniOs.estado = estado }

    override fun enviar(a: Aviso) {
        if (!conectado || a.urgente) return // la pantalla no muestra llamadas
        when (a.tipo) {
            Tipo.WHATSAPP -> if (ajustes.filtroMencion == null || a.meMenciona) {
                encolar(Protocolo.mensaje(a))
                ajustes.anotar(a.app, "sent to Mini OS")
            }
            Tipo.TEAMS -> encolar(Protocolo.NUEVO_TEAMS)
            Tipo.OUTLOOK -> encolar(Protocolo.NUEVO_OUTLOOK)
            else -> Unit
        }
    }

    companion object {
        /** Para mostrarlo en la app. */
        @Volatile var estado = APAGADO
            private set
    }
}
