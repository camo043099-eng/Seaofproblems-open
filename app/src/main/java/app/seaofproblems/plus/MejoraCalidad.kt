/*
 * Selección de calidad en segundo plano para SOP Open (motor Fish).
 * Copyright © 2026 SOP
 * SPDX-License-Identifier: GPL-3.0-only
 *
 * Concepto estudiado en UMtify (`QualityUpgrade.kt`, GPL-3.0):
 * empieza rápido en Opus/AAC, busca en segundo plano un FLAC/WAV real coincidente,
 * valida cabecera y duración, y reserva la alternativa para una apertura desde cero.
 * Una coincidencia de duración no demuestra alineación de muestras.
 */
package app.seaofproblems.plus

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import app.seaofproblems.ItemLista
import app.seaofproblems.MusicaLocal
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

enum class FaseMejora {
    PENDIENTE,
    BUSCANDO,
    MEJORADA,
    SIN_MEJORA,
    REVERTIDA,
    OMITIDA
}

data class ReporteMejora(
    val mediaId: String,
    val fase: FaseMejora,
    val motivo: String,
    val flujo: FlujoVerificado? = null,
    val originalMime: String = "",
    val marcaMs: Long = System.currentTimeMillis()
)

@UnstableApi
object MejoraCalidad {
    const val EXTRA_MEJORADA = "sop_calidad_mejorada"
    const val EXTRA_FUENTE = "sop_fuente_nombre"
    const val EXTRA_RESUMEN = "sop_flac_resumen"

    private val io = Executors.newSingleThreadExecutor { r ->
        Thread(r, "sop-mejora-calidad").apply { isDaemon = true }
    }
    private val ui by lazy { Handler(Looper.getMainLooper()) }
    private val reportes = ConcurrentHashMap<String, ReporteMejora>()
    private val vetadas = ConcurrentHashMap.newKeySet<String>()
    private val originales = ConcurrentHashMap<String, MediaItem>()
    private val momentoSwap = ConcurrentHashMap<String, Long>()

    @Volatile private var intentoActivoId: String? = null

    /** Consulta pura para saber si un MIME ya es sin pérdida y no requiere mejora. */
    internal fun yaEsSinPerdida(mime: String?): Boolean {
        val m = mime.orEmpty().lowercase()
        return m.contains("flac") || m.contains("wav") || m.contains("raw") || m.contains("alac") || m.contains("pcm")
    }

    /** ¿Vale la pena intentar mejora en esta pista? (pura, testable en JVM) */
    internal fun debeBuscar(
        url: String,
        esMusica: Boolean,
        esLocal: Boolean,
        mimeActual: String?,
        yaIntentada: Boolean,
        enVeto: Boolean,
        sinConexion: Boolean,
        redMedida: Boolean,
        permitirDatos: Boolean
    ): Pair<Boolean, String> = when {
        !esMusica -> false to "No es pista de música"
        esLocal -> false to "Archivo local (ya se reproduce directo)"
        url.startsWith("sinconexion") || url.startsWith("content:") || url.startsWith("file:") ->
            false to "Archivo local o guardado sin conexión"
        sinConexion -> false to "Modo sin conexión activo"
        yaEsSinPerdida(mimeActual) -> false to "Ya reproduce audio sin pérdida"
        enVeto -> false to "Mejora desactivada para esta pista tras fallo previo"
        yaIntentada -> false to "Ya se comprobó mejora para esta pista"
        redMedida && !permitirDatos -> false to "En datos móviles (ahorro activo)"
        else -> true to "OK"
    }

    fun reporteActual(mediaId: String?): ReporteMejora? =
        if (mediaId.isNullOrBlank()) null else reportes[mediaId]

    fun limpiarVetos() {
        vetadas.clear()
        reportes.clear()
        originales.clear()
        momentoSwap.clear()
        intentoActivoId = null
    }

    /** Registra fallo si una pista mejorada rompe dentro de los primeros 6 s tras el cambio. */
    fun siFalloMejoradaRevertir(motor: Player, mediaId: String?): Boolean {
        if (mediaId.isNullOrBlank()) return false
        if (motor.currentMediaItem?.mediaMetadata?.extras?.getBoolean(EXTRA_MEJORADA) != true) return false
        val tSwap = momentoSwap.remove(mediaId) ?: return false
        if (SystemClock.elapsedRealtime() - tSwap > 6_500L) return false
        val orig = originales.remove(mediaId) ?: return false
        vetadas.add(mediaId)
        val prev = reportes[mediaId]
        reportes[mediaId] = ReporteMejora(
            mediaId = mediaId,
            fase = FaseMejora.REVERTIDA,
            motivo = "La alternativa falló. Se recuperó la pista original.",
            originalMime = prev?.originalMime.orEmpty()
        )

        val pos = motor.currentPosition.coerceAtLeast(0L)
        val continuar = motor.playWhenReady
        motor.setMediaItem(orig, pos)
        motor.prepare()
        motor.playWhenReady = continuar
        return true
    }

    fun intentarMejorar(
        ctx: Context,
        item: ItemLista,
        motor: Player,
        mimeActual: String?,
        sinConexion: Boolean,
        alCambiarEstado: ((ReporteMejora) -> Unit)? = null
    ) {
        val id = item.url
        val redMedida = esRedMedida(ctx)
        val (hacer, motivoSkip) = debeBuscar(
            url = id,
            esMusica = item.esMusica,
            esLocal = MusicaLocal.esLocal(id),
            mimeActual = mimeActual,
            yaIntentada = reportes[id]?.let { it.fase == FaseMejora.PENDIENTE || it.fase == FaseMejora.BUSCANDO || it.fase == FaseMejora.MEJORADA || it.fase == FaseMejora.SIN_MEJORA } == true,
            enVeto = id in vetadas,
            sinConexion = sinConexion,
            redMedida = redMedida,
            permitirDatos = FuentesInternas.permitirEnDatos(ctx)
        )
        if (!hacer) {
            if (reportes[id] == null && item.esMusica) {
                val rep = ReporteMejora(id, FaseMejora.OMITIDA, motivoSkip, originalMime = mimeActual.orEmpty())
                reportes[id] = rep
                alCambiarEstado?.invoke(rep)
            }
            return
        }

        if (motor.currentMediaItem?.mediaId != id) return
        intentoActivoId = id
        val repBuscando = ReporteMejora(id, FaseMejora.BUSCANDO, "Buscando FLAC verificado en fuentes internas…", originalMime = mimeActual.orEmpty())
        reportes[id] = repBuscando
        alCambiarEstado?.invoke(repBuscando)


        val appCtx = ctx.applicationContext
        val durSeg = item.duracionSeg.takeIf { it > 0L }
            ?: (motor.duration.takeIf { it > 0L }?.div(1000L) ?: 0L)

        io.execute {
            val (flujo, diagnostico) = FuentesInternas.buscarMejorFlac(
                appCtx,
                item.titulo,
                item.canal.orEmpty(),
                durSeg
            )
            ui.post {
                if (intentoActivoId != id || motor.currentMediaItem?.mediaId != id || reportes[id] !== repBuscando) {
                    reportes.remove(id, repBuscando)
                    return@post
                }
                if (flujo == null) {
                    val rep = ReporteMejora(id, FaseMejora.SIN_MEJORA, diagnostico, originalMime = mimeActual.orEmpty())
                    reportes[id] = rep

                    alCambiarEstado?.invoke(rep)
                    return@post
                }
                if (motor.currentMediaItem?.mediaId != id || id in vetadas) return@post
                val actual = motor.currentMediaItem ?: return@post
                if (actual.mediaMetadata.extras?.getBoolean(EXTRA_MEJORADA, false) == true) return@post
                val posMs = motor.currentPosition.coerceAtLeast(0L)
                val seguir = motor.playWhenReady
                val extras = Bundle(actual.mediaMetadata.extras ?: Bundle()).apply {
                    putBoolean(EXTRA_MEJORADA, true)
                    putString(EXTRA_FUENTE, flujo.fuenteNombre)
                    putString(EXTRA_RESUMEN, flujo.resumen)
                }
                val mejorado = actual.buildUpon()
                    .setUri(flujo.url)
                    .setMimeType(flujo.mimeType)
                    .setMediaMetadata(actual.mediaMetadata.buildUpon().setExtras(extras).build())
                    .build()
                originales.clear()
                momentoSwap.clear()
                originales[id] = actual
                momentoSwap[id] = SystemClock.elapsedRealtime()
                val rep = ReporteMejora(
                    id,
                    FaseMejora.MEJORADA,
                    "$diagnostico\nCambio inmediato en ${posMs / 1000} s (sin reiniciar).",
                    flujo,
                    mimeActual.orEmpty()
                )
                reportes[id] = rep
                motor.setMediaItem(mejorado, posMs)
                motor.prepare()
                motor.playWhenReady = seguir
                alCambiarEstado?.invoke(rep)
            }
        }
    }

    internal fun permiteInicio(posMs: Long, edad: Long, disponible: Boolean, redPermitida: Boolean): Boolean =
        posMs == 0L && edad in 0..900_000L && disponible && redPermitida

    /** Se llama antes de preparar el audio. Nunca sustituye el recurso de una sesión en curso. */
    fun alAbrir(ctx: Context, original: MediaItem, posicion: Long, sinRed: Boolean): MediaItem {
        val id = original.mediaId
        val rep = reportes[id] ?: return original
        if (rep.fase != FaseMejora.PENDIENTE && rep.fase != FaseMejora.MEJORADA) return original
        val flujo = rep.flujo ?: return original
        val edad = System.currentTimeMillis() - rep.marcaMs
        val activa = FuentesExperimento.estaActiva(flujo.fuenteId) &&
            FuentesInternas.estadoTodas(ctx).any { it.id == flujo.fuenteId && it.activa && it.disponible }
        val fuenteEnum = FuentesInternas.fuenteCalidadDe(flujo.fuenteId)
        val candidatoValido = fuenteEnum == null || !flujo.esFlacReal || FuentesCalidad.esFlacVerificado(
            CandidatoCalidad(fuenteEnum, flujo.url, flujo.codec, flujo.bitsPorMuestra, flujo.frecuenciaHz)
        )
        val red = !sinRed && (!esRedMedida(ctx) || FuentesInternas.permitirEnDatos(ctx))
        if (!candidatoValido || !permiteInicio(posicion, edad, activa, red) || id in vetadas) {
            reportes.remove(id, rep)
            return original
        }
        val extras = Bundle(original.mediaMetadata.extras ?: Bundle()).apply {
            putBoolean(EXTRA_MEJORADA, true)
            putString(EXTRA_FUENTE, flujo.fuenteNombre)
            putString(EXTRA_RESUMEN, flujo.resumen)
        }
        originales.clear()
        momentoSwap.clear()
        originales[id] = original
        momentoSwap[id] = SystemClock.elapsedRealtime()
        reportes[id] = rep.copy(fase = FaseMejora.MEJORADA, motivo = "${flujo.fuenteNombre} · ${flujo.resumen}")
        return original.buildUpon().setUri(flujo.url).setMimeType(flujo.mimeType)
            .setMediaMetadata(original.mediaMetadata.buildUpon().setExtras(extras).build()).build()
    }

    private fun esRedMedida(ctx: Context): Boolean = try {
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    } catch (_: Throwable) {
        false
    }
}
