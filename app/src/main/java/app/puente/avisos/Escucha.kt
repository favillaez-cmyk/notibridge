package app.puente.avisos

import android.content.ComponentName
import android.content.pm.LauncherApps
import android.provider.Telephony
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.telecom.TelecomManager
import java.util.concurrent.Executors
import kotlin.concurrent.thread

/** Android mantiene vivo este servicio mientras la app tenga acceso a las notificaciones. */
class Escucha : NotificationListenerService() {
    private val hilo = Executors.newFixedThreadPool(2)
    private val lector = Lector()
    private lateinit var ajustes: Ajustes
    @Volatile private var viva = true
    private var mando: Thread? = null
    private var enlaces = emptyList<Enlace>()

    override fun onCreate() {
        super.onCreate()
        ajustes = Ajustes(this)
        mando = thread(name = "mando") { atenderTelegram() }
        val abrir = { direccion: String -> Enlace.porBluetooth(this, direccion) }
        val pantalla = MiniOs(ajustes, {
            val n = contarPendientes(ajustes.nombreMencion.takeIf { ajustes.soloMenciones })
            Pendientes(n[Tipo.WHATSAPP] ?: 0, n[Tipo.TEAMS] ?: 0, n[Tipo.OUTLOOK] ?: 0)
        }, abrir)
        val luz = Luz(ajustes, { contarPendientes(null).keys }, abrir)
        enlaces = listOf(pantalla, luz)
        enlaces.forEach(Enlace::iniciar)
    }

    override fun onDestroy() {
        viva = false
        enlaces.forEach(Enlace::detener)
        mando?.interrupt()
        hilo.shutdown()
        super.onDestroy()
    }

    override fun onListenerDisconnected() {
        requestRebind(ComponentName(this, Escucha::class.java))
    }

    /** Aprovecha las notificaciones que ya estaban en pantalla para llenar la lista de grupos. */
    override fun onListenerConnected() {
        val presentes = runCatching { activeNotifications }.getOrNull() ?: return
        presentes.forEach { procesar(it, enviar = false) }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        procesar(sbn, enviar = true)
        enlaces.forEach(Enlace::refrescar)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) = enlaces.forEach(Enlace::refrescar)

    /** Avisos sin leer por tipo, con los mismos filtros que el iPhone. [mencion]: solo WhatsApp que lo mencionen. */
    private fun contarPendientes(mencion: String?): Map<Tipo, Int> {
        if (!ajustes.activo) return emptyMap()
        val activas = runCatching { activeNotifications }.getOrNull() ?: return emptyMap()
        val clasificador = clasificador()
        val otras = ajustes.otras
        return lector.pendientes(
            activas.toList(),
            { (clasificador.tipo(it) ?: if (it in otras) Tipo.OTRA else null)?.takeIf(ajustes::reenviar) },
            ajustes::admiteGrupo, mencion,
        )
    }

    private fun procesar(sbn: StatusBarNotification, enviar: Boolean) {
        if (sbn.packageName == packageName || !ajustes.activo) return
        val tipo = clasificador().tipo(sbn.packageName)
            ?: if (sbn.packageName in ajustes.otras) Tipo.OTRA else return
        if (!ajustes.reenviar(tipo)) return
        val nombre = if (tipo == Tipo.OTRA) nombreDe(sbn) else tipo.etiqueta
        lector.leer(sbn, tipo, nombre, ajustes.contenido(tipo), ajustes.nombreMencion) { !ajustes.registrarGrupo(it) && ajustes.grupos }
            .filter { enviar }
            .forEach { aviso ->
                enlaces.forEach { it.enviar(aviso) }
                if (ajustes.aIphone) hilo.execute { Reenvio.enviar(applicationContext, aviso) }
            }
    }

    private fun atenderTelegram() {
        val mando = Mando(ajustes, Envio(this, ajustes))
        var pausa = 5_000L
        while (viva) {
            try {
                if (ajustes.canal == Canal.TELEGRAM && ajustes.telegramBot.isNotEmpty() && ajustes.telegramChat.isNotEmpty()) {
                    mando.atender(50)
                    pausa = 5_000
                } else Thread.sleep(5_000)
            } catch (e: InterruptedException) {
                return
            } catch (e: Exception) {
                // Sin red o token erróneo: esperar cada vez más, hasta cinco minutos.
                try { Thread.sleep(pausa) } catch (e: InterruptedException) { return }
                pausa = minOf(pausa * 2, 300_000)
            }
        }
    }

    private fun clasificador() = Clasificador(
        Telephony.Sms.getDefaultSmsPackage(this),
        getSystemService(TelecomManager::class.java)?.defaultDialerPackage,
    )

    private fun nombreDe(sbn: StatusBarNotification): String =
        getSystemService(LauncherApps::class.java)
            .runCatching { getActivityList(sbn.packageName, sbn.user).first().label.toString() }
            .getOrDefault(sbn.packageName)
}
