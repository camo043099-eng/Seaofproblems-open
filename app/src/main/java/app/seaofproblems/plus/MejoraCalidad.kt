/*
 * Mejora de calidad en segundo plano sin corte audible para SOP Open (motor Fish).
 * Copyright © 2026 SOP
 * SPDX-License-Identifier: GPL-3.0-only
 *
 * Concepto estudiado en UMtify (`QualityUpgrade.kt`, GPL-3.0):
 * empieza rápido en Opus/AAC, busca en segundo plano un FLAC/WAV real coincidente,
 * valida cabecera mágica y duración, y cambia en el mismo segundo con fundido corto.
 * Si falla o no alinea, conserva el audio original sin bucle ni cortes.
 */
package app.seaofproblems.plus

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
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
    private const val TAG = "MejoraCalidad"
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
        val tSwap = momentoSwap.remove(mediaId) ?: return false
        if (SystemClock.elapsedRealtime() - tSwap > 6_500L) return false
        val orig = originales.remove(mediaId) ?: return false
        vetadas.add(mediaId)
        val prev = reportes[mediaId]
        reportes[mediaId] = ReporteMejora(
            mediaId = mediaId,
            fase = FaseMejora.REVERTIDA,
            motivo = "El flujo mejorado falló; seguimos con el audio original sin corte.",
            originalMime = prev?.originalMime.orEmpty()
        )
        Log.i(TAG, "revert vid=$mediaId motivo=error_tras_swap")
        val pos = motor.currentPosition.coerceAtLeast(0L)
        motor.volume = 1f
        motor.setMediaItem(orig, pos)
        motor.prepare()
        motor.play()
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
            yaIntentada = reportes[id]?.let { it.fase == FaseMejora.BUSCANDO || it.fase == FaseMejora.MEJORADA || it.fase == FaseMejora.SIN_MEJORA } == true,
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

        val originalItem = motor.currentMediaItem?.takeIf { it.mediaId == id } ?: return
        originales[id] = originalItem
        intentoActivoId = id
        val repBuscando = ReporteMejora(id, FaseMejora.BUSCANDO, "Buscando FLAC verificado en fuentes internas…", originalMime = mimeActual.orEmpty())
        reportes[id] = repBuscando
        alCambiarEstado?.invoke(repBuscando)
        Log.i(TAG, "search_start titulo=${item.titulo} artista=${item.canal} dur=${item.duracionSeg} mime=$mimeActual")

        val appCtx = ctx.applicationContext
        val durSeg = item.duracionSeg.takeIf { it > 0L }
            ?: (motor.duration.takeIf { it > 0L }?.div(1000L) ?: 0L)

        io.execute {
            val (flujo, motivo) = FuentesInternas.buscarMejorFlac(
                appCtx,
                item.titulo,
                item.canal.orEmpty(),
                durSeg
            )
            ui.post {
                if (intentoActivoId != id) return@post
                if (flujo == null) {
                    val rep = ReporteMejora(id, FaseMejora.SIN_MEJORA, motivo, originalMime = mimeActual.orEmpty())
                    reportes[id] = rep
                    Log.i(TAG, "no_upgrade vid=$id motivo=$motivo")
                    alCambiarEstado?.invoke(rep)
                    return@post
                }
                if (motor.currentMediaItem?.mediaId != id || id in vetadas) return@post
                aplicarSwapSuave(motor, originalItem, id, flujo, mimeActual.orEmpty(), alCambiarEstado)
            }
        }
    }

    private fun aplicarSwapSuave(
        motor: Player,
        original: MediaItem,
        id: String,
        flujo: FlujoVerificado,
        originalMime: String,
        alCambiarEstado: ((ReporteMejora) -> Unit)?
    ) {
        val extras = Bundle(original.mediaMetadata.extras ?: Bundle()).apply {
            putBoolean(EXTRA_MEJORADA, true)
            putString(EXTRA_FUENTE, flujo.fuenteNombre)
            putString(EXTRA_RESUMEN, flujo.resumen)
        }
        val meta = original.mediaMetadata.buildUpon()
            .setExtras(extras)
            .build()
        val nuevo = MediaItem.Builder()
            .setMediaId(id)
            .setUri(flujo.url)
            .setMimeType(flujo.mimeType)
            .setMediaMetadata(meta)
            .build()

        val pos = motor.currentPosition.coerceAtLeast(0L)
        val estabaSonando = motor.playWhenReady
        momentoSwap[id] = SystemClock.elapsedRealtime()
        reportes[id] = ReporteMejora(
            mediaId = id,
            fase = FaseMejora.MEJORADA,
            motivo = "Mejorada sin corte · ${flujo.resumen}",
            flujo = flujo,
            originalMime = originalMime
        )
        Log.i(TAG, "upgraded vid=$id fuente=${flujo.fuenteNombre} codec=${flujo.codec} bits=${flujo.bitsPorMuestra} hz=${flujo.frecuenciaHz} posMs=$pos")
        alCambiarEstado?.invoke(reportes[id]!!)

        // Fundido corto (baja -> cambia en el mismo segundo -> sube) para evitar chasquidos.
        motor.volume = 0.15f
        motor.setMediaItem(nuevo, pos)
        motor.prepare()
        if (estabaSonando) motor.play()
        val pasos = 6
        for (i in 1..pasos) {
            ui.postDelayed({
                if (motor.currentMediaItem?.mediaId == id) {
                    motor.volume = 0.15f + (0.85f * i / pasos)
                }
            }, i * 35L)
        }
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
