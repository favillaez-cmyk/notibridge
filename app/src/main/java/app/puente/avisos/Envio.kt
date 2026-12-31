package app.puente.avisos

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Error que no se arregla reintentando (clave errónea, dato que falta). */
class ErrorDefinitivo(mensaje: String) : Exception(mensaje)

/** Único punto de salida a internet: habla directamente con la API de bots de Telegram. */
class Envio(
    private val ajustes: Ajustes,
    private val telegramUrl: String = "https://api.telegram.org",
) {
    /** Lanza [IOException] si conviene reintentar y [ErrorDefinitivo] si no. */
    fun enviar(aviso: Aviso) {
        val titulo = listOf(aviso.app, aviso.titulo).filter { it.isNotEmpty() }.joinToString(": ")
        val texto = recortar(aviso.texto + retraso(aviso), 3000)
        telegram("${icono(aviso.app)} $titulo", texto)
    }

    private fun icono(app: String) = (Tipo.entries.find { it.etiqueta == app } ?: Tipo.OTRA).icono

    private fun retraso(a: Aviso): String =
        if (System.currentTimeMillis() - a.hora < 120_000) ""
        else "\n(received at ${SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(a.hora))})"

    private fun telegram(titulo: String, texto: String) {
        telegramPedir("sendMessage", JSONObject()
            .put("chat_id", exigir(ajustes.telegramChat, "the Telegram chat"))
            .put("text", "$titulo\n$texto")
            .put("link_preview_options", JSONObject().put("is_disabled", true)))
    }

    /** Busca el chat de la última persona que le escribió al bot. */
    fun detectarChat(): String {
        val r = telegramPedir("getUpdates", JSONObject())
        val lista = r.optJSONArray("result") ?: JSONArray()
        for (i in lista.length() - 1 downTo 0) {
            val chat = lista.getJSONObject(i).optJSONObject("message")?.optJSONObject("chat") ?: continue
            if (chat.optString("type") == "private") return chat.getLong("id").toString()
        }
        throw ErrorDefinitivo("no messages found. Send “hello” to the bot from your iPhone and try again")
    }

    fun telegramPedir(metodo: String, cuerpo: JSONObject, esperaMs: Int = 15_000) =
        JSONObject(pedir(metodoTelegram(metodo), cuerpo, esperaMs))

    private fun metodoTelegram(metodo: String): String {
        val bot = exigir(ajustes.telegramBot, "the bot token")
        if (!Regex("[0-9]+:[A-Za-z0-9_-]+").matches(bot)) throw ErrorDefinitivo("the bot token format is not valid")
        return "$telegramUrl/bot$bot/$metodo"
    }

    private fun pedir(url: String, cuerpo: JSONObject, esperaMs: Int): String {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.requestMethod = "POST"
            c.connectTimeout = 15_000
            c.readTimeout = esperaMs
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            c.outputStream.use { it.write(cuerpo.toString().toByteArray()) }
            val codigo = c.responseCode
            if (codigo in 200..299) return c.inputStream.bufferedReader().use { it.readText() }
            if (codigo == 429) throw IOException("message limit reached")
            if (codigo >= 500) throw IOException("the service is not responding ($codigo)")
            throw ErrorDefinitivo("the service rejected the message ($codigo); check your details")
        } finally {
            c.disconnect()
        }
    }

    private fun exigir(valor: String, nombre: String) = valor.ifEmpty { throw ErrorDefinitivo("missing: $nombre") }

    private fun recortar(s: String, max: Int) = if (s.length <= max) s else s.take(max - 1) + "…"
}
