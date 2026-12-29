package app.puente.avisos

import android.app.Notification
import android.app.PendingIntent
import android.app.Person
import android.content.Context
import android.content.Intent
import android.os.Process
import android.service.notification.StatusBarNotification
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.WorkManagerTestInitHelper
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 34])
class AvisosTest {
    private val ctx: Context get() = RuntimeEnvironment.getApplication()
    private val servidor = MockWebServer()
    private var ahora = 1_000_000L
    private val lector = Lector { ahora }

    @Before fun abrir() = servidor.start()
    @After fun cerrar() = servidor.shutdown()

    private fun sbn(paquete: String, n: Notification, id: Int = 1) =
        StatusBarNotification(paquete, paquete, id, null, 10_000, 1, 0, n, Process.myUserHandle(), ahora)

    private fun base() = Notification.Builder(ctx, "c").setSmallIcon(android.R.drawable.ic_dialog_info)
    private fun simple(t: String, x: String) = base().setContentTitle(t).setContentText(x).setWhen(5).build()

    private fun chat(vararg m: Triple<String?, String, Long>, grupo: String? = null): Notification {
        val s = Notification.MessagingStyle(Person.Builder().setName("Yo").build())
        grupo?.let { s.setConversationTitle(it).setGroupConversation(true) }
        m.forEach { (quien, texto, hora) ->
            s.addMessage(texto, hora, quien?.let { Person.Builder().setName(it).build() })
        }
        return base().setContentTitle(grupo ?: "Ana").setStyle(s).build()
    }

    private fun leer(s: StatusBarNotification, t: Tipo = Tipo.WHATSAPP, contenido: Boolean = true, grupos: Boolean = true) =
        lector.leer(s, t, t.etiqueta, contenido) { grupos }

    @Test fun clasificaLasAppsPedidas() {
        val c = Clasificador("mi.sms", "mi.telefono")
        assertEquals(Tipo.WHATSAPP, c.tipo("com.whatsapp.w4b"))
        assertEquals(Tipo.OUTLOOK, c.tipo("com.microsoft.office.outlook"))
        assertEquals(Tipo.TEAMS, c.tipo("com.microsoft.teams"))
        assertEquals(Tipo.SMS, c.tipo("mi.sms"))
        assertEquals(Tipo.LLAMADAS, c.tipo("mi.telefono"))
        assertNull(c.tipo("com.otra"))
    }

    @Test fun chatSoloEnviaLosMensajesNuevosYNoLosMios() {
        assertEquals(listOf("hola"), leer(sbn("com.whatsapp", chat(Triple("Ana", "hola", 1)))).map { it.texto })
        val sig = chat(Triple("Ana", "hola", 1), Triple(null, "mío", 2), Triple("Ana", "ok", 3), Triple("Ana", "ok", 4))
        assertEquals(listOf("ok", "ok"), leer(sbn("com.whatsapp", sig)).map { it.texto })
        assertTrue(leer(sbn("com.whatsapp", sig)).isEmpty())
    }

    @Test fun grupos() {
        val n = chat(Triple("Ana", "hola", 1), grupo = "Equipo")
        assertTrue(leer(sbn("com.whatsapp", n, 1), grupos = false).isEmpty())
        assertEquals("Ana · Equipo", leer(sbn("com.whatsapp", n, 2)).single().titulo)
    }

    @Test fun bloqueaSoloLosGruposElegidos() {
        val a = Ajustes(ctx)
        fun llega(nombre: String, hora: Long, id: Int, atajo: String? = null): List<Aviso> {
            val n = chat(Triple("Ana", "m$hora", hora), grupo = nombre)
            if (atajo != null) org.robolectric.util.ReflectionHelpers.setField(n, "mShortcutId", atajo)
            return lector.leer(sbn("com.whatsapp", n, id), Tipo.WHATSAPP, "WhatsApp", true) { !a.registrarGrupo(it) }
        }
        assertEquals("Ana · Fútbol", llega("Fútbol", 1, 1, "f@g.us").single().titulo)
        assertEquals(1, llega("Familia", 1, 2).size)
        a.bloquearGrupos(mapOf(a.gruposVistos.first { it.grupo.nombre == "Fútbol" }.grupo to true))

        assertTrue(llega("Fútbol (2 mensajes)", 2, 1, "f@g.us").isEmpty())
        assertTrue("sin identificador", llega("Fútbol", 3, 1).isEmpty())
        assertTrue("renombrado", llega("Fútbol 5", 4, 1, "f@g.us").isEmpty())
        assertEquals("otro grupo con el mismo nombre", 1, llega("Fútbol 5", 1, 3, "otro@g.us").size)
        assertEquals("Ana · Familia", llega("Familia (2 mensajes)", 2, 2).single().titulo)
        assertEquals(1, leer(sbn("com.whatsapp", chat(Triple("Ana", "directo", 9)), 4)).size)
        assertEquals(3, Ajustes(ctx).gruposVistos.size)

        a.bloquearGrupos(a.gruposVistos.associate { it.grupo to false })
        assertEquals(listOf("m5"), llega("Fútbol 5", 5, 1, "f@g.us").map { it.texto })
    }

    private fun grupo(id: String, nombre: String = id) = Grupo("com.whatsapp", id, nombre)

    @Test fun unConjuntoApagaVariosGruposALaVez() {
        val a = Ajustes(ctx)
        val (norte, sur, casa) = listOf(grupo("n@g.us", "Norte"), grupo("s@g.us", "Sur"), grupo("c@g.us", "Casa"))
        listOf(norte, sur, casa).forEach { assertFalse(a.registrarGrupo(it)) }
        a.bloquearGrupos(mapOf(sur to true))
        a.guardarConjunto(null, "Installers", setOf(norte.clave, sur.clave))
        val c = a.conjuntos.single()
        assertFalse(a.registrarGrupo(norte))

        a.activarConjunto(c.id, false)
        assertTrue(a.registrarGrupo(norte)); assertFalse(a.registrarGrupo(casa))
        assertTrue("la edición no lo enciende", run {
            a.guardarConjunto(c.id, "Instaladores", c.miembros); a.registrarGrupo(norte)
        })
        a.activarConjunto(c.id, true)
        assertFalse(a.registrarGrupo(norte))
        assertTrue("el bloqueo individual se conserva", a.registrarGrupo(sur))

        a.activarConjunto(c.id, false); a.borrarConjunto(c.id)
        assertFalse(a.registrarGrupo(norte))
        a.guardarConjunto(null, "Otro", emptySet())
        assertNotEquals(c.id, a.conjuntos.single().id)
    }

    @Test fun elGrupoSigueEnSuConjuntoAlConocerseSuIdentificadorYNoSeOlvida() {
        val a = Ajustes(ctx)
        a.registrarGrupo(grupo("Norte"))
        a.guardarConjunto(null, "Installers", setOf(grupo("Norte").clave))
        a.activarConjunto(a.conjuntos.single().id, false)
        assertTrue(a.registrarGrupo(grupo("n@g.us", "Norte")))
        assertTrue(a.registrarGrupo(grupo("n@g.us", "Norte 2")))
        repeat(250) { a.registrarGrupo(grupo("g$it@g.us", "G$it")) }
        assertTrue(a.gruposVistos.any { it.grupo.nombre == "Norte 2" })
        assertTrue(a.registrarGrupo(grupo("n@g.us", "Norte 2")))
    }

    @Test fun telegramApagaUnConjunto() {
        val a = Ajustes(ctx).apply { canal = Canal.TELEGRAM; telegramBot = "1:AB"; telegramChat = "77" }
        a.guardarConjunto(null, "Installers", setOf(grupo("n@g.us").clave))
        val id = a.conjuntos.single().id
        servidor.enqueue(MockResponse().setBody(
            """{"result":[{"update_id":1,"callback_query":{"id":"q","data":"conjunto:$id:0","message":{"message_id":9,"chat":{"id":77,"type":"private"}}}}]}"""))
        repeat(2) { servidor.enqueue(MockResponse().setBody("{}")) }
        Mando(a, envio(a)).atender(0)
        assertTrue(a.registrarGrupo(grupo("n@g.us")))
        repeat(2) { servidor.takeRequest() }
        val menu = servidor.takeRequest().body.readUtf8()
        assertTrue(menu, menu.contains("❌ 👥 Installers") && menu.contains("conjunto:$id:1"))
    }

    @Test fun nombreYMencionComoEnMiniOs() {
        assertTrue(Remitente.menciona("hola @\u2068Fabián V.\u2069 mira", "Fabian V."))
        assertFalse(Remitente.menciona("hola Fabian V.", "Fabian V."))
        assertFalse(Remitente.menciona("@", ""))
        assertEquals("Ana (Obra)", Remitente.nombre("Obra (3 messages)", "Obra (3 messages)", "~ Ana"))
        assertEquals("Ana (Obra)", Remitente.nombre("Obra: Ana", "Mention", "Mention"))
        assertEquals("Ana", Remitente.nombre("Ana", null, "Ana"))
    }

    @Test fun detectaLaMencionAunqueSeOculteElTexto() {
        val n = chat(Triple("Ana", "secreto @Fabian V.", 1), grupo = "Obra")
        val a = lector.leer(sbn("com.whatsapp", n), Tipo.WHATSAPP, "WhatsApp", false, "Fabian V.") { true }.single()
        assertTrue(a.meMenciona); assertEquals("Ana (Obra)", a.remitente)
        assertFalse(a.toString().contains("secreto"))
    }

    @Test fun pendientesRespetanLosFiltros() {
        val a = Ajustes(ctx)
        val g = grupo("Obra"); a.registrarGrupo(g)
        val activas = listOf(
            sbn("com.whatsapp", chat(Triple("Ana", "ojo @Fabian V.", 1), grupo = "Obra"), 1),
            sbn("com.whatsapp", chat(Triple("Ana", "sin mención", 1)), 2),
            sbn("com.microsoft.teams", simple("Jefe", "hola"), 3),
            sbn("com.microsoft.office.outlook", base().setGroup("g").setGroupSummary(true).build(), 4),
        )
        val c = Clasificador(null, null)
        fun contar(mencion: String? = "Fabian V.") =
            lector.pendientes(activas, { c.tipo(it)?.takeIf(a::reenviar) }, a::admiteGrupo, mencion)
        assertEquals(mapOf(Tipo.WHATSAPP to 1, Tipo.TEAMS to 1, Tipo.OUTLOOK to 1), contar())
        assertEquals(2, contar(null)[Tipo.WHATSAPP])
        a.reenviar(Tipo.TEAMS, false)
        a.bloquearGrupos(mapOf(g to true))
        assertEquals(mapOf(Tipo.OUTLOOK to 1), contar())
        assertEquals(setOf(Tipo.WHATSAPP, Tipo.OUTLOOK), contar(null).keys)
    }

    @Test fun laPantallaRecibeSoloLoPermitidoYSeReconecta() {
        val a = Ajustes(ctx).apply { aEsp32 = true; esp32Direccion = "00:11:22:33:44:55" }
        val recibido = java.io.ByteArrayOutputStream()
        val abiertas = java.util.concurrent.atomic.AtomicInteger()
        fun texto() = synchronized(recibido) { recibido.toString("US-ASCII") }
        fun esperar(que: () -> Boolean) {
            val fin = System.currentTimeMillis() + 5_000
            while (!que() && System.currentTimeMillis() < fin) Thread.sleep(20)
            assertTrue(texto(), que())
        }
        val salida = object : java.io.OutputStream() {
            override fun write(b: Int) = synchronized(recibido) { recibido.write(b) }
        }
        val m = MiniOs(a, { Pendientes(1, 0, 2) }, { abiertas.incrementAndGet(); Conexion(salida) {} }, latidoMs = 200)
        m.iniciar()
        esperar { MiniOs.estado == Enlace.CONECTADO }
        assertTrue(texto(), texto().startsWith("PING\nHORA|") && texto().contains("MENC|1\nTEAM|0\nOUTL|2\n"))
        fun wa(t: String) = Aviso("WhatsApp", "Ana", t, false, 0, Tipo.WHATSAPP, "Ana|x (Obra)", "@" in t)
        m.enviar(wa("sin mención"))
        m.enviar(wa("¿vienes @Fabian V.? 🎉"))
        m.enviar(Aviso("Teams", "Jefe", "x", false, 0, Tipo.TEAMS))
        m.enviar(Aviso("Teams", "Incoming call", "Jefe", true, 0, Tipo.TEAMS))
        esperar { "NEW|T" in texto() }
        assertTrue(texto(), Regex("WA\\|Ana/x \\(Obra\\)\\|\\d\\d:\\d\\d\\|\\?vienes @Fabian V\\.\\? \\?\n").containsMatchIn(texto()))
        assertEquals(1, Regex("WA\\|").findAll(texto()).count())
        assertEquals(1, Regex("NEW\\|T").findAll(texto()).count())
        a.aEsp32 = false
        esperar { texto().endsWith("MENC|0\nTEAM|0\nOUTL|0\n") && MiniOs.estado == Enlace.APAGADO }
        a.aEsp32 = true
        esperar { abiertas.get() == 2 }
        m.detener()
    }

    @Test fun laLuzMuestraLosTiposPendientes() {
        assertEquals("LED|WCSOTX\n", Luz.linea(Tipo.entries.toSet()))
        val a = Ajustes(ctx).apply { aLuz = true; luzDireccion = "00:11:22:33:44:55" }
        val recibido = StringBuffer()
        val salida = object : java.io.OutputStream() { override fun write(b: Int) { recibido.append(b.toChar()) } }
        var pendientes = setOf(Tipo.TEAMS, Tipo.WHATSAPP)
        val luz = Luz(a, { pendientes }, { Conexion(salida) {} }, latidoMs = 60_000)
        fun esperar(que: () -> Boolean) {
            val fin = System.currentTimeMillis() + 5_000
            while (!que() && System.currentTimeMillis() < fin) Thread.sleep(20)
            assertTrue(recibido.toString(), que())
        }
        luz.iniciar()
        esperar { Luz.estado == Enlace.CONECTADO && recibido.toString() == "\nLED|WT\n" }
        luz.enviar(Aviso("WhatsApp", "Ana", "x", false, 0, Tipo.WHATSAPP))
        luz.enviar(Aviso("Calls", "Incoming call", "Ana", true, 0))
        pendientes = emptySet()
        luz.refrescar()
        esperar { recibido.toString() == "\nLED|WT\nNEW|W\nRING\nLED|\n" }
        luz.detener()
    }

    @Test fun telegramEligeDestinos() {
        val a = Ajustes(ctx).apply { canal = Canal.TELEGRAM; telegramBot = "1:AB"; telegramChat = "77"; esp32Direccion = "x"; aEsp32 = true; luzDireccion = "y" }
        fun pulsa(n: Int, orden: String) =
            """{"update_id":$n,"callback_query":{"id":"q","data":"$orden","message":{"message_id":9,"chat":{"id":77,"type":"private"}}}}"""
        servidor.enqueue(MockResponse().setBody("""{"result":[${pulsa(1, "iphone:0")},${pulsa(2, "esp32:0")},${pulsa(3, "luz:1")}]}"""))
        repeat(6) { servidor.enqueue(MockResponse().setBody("{}")) }
        Mando(a, envio(a)).atender(0)
        assertFalse(a.aIphone); assertFalse(a.aEsp32); assertTrue(a.aLuz)
    }

    @Test fun sinContenidoOcultaElTexto() {
        val a = leer(sbn("o", simple("Jefe", "secreto")), Tipo.OUTLOOK, contenido = false).single()
        assertEquals("Jefe", a.titulo)
        assertFalse(a.toString().contains("secreto"))
    }

    @Test fun descartaRuidoYRepetidas() {
        assertTrue(leer(sbn("w", base().setContentTitle("x").setOngoing(true).build())).isEmpty())
        assertTrue(leer(sbn("w", base().setContentTitle("x").setGroup("g").setGroupSummary(true).build())).isEmpty())
        assertEquals(1, leer(sbn("w", simple("a", "b"))).size)
        assertEquals(0, leer(sbn("w", simple("a", "b"))).size)
        assertEquals(1, leer(sbn("w", simple("a", "c"))).size)
    }

    @Test fun llamadaEntranteUnaVezYNoLasSalientes() {
        val pi = PendingIntent.getActivity(ctx, 0, Intent(), PendingIntent.FLAG_IMMUTABLE)
        fun llamada(entra: Boolean) = base().setCategory(Notification.CATEGORY_CALL).setOngoing(true)
            .setContentTitle("Mamá").apply { if (entra) setFullScreenIntent(pi, true) }.build()
        assertTrue(leer(sbn("t", llamada(false)), Tipo.LLAMADAS).isEmpty())
        val a = leer(sbn("t", llamada(true)), Tipo.LLAMADAS).single()
        assertTrue(a.urgente); assertEquals("Mamá", a.texto)
        assertTrue(leer(sbn("t", llamada(true)), Tipo.LLAMADAS).isEmpty())
        ahora += 61_000
        assertEquals(1, leer(sbn("t", llamada(true)), Tipo.LLAMADAS).size)
    }

    private fun aviso() = Aviso("WhatsApp", "Ana", "¿vienes? ñ 🎉", true, System.currentTimeMillis())
    private fun url() = servidor.url("/").toString().trimEnd('/')
    private fun envio(a: Ajustes) = Envio(ctx, a, url(), url())

    @Test fun ntfy() {
        servidor.enqueue(MockResponse())
        val a = Ajustes(ctx).apply { canal = Canal.NTFY; ntfyServidor = url(); ntfyToken = "tk" }
        envio(a).enviar(aviso())
        val r = servidor.takeRequest(); val j = JSONObject(r.body.readUtf8())
        assertEquals("/", r.path); assertEquals("Bearer tk", r.getHeader("Authorization"))
        assertEquals(a.ntfyTema, j["topic"]); assertEquals("WhatsApp: Ana", j["title"])
        assertEquals("¿vienes? ñ 🎉", j["message"]); assertEquals(5, j["priority"])
    }

    @Test fun telegramDetectaChatYEnvia() {
        servidor.enqueue(MockResponse().setBody("""{"ok":true,"result":[{"message":{"chat":{"id":77,"type":"private"}}}]}"""))
        servidor.enqueue(MockResponse().setBody("{}"))
        val a = Ajustes(ctx).apply { canal = Canal.TELEGRAM; telegramBot = "1:AB" }
        a.telegramChat = envio(a).detectarChat()
        envio(a).enviar(aviso())
        servidor.takeRequest(); val r = servidor.takeRequest()
        assertEquals("/bot1:AB/sendMessage", r.path)
        val j = JSONObject(r.body.readUtf8())
        assertEquals("77", j["chat_id"])
        assertEquals("🟢 WhatsApp: Ana\n¿vienes? ñ 🎉", j["text"])
        listOf("Calls" to "📞", "Text messages" to "💬", "Outlook" to "📧", "Teams" to "🟣", "Slack" to "🔔").forEach { (app, icono) ->
            servidor.enqueue(MockResponse().setBody("{}"))
            envio(a).enviar(aviso().copy(app = app))
            assertTrue(JSONObject(servidor.takeRequest().body.readUtf8()).getString("text").startsWith("$icono $app: "))
        }
    }

    @Test fun losBotonesDeTelegramCambianLosAjustesSoloDesdeMiChat() {
        val a = Ajustes(ctx).apply { canal = Canal.TELEGRAM; telegramBot = "1:AB"; telegramChat = "77" }
        fun pulsa(n: Int, chat: Int, orden: String) =
            """{"update_id":$n,"callback_query":{"id":"q","data":"$orden","message":{"message_id":9,"chat":{"id":$chat,"type":"private"}}}}"""
        servidor.enqueue(MockResponse().setBody(
            """{"result":[${pulsa(4, 66, "tipo:OUTLOOK:0")},${pulsa(5, 77, "tipo:WHATSAPP:0")}]}"""))
        servidor.enqueue(MockResponse().setBody("{}"))
        servidor.enqueue(MockResponse().setBody("{}"))
        val m = Mando(a, envio(a))
        m.atender(0)
        assertTrue(a.reenviar(Tipo.OUTLOOK)); assertFalse(a.reenviar(Tipo.WHATSAPP))
        servidor.takeRequest(); servidor.takeRequest()
        val menu = servidor.takeRequest()
        assertEquals("/bot1:AB/editMessageText", menu.path)
        assertTrue(menu.body.readUtf8().contains("❌ 🟢 WhatsApp"))

        servidor.enqueue(MockResponse().setBody("""{"result":[{"update_id":6,"message":{"chat":{"id":77,"type":"private"}}}]}"""))
        servidor.enqueue(MockResponse().setBody("{}"))
        m.atender(0)
        assertEquals(6, JSONObject(servidor.takeRequest().body.readUtf8())["offset"])
        assertEquals("/bot1:AB/sendMessage", servidor.takeRequest().path)
    }

    @Test fun pushover() {
        servidor.enqueue(MockResponse())
        val a = Ajustes(ctx).apply { canal = Canal.PUSHOVER; pushoverApp = "a"; pushoverUsuario = "u" }
        envio(a).enviar(aviso())
        val r = servidor.takeRequest()
        assertEquals("/1/messages.json", r.path); assertEquals(1, JSONObject(r.body.readUtf8())["priority"])
    }

    @Test fun distingueErroresReintentables() {
        val a = Ajustes(ctx).apply { canal = Canal.NTFY; ntfyServidor = url() }
        servidor.enqueue(MockResponse().setResponseCode(429))
        assertThrows(IOException::class.java) { envio(a).enviar(aviso()) }
        servidor.enqueue(MockResponse().setResponseCode(403))
        assertThrows(ErrorDefinitivo::class.java) { envio(a).enviar(aviso()) }
    }

    @Test fun siFallaLaRedReintentaYLlega() {
        WorkManagerTestInitHelper.initializeTestWorkManager(ctx)
        val a = Ajustes(ctx).apply { canal = Canal.NTFY; ntfyServidor = url() }
        servidor.enqueue(MockResponse().setResponseCode(503))
        servidor.enqueue(MockResponse())
        Reenvio.enviar(ctx, aviso(), envio(a))
        val wm = WorkManager.getInstance(ctx)
        val q = androidx.work.WorkQuery.fromStates(WorkInfo.State.entries)
        val id = wm.getWorkInfos(q).get().single().id
        WorkManagerTestInitHelper.getTestDriver(ctx)!!.setAllConstraintsMet(id)
        servidor.takeRequest()
        assertNotNull(servidor.takeRequest(10, java.util.concurrent.TimeUnit.SECONDS))
        assertTrue(a.historial.last().contains("waiting"))
    }

    @Test fun laPantallaAbre() {
        Robolectric.buildActivity(MainActivity::class.java).setup().get()
    }
}
