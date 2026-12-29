package app.puente.avisos

import org.json.JSONArray
import org.json.JSONObject

/** Atiende los botones que el usuario pulsa en Telegram. Solo obedece al chat configurado. */
class Mando(private val ajustes: Ajustes, private val envio: Envio) {
    private var siguiente = 0L

    /** Espera órdenes hasta [espera] segundos y las aplica. */
    fun atender(espera: Int) {
        val r = envio.telegramPedir(
            "getUpdates",
            JSONObject().put("offset", siguiente).put("timeout", espera)
                .put("allowed_updates", JSONArray(listOf("message", "callback_query"))),
            esperaMs = (espera + 15) * 1000,
        ).optJSONArray("result") ?: return
        for (i in 0 until r.length()) {
            val u = r.getJSONObject(i)
            siguiente = u.getLong("update_id") + 1
            u.optJSONObject("callback_query")?.let(::boton)
            u.optJSONObject("message")?.let { if (esMio(it)) enviarMenu() }
        }
    }

    fun enviarMenu() {
        envio.telegramPedir("sendMessage", cuerpo().put("chat_id", ajustes.telegramChat))
    }

    private fun esMio(mensaje: JSONObject?): Boolean {
        val chat = mensaje?.optJSONObject("chat") ?: return false
        return chat.optString("type") == "private" && chat.optLong("id").toString() == ajustes.telegramChat
    }

    private fun boton(c: JSONObject) {
        val mensaje = c.optJSONObject("message")
        if (!esMio(mensaje)) return
        val cambio = aplicar(c.optString("data"))
        // Los botones caducan en Telegram: que falle la respuesta visual no deshace el cambio.
        try {
            envio.telegramPedir("answerCallbackQuery", JSONObject().put("callback_query_id", c.getString("id")))
            if (cambio) envio.telegramPedir(
                "editMessageText",
                cuerpo().put("chat_id", ajustes.telegramChat).put("message_id", mensaje!!.getLong("message_id")),
            )
        } catch (e: ErrorDefinitivo) {
            ajustes.anotar("Telegram", "old button; the change was applied")
        }
    }

    /** Cada botón lleva el estado deseado, así repetir una pulsación no lo invierte. */
    private fun aplicar(orden: String): Boolean {
        val partes = orden.split(":")
        val si = partes.last() == "1"
        val tipo = Tipo.entries.find { it.name == partes.getOrNull(1) }
        when {
            partes[0] == "activo" -> ajustes.activo = si
            partes[0] == "iphone" -> ajustes.aIphone = si
            partes[0] == "esp32" -> ajustes.aEsp32 = si
            partes[0] == "luz" -> ajustes.aLuz = si
            partes[0] == "grupos" -> ajustes.grupos = si
            partes[0] == "conjunto" -> ajustes.activarConjunto(partes.getOrNull(1)?.toIntOrNull() ?: return false, si)
            partes[0] == "tipo" && tipo != null -> ajustes.reenviar(tipo, si)
            partes[0] == "texto" && tipo != null -> ajustes.contenido(tipo, si)
            else -> return false
        }
        return true
    }

    private fun cuerpo(): JSONObject {
        val filas = JSONArray()
        filas.put(fila(boton(if (ajustes.activo) "⏸ Pause all" else "▶️ Resume all", "activo", !ajustes.activo)))
        val destinos = fila(boton("${marca(ajustes.aIphone)} 📱 iPhone", "iphone", !ajustes.aIphone))
        if (ajustes.esp32Direccion.isNotEmpty()) {
            destinos.put(boton("${marca(ajustes.aEsp32)} 🖥 Mini OS", "esp32", !ajustes.aEsp32))
        }
        if (ajustes.luzDireccion.isNotEmpty()) {
            destinos.put(boton("${marca(ajustes.aLuz)} 💡 Light", "luz", !ajustes.aLuz))
        }
        filas.put(destinos)
        for (t in Tipo.entries) {
            val si = ajustes.reenviar(t)
            val f = fila(boton("${marca(si)} ${t.icono} ${t.nombreEnMenu}", "tipo:${t.name}", !si))
            if (t != Tipo.LLAMADAS) {
                val texto = ajustes.contenido(t)
                f.put(boton(if (texto) "Text shown" else "Text hidden", "texto:${t.name}", !texto))
            }
            filas.put(f)
        }
        filas.put(fila(boton("${marca(ajustes.grupos)} Group chats", "grupos", !ajustes.grupos)))
        for (c in ajustes.conjuntos) {
            filas.put(fila(boton("${marca(c.activo)} 👥 ${c.nombre}", "conjunto:${c.id}", !c.activo)))
        }
        val estado = if (ajustes.activo) "Alerts are on." else "Alerts are paused."
        return JSONObject()
            .put("text", "$estado Tap a button to change what you receive.")
            .put("reply_markup", JSONObject().put("inline_keyboard", filas))
    }

    private fun marca(si: Boolean) = if (si) "✅" else "❌"
    private fun fila(b: JSONObject) = JSONArray().put(b)
    private fun boton(texto: String, orden: String, valor: Boolean) =
        JSONObject().put("text", texto).put("callback_data", "$orden:${if (valor) 1 else 0}")
}
