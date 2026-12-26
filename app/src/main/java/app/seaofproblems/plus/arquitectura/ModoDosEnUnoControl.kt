package app.seaofproblems.plus.arquitectura

import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi

/** Modo de presentación del reproductor unificado 2 en 1 (un solo motor Fish/Media3). */
enum class ModoVistaDosEnUno {
    SOLO_MUSICA,
    VIDEO
}

/** Preferencia fijada manualmente por la persona para un ítem concreto. */
enum class PreferenciaManualModo {
    AUTO,
    FORZAR_MUSICA,
    FORZAR_VIDEO
}

/** Resultado puro de planificar una transición entre Video y Solo Música sin perder posición ni cola. */
data class PlanCambioModo(
    val modoFinal: ModoVistaDosEnUno,
    val desactivarPistaVideo: Boolean,
    val conservarPosicionMs: Long,
    val avisoUsuario: String?,
    val origenId: String
)

/**
 * Memoria LRU acotada de decisiones manuales («Ver video» / «Solo música») por identificador,
 * para que el comportamiento automático nunca contradiga al usuario.
 */
class PreferenciasManualesLru(private val maxEntradas: Int = 500) {
    private val mapa = object : LinkedHashMap<String, PreferenciaManualModo>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, PreferenciaManualModo>?): Boolean =
            size > maxEntradas
    }

    @Synchronized
    fun fijar(itemId: String, pref: PreferenciaManualModo) {
        if (itemId.isBlank()) return
        if (pref == PreferenciaManualModo.AUTO) mapa.remove(itemId)
        else mapa[itemId] = pref
    }

    @Synchronized
    fun obtener(itemId: String): PreferenciaManualModo = mapa[itemId] ?: PreferenciaManualModo.AUTO

    @Synchronized
    fun tamano(): Int = mapa.size

    @Synchronized
    fun limpiar() {
        mapa.clear()
    }
}

/**
 * Control de gracia antes de soltar una superficie de video:
 * al cambiar a Solo Música, minimizar o apagar pantalla, espera [graciaMs] y marca liberación
 * para no gastar batería ni mantener decodificadores hardware retenidos en segundo plano.
 */
class TemporizadorGraciaSuperficie(private val graciaMs: Long = 4_000L) {
    private var desconectadaEnMs: Long? = null

    fun alConectar() {
        desconectadaEnMs = null
    }

    fun alDesconectar(ahoraMs: Long) {
        if (desconectadaEnMs == null) desconectadaEnMs = ahoraMs
    }

    fun debeLiberarVideo(ahoraMs: Long): Boolean {
        val t = desconectadaEnMs ?: return false
        return (ahoraMs - t) >= graciaMs
    }
}

/**
 * Contrato puro del modo **SOP 2 en 1 (Video / Solo Música)**:
 *  - Fish / `ReproductorService` es la única fuente de verdad (posición, cola, historial único).
 *  - No usa `runBlocking` en `DataSource.open()`; cualquier resolución de versión alternativa
 *    está acotada a [PLAZO_RESOLUCION_MS] (2,5 s) y degrada con gracia al flujo ya cargado.
 *  - Rechaza portadas estáticas disfrazadas de video (`aspect < 1.2f`).
 */
object ModoDosEnUnoControl {
    const val PLAZO_RESOLUCION_MS = 2_500L
    const val ASPECTO_MINIMO_VIDEO = 1.2f
    const val TECHO_DATOS_MOVILES_P = 480

    fun esFalsoVideoPorAspecto(ancho: Int, alto: Int): Boolean {
        if (ancho <= 0 || alto <= 0) return false
        return (ancho.toFloat() / alto.toFloat()) < ASPECTO_MINIMO_VIDEO
    }

    fun techoAlturaRed(redMedida: Boolean, nivel: NivelRendimiento): Int = when {
        redMedida -> TECHO_DATOS_MOVILES_P
        nivel == NivelRendimiento.AHORRO -> 720
        else -> 1080
    }

    fun planificarCambio(
        itemId: String,
        objetivo: ModoVistaDosEnUno,
        posicionActualMs: Long,
        tienePistaVideo: Boolean,
        esSoloLocal: Boolean,
        anchoVideo: Int = 0,
        altoVideo: Int = 0
    ): PlanCambioModo {
        val posSegura = posicionActualMs.coerceAtLeast(0L)
        if (objetivo == ModoVistaDosEnUno.SOLO_MUSICA) {
            return PlanCambioModo(
                modoFinal = ModoVistaDosEnUno.SOLO_MUSICA,
                desactivarPistaVideo = true,
                conservarPosicionMs = posSegura,
                avisoUsuario = null,
                origenId = itemId
            )
        }
        if (esSoloLocal || !tienePistaVideo) {
            return PlanCambioModo(
                modoFinal = ModoVistaDosEnUno.SOLO_MUSICA,
                desactivarPistaVideo = true,
                conservarPosicionMs = posSegura,
                avisoUsuario = "Esta pista no trae video. Sigue sonando en Solo Música.",
                origenId = itemId
            )
        }
        if (esFalsoVideoPorAspecto(anchoVideo, altoVideo)) {
            return PlanCambioModo(
                modoFinal = ModoVistaDosEnUno.SOLO_MUSICA,
                desactivarPistaVideo = true,
                conservarPosicionMs = posSegura,
                avisoUsuario = "Imagen fija detectada: se mantiene en Solo Música para ahorrar datos.",
                origenId = itemId
            )
        }
        return PlanCambioModo(
            modoFinal = ModoVistaDosEnUno.VIDEO,
            desactivarPistaVideo = false,
            conservarPosicionMs = posSegura,
            avisoUsuario = null,
            origenId = itemId
        )
    }

    /** Aplica el cambio Solo Música ↔ Video sobre el MISMO reproductor Media3 sin reiniciar posición ni cola. */
    @UnstableApi
    fun aplicarEnReproductor(player: Player, plan: PlanCambioModo) {
        val params = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, plan.desactivarPistaVideo)
            .build()
        player.trackSelectionParameters = params
    }
}
