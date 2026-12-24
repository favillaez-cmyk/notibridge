package app.puente.avisos

import android.content.Context
import android.os.Build
import android.telephony.SmsManager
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

class Envio(
    private val contexto: Context,
    private val ajustes: Ajustes,
    private val telegramUrl: String = "https://api.telegram.org",
    private val pushoverUrl: String = "https://api.pushover.net",
) {
    /** Lanza [IOException] si conviene reintentar y [ErrorDefinitivo] si no. */
    fun enviar(aviso: Aviso) {
        val titulo = listOf(aviso.app, aviso.titulo).filter { it.isNotEmpty() }.joinToString(": ")
        val texto = recortar(aviso.texto + retraso(aviso), 3000)
        when (ajustes.canal) {
            Canal.NTFY -> ntfy(titulo, texto, aviso.urgente)
            Canal.TELEGRAM -> telegram("${icono(aviso.app)} $titulo", texto)
            Canal.PUSHOVER -> pushover(titulo, texto, aviso.urgente)
            Canal.SMS -> sms("$titulo\n$texto")
        }
    }

    private fun icono(app: String) = (Tipo.entries.find { it.etiqueta == app } ?: Tipo.OTRA).icono

    private fun retraso(a: Aviso): String =
        if (System.currentTimeMillis() - a.hora < 120_000) ""
        else "\n(received at ${SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(a.hora))})"

    private fun ntfy(titulo: String, texto: String, urgente: Boolean) {
        val servidor = ajustes.ntfyServidor.trimEnd('/')
        if (!servidor.startsWith("http")) throw ErrorDefinitivo("the server address must start with https://")
        val json = JSONObject()
            .put("topic", exigir(ajustes.ntfyTema, "the ntfy topic"))
            .put("title", titulo).put("message", texto)
            .put("priority", if (urgente) 5 else 3)
        val token = ajustes.ntfyToken
        pedir("$servidor/", json, if (token.isEmpty()) null else "Bearer $token")
    }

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
        JSONObject(pedir(metodoTelegram(metodo), cuerpo, esperaMs = esperaMs))

    private fun metodoTelegram(metodo: String): String {
        val bot = exigir(ajustes.telegramBot, "the bot token")
        if (!Regex("[0-9]+:[A-Za-z0-9_-]+").matches(bot)) throw ErrorDefinitivo("the bot token format is not valid")
        return "$telegramUrl/bot$bot/$metodo"
    }

    private fun pushover(titulo: String, texto: String, urgente: Boolean) {
        pedir("$pushoverUrl/1/messages.json", JSONObject()
            .put("token", exigir(ajustes.pushoverApp, "the Pushover app token"))
            .put("user", exigir(ajustes.pushoverUsuario, "the Pushover user key"))
            .put("title", recortar(titulo, 250)).put("message", recortar(texto, 1000))
            .put("priority", if (urgente) 1 else 0))
    }

    private fun sms(texto: String) {
        val numero = exigir(ajustes.smsNumero, "the iPhone number")
        @Suppress("DEPRECATION")
        val sms = if (Build.VERSION.SDK_INT >= 31) contexto.getSystemService(SmsManager::class.java)
        else SmsManager.getDefault()
        try {
            sms.sendMultipartTextMessage(numero, null, sms.divideMessage(recortar(texto, 300)), null, null)
        } catch (e: SecurityException) {
            throw ErrorDefinitivo("permission to send SMS is missing")
        }
    }

    private fun pedir(url: String, cuerpo: JSONObject, autorizacion: String? = null, esperaMs: Int = 15_000): String {
        val c = try {
            URL(url).openConnection() as HttpURLConnection
        } catch (e: java.net.MalformedURLException) {
            throw ErrorDefinitivo("the server address is not valid")
        }
        try {
            c.requestMethod = "POST"
            c.connectTimeout = 15_000
            c.readTimeout = esperaMs
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            autorizacion?.let { c.setRequestProperty("Authorization", it) }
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
