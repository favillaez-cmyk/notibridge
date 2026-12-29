package app.puente.avisos

/**
 * La luz NotiLed (Arduino Nano + HC-05 + LED RGB, en arduino/NotiLed): un color por cada tipo sin leer.
 * El Nano no responde, así que el estado completo se repite en cada latido.
 */
class Luz(
    private val ajustes: Ajustes, private val contar: () -> Set<Tipo>,
    abrir: (String) -> Conexion, latidoMs: Long = LATIDO_MS,
) : Enlace(abrir, latidoMs) {
    override fun direccion() = if (ajustes.aLuz) ajustes.luzDireccion else ""
    // El salto inicial descarta cualquier resto de una línea cortada.
    override fun latido() = "\n" + pendientes()
    override fun pendientes() = linea(contar())
    override val apagar = linea(emptySet())
    override val consejo = "Check that the light has power and is paired."
    override fun publicar(estado: String) { Luz.estado = estado }

    /** Lo pendiente ya lo cuenta [pendientes]; aquí solo importa que está sonando una llamada. */
    override fun enviar(a: Aviso) { if (conectado && a.urgente) encolar("RING\n") }

    companion object {
        @Volatile var estado = APAGADO
            private set

        fun linea(tipos: Set<Tipo>) = "LED|" + tipos.sorted().joinToString("") {
            when (it) {
                Tipo.WHATSAPP -> "W"
                Tipo.LLAMADAS -> "C"
                Tipo.SMS -> "S"
                Tipo.OUTLOOK -> "O"
                Tipo.TEAMS -> "T"
                Tipo.OTRA -> "X"
            }
        } + "\n"
    }
}
