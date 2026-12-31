package app.puente.avisos

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.Data
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import java.io.IOException
import java.util.concurrent.TimeUnit

object Reenvio {
    /** Envía ya mismo; si no hay red, deja el aviso en cola. Llamar fuera del hilo principal. */
    fun enviar(contexto: Context, aviso: Aviso, envio: Envio = Envio(Ajustes(contexto))) {
        val ajustes = Ajustes(contexto)
        try {
            envio.enviar(aviso)
            ajustes.anotar(aviso.app, "sent")
        } catch (e: IOException) {
            ajustes.anotar(aviso.app, "waiting, will retry (${motivo(e)})")
            encolar(contexto, aviso)
        } catch (e: Exception) {
            ajustes.anotar(aviso.app, "error: ${motivo(e)}")
        }
    }

    // Los errores de red del sistema vienen en inglés y pueden incluir la URL con claves.
    fun motivo(e: Exception): String = when {
        e is ErrorDefinitivo -> e.message!!
        e.javaClass == IOException::class.java && e.message?.contains("://") == false -> e.message!!
        e is IOException -> "could not reach the service"
        else -> e.javaClass.simpleName
    }

    private fun encolar(contexto: Context, a: Aviso) {
        val datos = Data.Builder()
            .putString("app", a.app).putString("titulo", a.titulo.take(300)).putString("texto", a.texto.take(2000))
            .putBoolean("urgente", a.urgente).putLong("hora", a.hora).build()
        WorkManager.getInstance(contexto).enqueue(
            OneTimeWorkRequestBuilder<Reintento>()
                .setInputData(datos)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .build()
        )
    }
}

/** WorkManager usa el constructor de dos parámetros; las pruebas pasan su propio [envio]. */
class Reintento @JvmOverloads constructor(
    contexto: Context, parametros: WorkerParameters, private val envio: Envio = Envio(Ajustes(contexto)),
) : Worker(contexto, parametros) {
    override fun doWork(): Result {
        val d = inputData
        val aviso = Aviso(
            d.getString("app").orEmpty(), d.getString("titulo").orEmpty(), d.getString("texto").orEmpty(),
            d.getBoolean("urgente", false), d.getLong("hora", 0),
        )
        val ajustes = Ajustes(applicationContext)
        if (!ajustes.aIphone) return Result.failure() // se apagó el envío mientras esperaba
        if (System.currentTimeMillis() - aviso.hora > TimeUnit.HOURS.toMillis(12)) {
            ajustes.anotar(aviso.app, "dropped after 12 hours without a connection")
            return Result.failure()
        }
        return try {
            envio.enviar(aviso)
            ajustes.anotar(aviso.app, "sent late")
            Result.success()
        } catch (e: IOException) {
            Result.retry()
        } catch (e: Exception) {
            ajustes.anotar(aviso.app, "error: ${Reenvio.motivo(e)}")
            Result.failure()
        }
    }
}
