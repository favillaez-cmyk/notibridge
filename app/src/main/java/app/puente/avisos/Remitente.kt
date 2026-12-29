package app.puente.avisos

import java.text.Normalizer
import java.util.Locale

/** Nombres y menciones de WhatsApp. Reglas tomadas de la app «Mini OS 2.0». */
object Remitente {
    private val ETIQUETAS = setOf("", "mention", "mencion", "reply", "respuesta", "whatsapp", "you", "tu")
    private val INVISIBLES = Regex("[\\u200B-\\u200F\\u202A-\\u202E\\u2060-\\u2069\\uFEFF]")
    private val ACENTOS = Regex("\\p{M}+")

    /** Sin acentos ni los caracteres invisibles que WhatsApp pone alrededor de las menciones. */
    fun sinAdornos(s: String) =
        Normalizer.normalize(s, Normalizer.Form.NFKD).replace(ACENTOS, "").replace(INVISIBLES, "")

    private fun plano(s: String) = sinAdornos(s).lowercase(Locale.ROOT)

    fun menciona(texto: String, nombre: String): Boolean {
        val buscado = plano(nombre).trim().removePrefix("@")
        return buscado.isNotEmpty() && plano(texto).contains("@$buscado")
    }

    /** WhatsApp a veces pone «Mention» o «Reply» en lugar de un nombre. */
    fun esEtiqueta(s: String?) = s == null || plano(s).trim() in ETIQUETAS

    /** Quita «~» del inicio (contactos no guardados) y « (3 messages)» del final. */
    private fun limpio(s: String?): String? = s?.takeUnless(::esEtiqueta)
        ?.replaceFirst(Regex("^\\s*~\\s*"), "")?.replaceFirst(Regex("\\s*\\(\\d+[^)]*\\)\\s*$"), "")
        ?.trim()?.takeIf { it.isNotEmpty() }

    /** «Persona (Grupo)», o solo la persona en un chat directo. */
    fun nombre(titulo: String?, conversacion: String?, autor: String?): String {
        var grupo = limpio(conversacion)
        var persona = limpio(autor)
        val chat = limpio(titulo)
        if (chat != null && ": " in chat) { // algunos títulos vienen como «Grupo: Persona»
            grupo = grupo ?: limpio(chat.substringBefore(": "))
            persona = persona ?: limpio(chat.substringAfter(": "))
        } else if (persona == null) {
            persona = chat
        } else if (grupo == null && chat != persona) {
            grupo = chat
        }
        val quien = persona ?: grupo ?: "WhatsApp"
        return if (grupo != null && grupo != quien) "$quien ($grupo)" else quien
    }
}
