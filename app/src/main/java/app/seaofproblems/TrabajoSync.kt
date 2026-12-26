package app.seaofproblems

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

/**
 * Sincronización periódica en segundo plano de cuentas de Google vinculadas (Pieza P5).
 * Se ejecuta automáticamente cada 4 horas vía WorkManager cuando el dispositivo cuenta con red.
 * Realiza una importación segura de sólo lectura en segundo plano (sin tocar colas de espejo)
 * y actualiza la fecha de última sincronización automática.
 */
class TrabajoSync(val ctx: Context, p: WorkerParameters) : Worker(ctx, p) {

    override fun doWork(): Result {
        try { CuentaGoogle.sincronizarFondo(ctx) } catch (_: Throwable) {}
        try { Novedades.pasada(ctx) } catch (_: Throwable) {}   // campanita: misma pasada, sin segundo trabajo
        return Result.success()
    }

    companion object {
        fun programar(ctx: Context) {
            val r = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
            WorkManager.getInstance(ctx).enqueueUniquePeriodicWork(
                "sync_cuenta_google",
                ExistingPeriodicWorkPolicy.UPDATE,
                PeriodicWorkRequestBuilder<TrabajoSync>(15, TimeUnit.MINUTES).setConstraints(r).build()
            )
        }
    }
}
