package app.seaofproblems

import android.content.Context
import android.content.SharedPreferences
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Vigía silencioso de la puerta SABR:
 * - Corre 3 veces por semana (cada 56 h) en segundo plano cuando hay red.
 * - Usa únicamente la cadena anónima propia en el aparato con el vídeo de prueba.
 * - Guarda un registro local (fecha y milisegundos, sin tokens ni datos personales).
 * - Si supera 62 200 ms sin corte, guarda un aviso único para mostrar al abrir SOP.
 */
internal object VigiaSabr {
    const val VIDEO_PRUEBA = "aqz-KE-bpKQ"
    const val UMBRAL_MS = 62_200L
    const val PERIODO_HORAS = 56L
    private const val NOMBRE_TRABAJO = "vigia_puerta_sabr"
    private const val PREFS = "vigia_sabr"
    private const val CLAVE_PENDIENTE = "aviso_pendiente"
    private const val CLAVE_AVISO = "aviso_texto"
    private const val CLAVE_MOSTRADO = "aviso_mostrado"
    private const val CLAVE_REGISTRO = "registro"
    private const val CLAVE_ULTIMO_MS = "ultimo_ms"
    private const val CLAVE_ULTIMA_FECHA = "ultima_fecha"
    private const val MAX_REGISTROS = 20

    internal data class ResultadoCorrida(
        val mediosMs: Long,
        val sinCorte: Boolean,
        val estado: String
    )

    fun programar(ctx: Context) {
        val req = PeriodicWorkRequestBuilder<TrabajoVigiaSabr>(PERIODO_HORAS, TimeUnit.HOURS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        WorkManager.getInstance(ctx).enqueueUniquePeriodicWork(
            NOMBRE_TRABAJO,
            ExistingPeriodicWorkPolicy.KEEP,
            req
        )
    }

    internal fun fechaActual(): String =
        SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())

    internal fun formatearAviso(mediosMs: Long, fecha: String): String {
        val seg = String.format(Locale.US, "%.1f", mediosMs / 1000.0).replace('.', ',')
        return "La puerta SABR se abrió: hoy entregó $mediosMs ms ($seg s) sin corte ($fecha)."
    }

    internal fun evaluarYGuardar(
        prefs: SharedPreferences,
        mediosMs: Long,
        sinCorte: Boolean,
        estado: String,
        fecha: String = fechaActual()
    ): Boolean {
        val linea = "$fecha | ${mediosMs}ms | sinCorte=$sinCorte | $estado"
        val prev = prefs.getString(CLAVE_REGISTRO, "").orEmpty()
        val lineas = (listOf(linea) + prev.lines().filter { it.isNotBlank() }).take(MAX_REGISTROS)
        val ed = prefs.edit()
            .putString(CLAVE_REGISTRO, lineas.joinToString("\n"))
            .putLong(CLAVE_ULTIMO_MS, mediosMs)
            .putString(CLAVE_ULTIMA_FECHA, fecha)

        val abierta = sinCorte && mediosMs > UMBRAL_MS
        val yaMostrado = prefs.getBoolean(CLAVE_MOSTRADO, false)
        if (abierta && !yaMostrado) {
            ed.putBoolean(CLAVE_PENDIENTE, true)
                .putString(CLAVE_AVISO, formatearAviso(mediosMs, fecha))
        }
        ed.apply()
        return abierta
    }

    fun consumirAvisoPendiente(ctx: Context): String? {
        val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!prefs.getBoolean(CLAVE_PENDIENTE, false)) return null
        val texto = prefs.getString(CLAVE_AVISO, null)?.takeIf { it.isNotBlank() } ?: return null
        prefs.edit()
            .putBoolean(CLAVE_PENDIENTE, false)
            .putBoolean(CLAVE_MOSTRADO, true)
            .apply()
        return texto
    }

    fun simularPositivo(ctx: Context, mediosMs: Long = 75_000L) {
        val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs.edit().putBoolean(CLAVE_MOSTRADO, false).apply()
        evaluarYGuardar(prefs, mediosMs, sinCorte = true, estado = "simulacion")
    }

    fun leerRegistro(ctx: Context): String =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(CLAVE_REGISTRO, "").orEmpty()

    internal fun ejecutarCorrida(ctx: Context): ResultadoCorrida {
        PoTokenPropio.inicializar(ctx)
        if (!SinConexion.hayRed(ctx)) {
            return ResultadoCorrida(0L, false, "sin_red")
        }
        val carpeta = File(ctx.cacheDir, "vigia-sabr-tmp").apply { mkdirs() }
        val traza = TrazaSesion()
        val medidos = LongArray(1)
        var sinCorte = false
        val estado = try {
            var prueba: String? = null
            val fuente: FuentePrincipal = FichaDirecta(traza) { video, base ->
                val token = PoTokenPropio.observarSesion(video, traza)
                prueba = token?.playerRequestPoToken ?: token?.streamingDataPoToken
                val visitante = traza.visitante?.takeIf { it.isNotBlank() } ?: throw FichaIncompleta()
                if (token != null) PoTokenPropio.inyectarEnPlayerRequest(base, token)
                else JSONObject(base).apply {
                    getJSONObject("context").getJSONObject("client").put("visitorData", visitante)
                }.toString()
            }
            val f = fuente.ficha(VIDEO_PRUEBA)
            if (!prueba.isNullOrBlank() && !f.directo && f.destinoSabr != null && f.configuracion != null && f.duracion != null) {
                EnsayoSabr.medir(f, requireNotNull(prueba), carpeta, traza, traza.visitante, medidos)
                sinCorte = true
                "ok"
            } else {
                "sin_sabr"
            }
        } catch (e: ProtocoloInvalido) {
            "sabr_${e.fase}"
        } catch (_: Throwable) {
            "error"
        } finally {
            traza.visitante = null
            runCatching { carpeta.deleteRecursively() }
        }
        val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        evaluarYGuardar(prefs, medidos[0], sinCorte, estado)
        return ResultadoCorrida(medidos[0], sinCorte, estado)
    }

    class TrabajoVigiaSabr(appContext: Context, params: WorkerParameters) : Worker(appContext, params) {
        override fun doWork(): Result {
            runCatching { ejecutarCorrida(applicationContext) }
            // Sin reintentos en cadena: si falla o no hay red, salta a la siguiente corrida.
            return Result.success()
        }
    }
}
