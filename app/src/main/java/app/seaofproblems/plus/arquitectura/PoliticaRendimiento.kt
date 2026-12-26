package app.seaofproblems.plus.arquitectura

import android.app.ActivityManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.PowerManager
import androidx.core.content.ContextCompat
import app.seaofproblems.CelRendimiento
import app.seaofproblems.Tv

/**
 * Niveles explícitos de rendimiento de SOP Open (propios, sin copiar código externo).
 * Se elige siempre la ruta conservadora al arrancar ([NivelRendimiento.EQUILIBRADO])
 * para evitar un primer cuadro pesado antes de conocer el hardware y el estado térmico.
 */
enum class NivelRendimiento(val etiquetaVisible: String) {
    FLUIDO("Fluido"),
    EQUILIBRADO("Equilibrado"),
    AHORRO("Ahorro"),
    TV("TV")
}

/** Instantánea pura de capacidades y estado del aparato (apto para pruebas JVM). */
data class EstadoEquipo(
    val sdkInt: Int,
    val esTv: Boolean,
    val esLowRamOem: Boolean,
    val ramTotalMb: Long,
    val heapMaxMb: Long,
    val ahorroEnergia: Boolean,
    val nivelTermico: Int,
    val modoRendimientoUsuario: Boolean
)

/** Presupuesto visual, de memoria, hilos y red derivado del nivel vigente. */
data class PresupuestoVisual(
    val nivel: NivelRendimiento,
    val cristalEnVivo: Boolean,
    val escalaCapturaCristal: Float,
    val congelacionCristalMs: Long,
    val sombrasDifuminadas: Boolean,
    val animacionesCompositor: Boolean,
    val usarRgb565: Boolean,
    val ladoMaxImagenPx: Int,
    val hilosImagen: Int,
    val maxPeticionesImagen: Int,
    val maxPeticionesPorHost: Int,
    val techoVideoLadoCorto: Int,
    val topeCacheImagenesBytes: Int,
    val topeAncladasBytes: Long,
    val topeBackdropBytes: Int,
    val permitirPrevias: Boolean
)

/** Reglas puras de decisión para [MonitorRendimiento] (100 % probables en JVM). */
object PoliticaRendimiento {
    /** Constantes idénticas a Media3 `C.WAKE_MODE_LOCAL` (1) y `C.WAKE_MODE_NETWORK` (2). */
    const val WAKE_MODE_LOCAL = 1
    const val WAKE_MODE_NETWORK = 2

    /** Umbrales de memoria en MiB. */
    const val RAM_FLUIDO_MIN_MB = 3_500L
    const val HEAP_FLUIDO_MIN_MB = 192L

    /** Umbrales equivalentes a `PowerManager.THERMAL_STATUS_MODERATE` (2) y `SEVERE` (3). */
    const val TERMICO_MODERADO = 2
    const val TERMICO_SEVERO = 3

    /** Niveles `ComponentCallbacks2.TRIM_MEMORY_*` para recorte gradual de caché. */
    const val TRIM_RUNNING_MODERATE = 5
    const val TRIM_RUNNING_LOW = 10
    const val TRIM_RUNNING_CRITICAL = 15
    const val TRIM_UI_HIDDEN = 20
    const val TRIM_BACKGROUND = 40
    const val TRIM_MODERATE = 60
    const val TRIM_COMPLETE = 80

    private const val MIN_IMG_CACHE = 8L * 1024 * 1024
    private const val MAX_IMG_CACHE_FLUIDO = 48L * 1024 * 1024
    private const val MAX_IMG_CACHE_EQUILIBRADO = 28L * 1024 * 1024
    private const val MAX_IMG_CACHE_AHORRO = 16L * 1024 * 1024

    fun calcularNivel(estado: EstadoEquipo): NivelRendimiento = when {
        estado.esTv -> NivelRendimiento.TV
        estado.esLowRamOem ||
            estado.ahorroEnergia ||
            estado.modoRendimientoUsuario ||
            estado.nivelTermico >= TERMICO_SEVERO -> NivelRendimiento.AHORRO
        estado.sdkInt < 31 ||
            estado.ramTotalMb in 1 until RAM_FLUIDO_MIN_MB ||
            estado.heapMaxMb in 1 until HEAP_FLUIDO_MIN_MB ||
            estado.nivelTermico >= TERMICO_MODERADO -> NivelRendimiento.EQUILIBRADO
        else -> NivelRendimiento.FLUIDO
    }

    fun presupuestoPara(nivel: NivelRendimiento, heapMaxBytes: Long): PresupuestoVisual {
        val heapSeguro = heapMaxBytes.coerceAtLeast(MIN_IMG_CACHE * 8)
        return when (nivel) {
            NivelRendimiento.FLUIDO -> PresupuestoVisual(
                nivel = nivel,
                cristalEnVivo = true,
                escalaCapturaCristal = 0.25f,
                congelacionCristalMs = 450L,
                sombrasDifuminadas = false, // placas con borde real y sombra cacheada, sin BlurMaskFilter por cuadro
                animacionesCompositor = true,
                usarRgb565 = false,
                ladoMaxImagenPx = 1080,
                hilosImagen = 4,
                maxPeticionesImagen = 8,
                maxPeticionesPorHost = 4,
                techoVideoLadoCorto = 1080,
                topeCacheImagenesBytes = (heapSeguro / 8).coerceIn(MIN_IMG_CACHE, MAX_IMG_CACHE_FLUIDO).toInt(),
                topeAncladasBytes = 16L * 1024 * 1024,
                topeBackdropBytes = 8 * 1024 * 1024,
                permitirPrevias = true
            )
            NivelRendimiento.EQUILIBRADO -> PresupuestoVisual(
                nivel = nivel,
                cristalEnVivo = false,
                escalaCapturaCristal = 0.25f,
                congelacionCristalMs = 450L,
                sombrasDifuminadas = false,
                animacionesCompositor = true,
                usarRgb565 = true,
                ladoMaxImagenPx = 720,
                hilosImagen = 3,
                maxPeticionesImagen = 6,
                maxPeticionesPorHost = 3,
                techoVideoLadoCorto = 1080,
                topeCacheImagenesBytes = (heapSeguro / 10).coerceIn(MIN_IMG_CACHE, MAX_IMG_CACHE_EQUILIBRADO).toInt(),
                topeAncladasBytes = 10L * 1024 * 1024,
                topeBackdropBytes = 4 * 1024 * 1024,
                permitirPrevias = false
            )
            NivelRendimiento.AHORRO -> PresupuestoVisual(
                nivel = nivel,
                cristalEnVivo = false,
                escalaCapturaCristal = 0.25f,
                congelacionCristalMs = 600L,
                sombrasDifuminadas = false,
                animacionesCompositor = false,
                usarRgb565 = true,
                ladoMaxImagenPx = 640,
                hilosImagen = 2,
                maxPeticionesImagen = 4,
                maxPeticionesPorHost = 2,
                techoVideoLadoCorto = 720,
                topeCacheImagenesBytes = (heapSeguro / 14).coerceIn(MIN_IMG_CACHE, MAX_IMG_CACHE_AHORRO).toInt(),
                topeAncladasBytes = 6L * 1024 * 1024,
                topeBackdropBytes = 2 * 1024 * 1024,
                permitirPrevias = false
            )
            NivelRendimiento.TV -> PresupuestoVisual(
                nivel = nivel,
                cristalEnVivo = false,
                escalaCapturaCristal = 0.25f,
                congelacionCristalMs = 600L,
                sombrasDifuminadas = false,
                animacionesCompositor = true,
                usarRgb565 = true,
                ladoMaxImagenPx = 640,
                hilosImagen = 2,
                maxPeticionesImagen = 4,
                maxPeticionesPorHost = 2,
                techoVideoLadoCorto = 1080,
                topeCacheImagenesBytes = (heapSeguro / 12).coerceIn(MIN_IMG_CACHE, MAX_IMG_CACHE_AHORRO).toInt(),
                topeAncladasBytes = 6L * 1024 * 1024,
                topeBackdropBytes = 2 * 1024 * 1024,
                permitirPrevias = false
            )
        }
    }

    /**
     * Asigna `WAKE_MODE_LOCAL` a archivos del aparato o almacén sin conexión para ahorrar radio Wi-Fi,
     * reservando `WAKE_MODE_NETWORK` únicamente a flujos remotos.
     */
    fun wakeModePara(uri: String?): Int {
        val limpia = uri?.trim()?.lowercase().orEmpty()
        if (limpia.isEmpty()) return WAKE_MODE_LOCAL
        return when {
            limpia.startsWith("http://") || limpia.startsWith("https://") -> WAKE_MODE_NETWORK
            limpia.startsWith("file://") ||
                limpia.startsWith("content://") ||
                limpia.startsWith("android.resource://") ||
                limpia.startsWith("sinconexion://") -> WAKE_MODE_LOCAL
            else -> WAKE_MODE_LOCAL
        }
    }

    /** Porcentaje de la caché de imágenes en RAM que se conserva ante presión de memoria. */
    fun porcentajeRetencionTrim(trimLevel: Int): Int = when {
        trimLevel >= TRIM_COMPLETE -> 0
        trimLevel >= TRIM_MODERATE -> 10
        trimLevel >= TRIM_BACKGROUND -> 25
        trimLevel >= TRIM_UI_HIDDEN -> 50
        trimLevel >= TRIM_RUNNING_CRITICAL -> 25
        trimLevel >= TRIM_RUNNING_LOW -> 50
        trimLevel >= TRIM_RUNNING_MODERATE -> 75
        else -> 100
    }

    fun descripcionCorta(p: PresupuestoVisual): String = when (p.nivel) {
        NivelRendimiento.FLUIDO -> "Fluido · placas claras sólidas · imágenes hasta ${p.ladoMaxImagenPx} px"
        NivelRendimiento.EQUILIBRADO -> "Equilibrado · placas claras sin blur · imágenes hasta ${p.ladoMaxImagenPx} px"
        NivelRendimiento.AHORRO -> "Ahorro · sin blur ni sombras · imágenes hasta ${p.ladoMaxImagenPx} px"
        NivelRendimiento.TV -> "TV · sin blur · imágenes hasta ${p.ladoMaxImagenPx} px"
    }
}

/**
 * Monitor reactivo del estado del equipo en Android (ahorro de energía y estado térmico API 29+).
 * Solo se instancia en SOP Open y debe liberarse con [detener] en `onDestroy`.
 */
class MonitorRendimiento(context: Context) {
    private val appCtx = context.applicationContext
    private val powerManager = appCtx.getSystemService(Context.POWER_SERVICE) as? PowerManager
    private val activityManager = appCtx.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager

    @Volatile
    var estadoActual: EstadoEquipo = leerEstado(nivelTermicoActual = 0)
        private set

    @Volatile
    var presupuestoActual: PresupuestoVisual = PoliticaRendimiento.presupuestoPara(
        NivelRendimiento.EQUILIBRADO,
        Runtime.getRuntime().maxMemory()
    )
        private set

    private var listenerCambio: ((PresupuestoVisual) -> Unit)? = null
    private var receptorAhorro: BroadcastReceiver? = null
    private var listenerTermico: Any? = null
    private var iniciado = false

    fun iniciar(alCambiar: (PresupuestoVisual) -> Unit) {
        listenerCambio = alCambiar
        val termicoInicial = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try { powerManager?.currentThermalStatus ?: 0 } catch (_: Throwable) { 0 }
        } else 0
        recalcular(termicoInicial, notificar = true)
        if (iniciado) return
        iniciado = true

        val rx = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                val termico = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    try { powerManager?.currentThermalStatus ?: 0 } catch (_: Throwable) { 0 }
                } else 0
                recalcular(termico, notificar = true)
            }
        }
        receptorAhorro = rx
        try {
            ContextCompat.registerReceiver(
                appCtx,
                rx,
                IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED),
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
        } catch (_: Throwable) {
            receptorAhorro = null
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && powerManager != null) {
            try {
                val tl = PowerManager.OnThermalStatusChangedListener { status ->
                    recalcular(status, notificar = true)
                }
                listenerTermico = tl
                powerManager.addThermalStatusListener(appCtx.mainExecutor, tl)
            } catch (_: Throwable) {
                listenerTermico = null
            }
        }
    }

    fun refrescar() {
        val termico = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try { powerManager?.currentThermalStatus ?: 0 } catch (_: Throwable) { 0 }
        } else 0
        recalcular(termico, notificar = true)
    }

    fun detener() {
        listenerCambio = null
        if (!iniciado) return
        iniciado = false
        receptorAhorro?.let { rx ->
            try { appCtx.unregisterReceiver(rx) } catch (_: Throwable) {}
        }
        receptorAhorro = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && powerManager != null) {
            (listenerTermico as? PowerManager.OnThermalStatusChangedListener)?.let { tl ->
                try { powerManager.removeThermalStatusListener(tl) } catch (_: Throwable) {}
            }
        }
        listenerTermico = null
    }

    private fun leerEstado(nivelTermicoActual: Int): EstadoEquipo {
        val memInfo = ActivityManager.MemoryInfo()
        val ramMb = try {
            activityManager?.getMemoryInfo(memInfo)
            memInfo.totalMem / (1024L * 1024L)
        } catch (_: Throwable) { 0L }
        val heapMb = Runtime.getRuntime().maxMemory() / (1024L * 1024L)
        val lowRam = try { activityManager?.isLowRamDevice == true } catch (_: Throwable) { false }
        val ahorro = try { powerManager?.isPowerSaveMode == true } catch (_: Throwable) { false }
        return EstadoEquipo(
            sdkInt = Build.VERSION.SDK_INT,
            esTv = Tv.esTv(appCtx),
            esLowRamOem = lowRam,
            ramTotalMb = ramMb,
            heapMaxMb = heapMb,
            ahorroEnergia = ahorro,
            nivelTermico = nivelTermicoActual,
            modoRendimientoUsuario = CelRendimiento.activo(appCtx)
        )
    }

    private fun recalcular(nivelTermico: Int, notificar: Boolean) {
        val previo = presupuestoActual.nivel
        val est = leerEstado(nivelTermico)
        estadoActual = est
        val nuevoNivel = PoliticaRendimiento.calcularNivel(est)
        val nuevoPres = PoliticaRendimiento.presupuestoPara(nuevoNivel, Runtime.getRuntime().maxMemory())
        presupuestoActual = nuevoPres
        if (notificar && nuevoNivel != previo) {
            listenerCambio?.invoke(nuevoPres)
        }
    }
}
