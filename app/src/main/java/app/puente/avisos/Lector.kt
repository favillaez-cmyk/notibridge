package app.puente.avisos

import android.app.Notification
import android.os.Build
import android.os.Bundle
import android.os.Parcelable
import android.service.notification.StatusBarNotification

/** [icono] encabeza cada aviso en Telegram; los logos reales exigen que el dueño del bot tenga Premium. */
enum class Tipo(val etiqueta: String, val icono: String) {
    WHATSAPP("WhatsApp", "🟢"), LLAMADAS("Calls", "📞"), SMS("Text messages", "💬"),
    OUTLOOK("Outlook", "📧"), TEAMS("Teams", "🟣"), OTRA("Other app", "🔔");

    val nombreEnMenu get() = if (this == OTRA) "Other selected apps" else etiqueta
}

data class Aviso(
    val app: String,
    val titulo: String,
    val texto: String,
    val urgente: Boolean,
    val hora: Long,
    /** Solo para la pantalla Mini OS. */
    val tipo: Tipo? = null,
    val remitente: String = titulo,
    val meMenciona: Boolean = false,
)

/** Un chat de grupo. [id] no cambia aunque el grupo cambie de nombre, si la app lo facilita. */
data class Grupo(val paquete: String, val id: String, val nombre: String)

/** Decide de qué tipo es una app según su paquete. */
class Clasificador(private val appSms: String?, private val appTelefono: String?) {
    fun tipo(paquete: String): Tipo? = when {
        paquete in WHATSAPP -> Tipo.WHATSAPP
        paquete == "com.microsoft.office.outlook" -> Tipo.OUTLOOK
        paquete == "com.microsoft.teams" -> Tipo.TEAMS
        paquete == appTelefono || paquete in TELEFONO -> Tipo.LLAMADAS
        paquete == appSms || paquete in SMS -> Tipo.SMS
        else -> null
    }

    private companion object {
        val WHATSAPP = setOf("com.whatsapp", "com.whatsapp.w4b")
        val TELEFONO = setOf(
            "com.android.server.telecom", "com.android.phone", "com.android.dialer",
            "com.android.incallui", "com.google.android.dialer",
            "com.samsung.android.dialer", "com.samsung.android.incallui",
        )
        val SMS = setOf(
            "com.google.android.apps.messaging", "com.samsung.android.messaging", "com.android.mms",
        )
    }
}

/** Convierte notificaciones del sistema en avisos y descarta repetidas y ruido. */
class Lector(private val reloj: () -> Long = System::currentTimeMillis) {
    private val ultimaHora = memoria<Long>()
    private val vistos = memoria<Long>()

    @Synchronized
    fun leer(
        sbn: StatusBarNotification, tipo: Tipo, app: String,
        conContenido: Boolean, nombreMencion: String = "", admiteGrupo: (Grupo) -> Boolean,
    ): List<Aviso> {
        val n = sbn.notification
        val x = n.extras ?: return emptyList()
        val titulo = tituloDe(x)

        if (n.category == Notification.CATEGORY_CALL) return llamadaEntrante(sbn, app, titulo)
        if (n.flags and RUIDO != 0) return emptyList()
        if (n.category in CATEGORIAS_RUIDO) return emptyList()

        val mensajes = mensajes(x)
        if (mensajes.isNotEmpty()) {
            val grupo = grupoDe(sbn)
            // Se marcan como vistos aunque el grupo esté bloqueado: al desbloquearlo no llega lo atrasado.
            val nuevos = nuevos(sbn.key, mensajes)
            if (grupo != null && !admiteGrupo(grupo)) return emptyList()
            return nuevos.map {
                val quien = if (grupo != null && it.autor != null) "${it.autor} · ${grupo.nombre}" else titulo
                aviso(app, quien, it.texto, conContenido, it.hora.takeIf { h -> h > 0 } ?: sbn.postTime).copy(
                    tipo = tipo, meMenciona = Remitente.menciona(it.texto, nombreMencion),
                    remitente = Remitente.nombre(
                        x.texto(Notification.EXTRA_TITLE), x.texto(Notification.EXTRA_CONVERSATION_TITLE), it.autor,
                    ),
                )
            }
        }

        val texto = x.texto(Notification.EXTRA_BIG_TEXT) ?: x.texto(Notification.EXTRA_TEXT) ?: ""
        if (titulo.isEmpty() && texto.isEmpty()) return emptyList()
        if (repetido("${sbn.key}|${n.`when`}|$titulo|$texto", SEIS_HORAS)) return emptyList()
        // En llamadas perdidas el texto suele ser el número o el nombre: siempre se envía.
        return listOf(aviso(app, titulo, texto, conContenido || tipo == Tipo.LLAMADAS, sbn.postTime)
            .copy(tipo = tipo, meMenciona = Remitente.menciona(texto, nombreMencion)))
    }

    private fun llamadaEntrante(sbn: StatusBarNotification, app: String, titulo: String): List<Aviso> {
        val n = sbn.notification
        val clase = n.extras.getInt("android.callType", 0) // Notification.CallStyle
        // Las llamadas salientes o en curso no abren pantalla completa.
        val entrante = if (clase != 0) clase == 1 else n.fullScreenIntent != null
        if (!entrante || repetido("llamada|${sbn.packageName}|$titulo", UN_MINUTO)) return emptyList()
        return listOf(Aviso(app, "Incoming call", titulo.ifEmpty { "Unknown number" }, true, sbn.postTime))
    }

    /** Cuenta lo que sigue sin leer. Cada app quita su notificación cuando se lee el chat o el correo. */
    fun pendientes(
        activas: List<StatusBarNotification>, tipoDe: (String) -> Tipo?,
        admiteGrupo: (Grupo) -> Boolean, mencion: String?,
    ): Pendientes {
        val cuenta = mutableMapOf<Tipo, Int>()
        val conHijas = mutableSetOf<Tipo>()
        val resumenes = mutableSetOf<Tipo>()
        for (sbn in activas) {
            val tipo = tipoDe(sbn.packageName) ?: continue
            val n = sbn.notification
            val fija = Notification.FLAG_ONGOING_EVENT or Notification.FLAG_FOREGROUND_SERVICE
            if (n.flags and fija != 0 || n.category == Notification.CATEGORY_CALL || n.category in CATEGORIAS_RUIDO) continue
            if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) { resumenes += tipo; continue }
            conHijas += tipo
            if (grupoDe(sbn)?.let(admiteGrupo) == false) continue
            if (tipo == Tipo.WHATSAPP && mencion != null && textos(n.extras).none { Remitente.menciona(it, mencion) }) continue
            cuenta.merge(tipo, 1, Int::plus)
        }
        // Algunas versiones de Teams y Outlook solo dejan el resumen.
        fun de(t: Tipo) = cuenta[t] ?: if (t in resumenes && t !in conHijas) 1 else 0
        return Pendientes(cuenta[Tipo.WHATSAPP] ?: 0, de(Tipo.TEAMS), de(Tipo.OUTLOOK))
    }

    private fun textos(x: Bundle): List<String> =
        mensajes(x).map { it.texto } + listOfNotNull(x.texto(Notification.EXTRA_TEXT), x.texto(Notification.EXTRA_BIG_TEXT))

    private fun tituloDe(x: Bundle) =
        x.texto(Notification.EXTRA_CONVERSATION_TITLE)?.takeUnless(Remitente::esEtiqueta)
            ?: x.texto(Notification.EXTRA_TITLE) ?: ""

    private fun grupoDe(sbn: StatusBarNotification): Grupo? {
        val x = sbn.notification.extras ?: return null
        @Suppress("DEPRECATION")
        if (x.getParcelableArray(Notification.EXTRA_MESSAGES).isNullOrEmpty()) return null
        if (!x.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION) &&
            x.texto(Notification.EXTRA_CONVERSATION_TITLE) == null
        ) return null
        val nombre = tituloDe(x).replace(CONTADOR, "")
        return Grupo(sbn.packageName, sbn.notification.shortcutId ?: nombre, nombre)
    }

    private fun aviso(app: String, titulo: String, texto: String, conContenido: Boolean, hora: Long) =
        Aviso(app, titulo, if (conContenido) texto else "You have a new notification", false, hora)

    private data class Mensaje(val autor: String?, val texto: String, val hora: Long)

    /** Mensajes ajenos de una conversación, del más antiguo al más reciente. */
    private fun mensajes(x: Bundle): List<Mensaje> {
        @Suppress("DEPRECATION")
        val crudos: Array<Parcelable> = x.getParcelableArray(Notification.EXTRA_MESSAGES) ?: return emptyList()
        val yo = x.texto(Notification.EXTRA_SELF_DISPLAY_NAME)
        return crudos.filterIsInstance<Bundle>().mapNotNull { b ->
            val autor = b.texto("sender") ?: autorPersona(b) ?: return@mapNotNull null
            if (autor == yo) return@mapNotNull null
            Mensaje(autor, b.texto("text") ?: "(attachment)", b.getLong("time"))
        }
    }

    @Suppress("DEPRECATION")
    private fun autorPersona(b: Bundle): String? =
        if (Build.VERSION.SDK_INT >= 28)
            b.getParcelable<android.app.Person>("sender_person")?.name?.toString()
        else null

    /** Cada notificación trae el historial del chat: solo interesan los posteriores al último visto. */
    private fun nuevos(clave: String, mensajes: List<Mensaje>): List<Mensaje> {
        val previa = ultimaHora[clave]
        val nuevos = if (previa == null) mensajes.takeLast(1) else mensajes.filter { it.hora > previa }
        ultimaHora[clave] = maxOf(previa ?: 0, mensajes.maxOf { it.hora })
        return nuevos
    }

    private fun repetido(huella: String, ventana: Long): Boolean {
        val ahora = reloj()
        val antes = vistos.put(huella, ahora)
        return antes != null && ahora - antes < ventana
    }

    private companion object {
        // WhatsApp añade al nombre del grupo « (3 mensajes)».
        val CONTADOR = Regex("""\s\(\d+\s[^()]*\)$""")
        const val UN_MINUTO = 60_000L
        const val SEIS_HORAS = 6 * 3_600_000L
        const val RUIDO = Notification.FLAG_GROUP_SUMMARY or
            Notification.FLAG_ONGOING_EVENT or Notification.FLAG_FOREGROUND_SERVICE
        val CATEGORIAS_RUIDO = setOf(
            Notification.CATEGORY_PROGRESS, Notification.CATEGORY_SERVICE, Notification.CATEGORY_TRANSPORT,
        )

        fun <V> memoria() = object : LinkedHashMap<String, V>(64, 0.75f, true) {
            override fun removeEldestEntry(eldest: Map.Entry<String, V>) = size > 500
        }

        fun Bundle.texto(clave: String): String? =
            getCharSequence(clave)?.toString()?.trim()?.takeIf { it.isNotEmpty() }
    }
}
