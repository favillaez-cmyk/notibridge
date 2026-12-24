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

    override fun onCreate() {
        super.onCreate()
        ajustes = Ajustes(this)
        mando = thread(name = "mando") { atenderTelegram() }
    }

    override fun onDestroy() {
        viva = false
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

    override fun onNotificationPosted(sbn: StatusBarNotification) = procesar(sbn, enviar = true)

    private fun procesar(sbn: StatusBarNotification, enviar: Boolean) {
        if (sbn.packageName == packageName || !ajustes.activo) return
        val tipo = clasificador().tipo(sbn.packageName)
            ?: if (sbn.packageName in ajustes.otras) Tipo.OTRA else return
        if (!ajustes.reenviar(tipo)) return
        val nombre = if (tipo == Tipo.OTRA) nombreDe(sbn) else tipo.etiqueta
        lector.leer(sbn, tipo, nombre, ajustes.contenido(tipo)) { !ajustes.registrarGrupo(it) && ajustes.grupos }
            .filter { enviar }
            .forEach { aviso -> hilo.execute { Reenvio.enviar(applicationContext, aviso) } }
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
