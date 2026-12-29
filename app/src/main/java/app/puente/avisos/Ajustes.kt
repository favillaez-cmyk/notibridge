package app.puente.avisos

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class Canal { NTFY, TELEGRAM, PUSHOVER, SMS }

data class GrupoVisto(val grupo: Grupo, val bloqueado: Boolean)

/** Varios grupos que se encienden o apagan a la vez. [miembros] guarda la [clave] de cada grupo. */
data class Conjunto(val id: Int, val nombre: String, val activo: Boolean, val miembros: Set<String>)

val Grupo.clave get() = "$paquete|$id"

class Ajustes(contexto: Context) {
    private val p = contexto.getSharedPreferences("ajustes", Context.MODE_PRIVATE)

    var activo: Boolean
        get() = p.getBoolean("activo", true)
        set(v) = p.edit().putBoolean("activo", v).apply()

    /** Destinos: el canal elegido hacia el iPhone la pantalla Mini OS y la luz. Los filtros son los mismos. */
    var aIphone: Boolean
        get() = p.getBoolean("aIphone", true)
        set(v) = p.edit().putBoolean("aIphone", v).apply()

    var aEsp32: Boolean
        get() = p.getBoolean("aEsp32", false)
        set(v) = p.edit().putBoolean("aEsp32", v).apply()

    var esp32Direccion by Texto("esp32Direccion")
    var esp32Nombre by Texto("esp32Nombre")

    var aLuz: Boolean
        get() = p.getBoolean("aLuz", false)
        set(v) = p.edit().putBoolean("aLuz", v).apply()

    var luzDireccion by Texto("luzDireccion")
    var luzNombre by Texto("luzNombre")

    var soloMenciones: Boolean
        get() = p.getBoolean("soloMenciones", true)
        set(v) = p.edit().putBoolean("soloMenciones", v).apply()

    /** Cómo aparece el usuario en las menciones de WhatsApp, sin la @. */
    var nombreMencion by Texto("nombreMencion", "Fabian V.")

    var grupos: Boolean
        get() = p.getBoolean("grupos", true)
        set(v) = p.edit().putBoolean("grupos", v).apply()

    var canal: Canal
        get() = Canal.valueOf(p.getString("canal", null) ?: Canal.TELEGRAM.name)
        set(v) = p.edit().putString("canal", v.name).apply()

    /** Cualquiera que conozca el tema puede leerlo: por eso es aleatorio (~79 bits). */
    var ntfyTema: String
        get() = p.getString("ntfyTema", null) ?: temaAleatorio().also { ntfyTema = it }
        set(v) = p.edit().putString("ntfyTema", v).apply()

    var ntfyServidor by Texto("ntfyServidor", "https://ntfy.sh")
    var ntfyToken by Texto("ntfyToken")
    var telegramBot by Texto("telegramBot")
    var telegramChat by Texto("telegramChat")
    var pushoverApp by Texto("pushoverApp")
    var pushoverUsuario by Texto("pushoverUsuario")
    var smsNumero by Texto("smsNumero")

    var otras: Set<String>
        get() = p.getStringSet("otras", emptySet())!!.toSet()
        set(v) = p.edit().putStringSet("otras", v).apply()

    /** Grupos de los que ha llegado algún mensaje; los más recientes primero. */
    val gruposVistos: List<GrupoVisto>
        get() = synchronized(CANDADO) {
            val a = JSONArray(p.getString("gruposVistos", "[]"))
            (0 until a.length()).map { i ->
                val o = a.getJSONObject(i)
                GrupoVisto(
                    Grupo(o.getString("paquete"), o.getString("id"), o.getString("nombre")), o.getBoolean("bloqueado"),
                )
            }
        }

    /** ¿Se reenvía este grupo? Solo consulta; [registrarGrupo] además lo recuerda. */
    fun admiteGrupo(g: Grupo): Boolean = synchronized(CANDADO) {
        if (!grupos) return false
        val conocido = buscarGrupo(g, gruposVistos) ?: return true
        !conocido.bloqueado && conjuntos.none { !it.activo && conocido.grupo.clave in it.miembros }
    }

    private fun buscarGrupo(g: Grupo, vistos: List<GrupoVisto>): GrupoVisto? {
        val mismo = vistos.filter { it.grupo.paquete == g.paquete && (it.grupo.id == g.id || it.grupo.nombre == g.nombre) }
        // Con el identificador basta; el nombre solo sirve si una de las dos veces la app no dio identificador.
        return mismo.find { it.grupo.id == g.id }
            ?: mismo.find { it.grupo.id == it.grupo.nombre || g.id == g.nombre }
    }

    /** Recuerda el grupo para poder elegirlo en la lista y dice si está bloqueado. */
    fun registrarGrupo(g: Grupo): Boolean = synchronized(CANDADO) {
        val antes = gruposVistos
        val conocido = buscarGrupo(g, antes)
        val bloqueado = conocido?.bloqueado ?: false
        val conjuntosAntes = conjuntos
        val id = if (g.id == g.nombre && conocido != null) conocido.grupo.id else g.id
        val actual = GrupoVisto(g.copy(id = id), bloqueado)
        if (conocido != null && conocido.grupo.clave != actual.grupo.clave) {
            // La app acaba de dar el identificador real: el grupo sigue en sus conjuntos.
            guardarConjuntos(conjuntosAntes.map {
                if (conocido.grupo.clave !in it.miembros) it
                else it.copy(miembros = it.miembros - conocido.grupo.clave + actual.grupo.clave)
            })
        }
        if (antes.firstOrNull() != actual) {
            val enConjunto = conjuntos.flatMap { it.miembros }.toSet()
            val resto = antes.filter { it != conocido }
            var libres = MAX_GRUPOS
            guardarGrupos(listOf(actual) + resto.filter { it.bloqueado || it.grupo.clave in enConjunto || libres-- > 0 })
        }
        bloqueado || conjuntos.any { !it.activo && actual.grupo.clave in it.miembros }
    }

    val conjuntos: List<Conjunto>
        get() = synchronized(CANDADO) {
            val a = JSONArray(p.getString("conjuntos", "[]"))
            (0 until a.length()).map { i ->
                val o = a.getJSONObject(i)
                val m = o.getJSONArray("miembros")
                Conjunto(
                    o.getInt("id"), o.getString("nombre"), o.getBoolean("activo"),
                    (0 until m.length()).map(m::getString).toSet(),
                )
            }
        }

    /** Crea el conjunto si [id] es nulo; si no, le cambia el nombre y los miembros. */
    fun guardarConjunto(id: Int?, nombre: String, miembros: Set<String>) = synchronized(CANDADO) {
        val lista = conjuntos
        if (id != null) {
            guardarConjuntos(lista.map { if (it.id == id) it.copy(nombre = nombre, miembros = miembros) else it })
        } else {
            // Los números no se reutilizan: un botón antiguo de Telegram no debe tocar un conjunto nuevo.
            val nuevo = p.getInt("ultimoConjunto", 0) + 1
            p.edit().putInt("ultimoConjunto", nuevo).apply()
            guardarConjuntos(lista + Conjunto(nuevo, nombre, true, miembros))
        }
    }

    fun activarConjunto(id: Int, si: Boolean) = synchronized(CANDADO) {
        guardarConjuntos(conjuntos.map { if (it.id == id) it.copy(activo = si) else it })
    }

    fun borrarConjunto(id: Int) = synchronized(CANDADO) { guardarConjuntos(conjuntos.filter { it.id != id }) }

    private fun guardarConjuntos(lista: List<Conjunto>) {
        val a = JSONArray()
        lista.forEach {
            a.put(JSONObject().put("id", it.id).put("nombre", it.nombre).put("activo", it.activo)
                .put("miembros", JSONArray(it.miembros)))
        }
        p.edit().putString("conjuntos", a.toString()).apply()
    }

    fun bloquearGrupos(cambios: Map<Grupo, Boolean>) = synchronized(CANDADO) {
        guardarGrupos(gruposVistos.map { v ->
            val nuevo = cambios.entries.find { it.key.paquete == v.grupo.paquete && it.key.id == v.grupo.id }?.value
            v.copy(bloqueado = nuevo ?: v.bloqueado)
        })
    }

    private fun guardarGrupos(lista: List<GrupoVisto>) {
        val a = JSONArray()
        lista.forEach {
            a.put(JSONObject().put("paquete", it.grupo.paquete).put("id", it.grupo.id)
                .put("nombre", it.grupo.nombre).put("bloqueado", it.bloqueado))
        }
        p.edit().putString("gruposVistos", a.toString()).apply()
    }

    fun reenviar(t: Tipo) = p.getBoolean("reenviar.$t", true)
    fun reenviar(t: Tipo, v: Boolean) = p.edit().putBoolean("reenviar.$t", v).apply()

    /** Correo y Teams llevan datos de la empresa: de fábrica solo viaja quién escribe. */
    fun contenido(t: Tipo) = p.getBoolean("contenido.$t", t != Tipo.OUTLOOK && t != Tipo.TEAMS)
    fun contenido(t: Tipo, v: Boolean) = p.edit().putBoolean("contenido.$t", v).apply()

    /** Historial sin contenido: solo hora, app y resultado. */
    val historial: List<String> get() = p.getString("historial", "")!!.lines().filter { it.isNotEmpty() }

    fun anotar(app: String, resultado: String) = synchronized(CANDADO) {
        val hora = SimpleDateFormat("MMM d HH:mm:ss", Locale.ENGLISH).format(Date())
        val linea = "$hora  $app: $resultado".replace('\n', ' ')
        p.edit().putString("historial", (listOf(linea) + historial).take(20).joinToString("\n")).apply()
    }

    private inner class Texto(val clave: String, val inicial: String = "") {
        operator fun getValue(a: Any?, b: Any?): String = p.getString(clave, null) ?: inicial
        operator fun setValue(a: Any?, b: Any?, v: String) = p.edit().putString(clave, v.trim()).apply()
    }

    private companion object {
        val CANDADO = Any()
        const val MAX_GRUPOS = 200
        fun temaAleatorio(): String {
            val letras = "abcdefghjkmnpqrstuvwxyz23456789" // sin caracteres que se confundan
            val azar = SecureRandom()
            return "alerts-" + (1..16).map { letras[azar.nextInt(letras.length)] }.joinToString("")
        }
    }
}
