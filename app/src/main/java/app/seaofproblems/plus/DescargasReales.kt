/*
 * Resolución y descarga real reanudable para SOP Open.
 * Adaptado de UMtify (https://github.com/UjjalMallik/UMtify, DownloadFormatResolver.kt + Downloader.kt) bajo GPL-3.0.
 * Copyright © 2026 SOP / UMtify contributors
 * SPDX-License-Identifier: GPL-3.0-only
 */
package app.seaofproblems.plus

import android.content.Context
import okhttp3.Request
import java.io.File
import java.io.RandomAccessFile
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

enum class CalidadDescarga(val etiqueta: String) {
    SIN_PERDIDA("Sin pérdida (FLAC/WAV)"),
    ALTA("Alta (AAC/Opus ~256–320 kbps)"),
    ESTANDAR("Estándar (AAC/Opus ~128–160 kbps)")
}

data class FormatoDescarga(
    val id: String,
    val fuenteId: String,
    val fuenteNombre: String,
    val url: String,
    val mimeType: String,
    val codec: String,
    val bitsPorMuestra: Int?,
    val frecuenciaHz: Int?,
    val bitrateKbps: Int?,
    val tamanoBytes: Long?,
    val esLossless: Boolean,
    val extension: String,
    val resumen: String
)

data class ProgresoDescarga(
    val descargadoBytes: Long,
    val totalBytes: Long,
    val porcentaje: Int,
    val velocidadBps: Long,
    val restanteBytes: Long
)

object PlantillaDescarga {
    private const val PREFS = "sop_descargas_plantilla"
    private const val KEY = "plantilla_v1"
    const val DEFECTO = "{artist}/{album}/{tracknumber} - {title}"
    const val SIN_ALBUM = "{artist}/{title}"

    val PREAJUSTES = listOf(
        "Artista / Álbum / 01 - Título" to "{artist}/{album}/{tracknumber} - {title}",
        "Artista / Título" to "{artist}/{title}",
        "Lista / Artista - Título" to "{playlist}/{artist} - {title}",
        "Artista del álbum / Álbum / Título" to "{albumartist}/{album}/{title}"
    )

    fun leer(ctx: Context): String =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, DEFECTO) ?: DEFECTO

    fun guardar(ctx: Context, plantilla: String) {
        val limpia = plantilla.trim().ifBlank { DEFECTO }
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, limpia).apply()
    }

    fun restablecer(ctx: Context) = guardar(ctx, DEFECTO)

    private fun limpiarSegmento(s: String): String =
        s.replace(Regex("[\\\\/:*?\"<>|]"), "_").trim().trim('.')

    fun aplicar(
        plantilla: String,
        artist: String,
        albumArtist: String,
        title: String,
        album: String,
        trackNumber: Int?,
        playlist: String,
        extension: String
    ): String {
        val num = trackNumber?.takeIf { it > 0 }?.let { String.format(Locale.ROOT, "%02d", it) }.orEmpty()
        var out = plantilla
            .replace("{artist}", limpiarSegmento(artist).ifBlank { "Desconocido" })
            .replace("{albumartist}", limpiarSegmento(albumArtist).ifBlank { limpiarSegmento(artist).ifBlank { "Desconocido" } })
            .replace("{title}", limpiarSegmento(title).ifBlank { "Sin título" })
            .replace("{album}", limpiarSegmento(album))
            .replace("{tracknumber}", num)
            .replace("{playlist}", limpiarSegmento(playlist))
        val partes = out.split('/').map { it.trim().trim('-').trim() }.filter { it.isNotBlank() }
        val base = partes.joinToString("/").ifBlank { "Sin título" }
        val ext = extension.trimStart('.').lowercase(Locale.ROOT).ifBlank { "m4a" }
        return "$base.$ext"
    }
}

object DescargasReales {
    private const val EXT_TIMEOUT_SEC = 15L

    /**
     * Consulta en paralelo las fuentes activas (extensiones lossless, JioSaavn, Internet Archive, Jamendo)
     * con tope de 15 s, deduplica y ordena sin pérdida primero.
     */
    fun resolverFormatos(
        ctx: Context,
        titulo: String,
        artista: String,
        durSeg: Long
    ): Pair<List<FormatoDescarga>, Map<String, String>> {
        val appCtx = ctx.applicationContext
        val pool = Executors.newFixedThreadPool(4)
        val motivos = LinkedHashMap<String, String>()
        val encontrados = ArrayList<FormatoDescarga>()
        val ids = FuentesInternas.orden(appCtx).filter {
            it != FuentesInternas.ID_YT_MUSIC && it != FuentesInternas.ID_WEBDAV
        }
        try {
            val futuros = ids.map { id ->
                id to pool.submit(Callable {
                    when (id) {
                        FuentesInternas.ID_QOBUZ, FuentesInternas.ID_LOSSLESS ->
                            MotorExtensiones.consultar(appCtx, id, titulo, artista, durSeg)
                        FuentesInternas.ID_JIOSAAVN ->
                            JioSaavnSop.buscarCoincidencia(titulo, artista, durSeg)
                        else -> FuentesInternas.buscarMejorFlac(appCtx, titulo, artista, durSeg)
                    }
                })
            }
            for ((id, fut) in futuros) {
                try {
                    val (flujo, motivo) = fut.get(EXT_TIMEOUT_SEC, TimeUnit.SECONDS)
                    if (flujo != null) {
                        val ext = when {
                            flujo.mimeType.contains("flac") -> "flac"
                            flujo.mimeType.contains("wav") -> "wav"
                            flujo.mimeType.contains("mpeg") -> "mp3"
                            flujo.mimeType.contains("opus") || flujo.mimeType.contains("webm") -> "opus"
                            else -> "m4a"
                        }
                        val tam = sondearTamano(flujo.url)
                        encontrados += FormatoDescarga(
                            id = "${flujo.fuenteId}:${flujo.codec}:${flujo.bitrateKbps ?: 0}",
                            fuenteId = flujo.fuenteId,
                            fuenteNombre = flujo.fuenteNombre,
                            url = flujo.url,
                            mimeType = flujo.mimeType,
                            codec = flujo.codec,
                            bitsPorMuestra = flujo.bitsPorMuestra,
                            frecuenciaHz = flujo.frecuenciaHz,
                            bitrateKbps = flujo.bitrateKbps,
                            tamanoBytes = tam,
                            esLossless = flujo.esLossless,
                            extension = ext,
                            resumen = flujo.resumen
                        )
                        motivos[id] = "OK · ${flujo.resumen}"
                    } else {
                        motivos[id] = motivo
                    }
                } catch (_: Throwable) {
                    motivos[id] = "Tiempo agotado o sin respuesta"
                }
            }
        } finally {
            pool.shutdownNow()
        }
        val ordenados = encontrados
            .distinctBy { it.url }
            .sortedWith(compareByDescending<FormatoDescarga> { it.esLossless }.thenByDescending { it.bitrateKbps ?: 0 })
        return ordenados to motivos
    }

    private fun sondearTamano(url: String): Long? = runCatching {
        val req = Request.Builder().url(url).head().header("User-Agent", "SOP-Open/4.0").build()
        VerificadorFlujo.httpSeguro.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return null
            resp.header("Content-Length")?.toLongOrNull()?.takeIf { it > 0L }
        }
    }.getOrNull()

    /**
     * Descarga reanudable a `<destino>.part` usando `Range: bytes=<offset>-`,
     * valida `Content-Range`, rechaza HTML/JSON y comprueba cabecera `fLaC` para FLAC.
     */
    fun descargar(
        formato: FormatoDescarga,
        destinoFinal: File,
        alProgreso: (ProgresoDescarga) -> Unit
    ): Result<File> = runCatching {
        destinoFinal.parentFile?.mkdirs()
        val parcial = File(destinoFinal.parentFile, "${destinoFinal.name}.part")
        val existente = if (parcial.exists()) parcial.length() else 0L

        val reqB = Request.Builder().url(formato.url).header("User-Agent", "SOP-Open/4.0")
        if (existente > 0L) reqB.header("Range", "bytes=$existente-")

        VerificadorFlujo.httpSeguro.newCall(reqB.build()).execute().use { resp ->
            if (!resp.isSuccessful && resp.code != 416) {
                throw java.io.IOException("Error HTTP ${resp.code}")
            }
            val ct = resp.header("Content-Type").orEmpty().lowercase(Locale.ROOT)
            if (ct.contains("text/html") || ct.contains("application/json")) {
                throw java.io.IOException("El servidor devolvió un error ($ct) en lugar de audio")
            }
            val body = resp.body ?: throw java.io.IOException("Respuesta vacía")
            val reanudando = resp.code == 206 && existente > 0L
            val inicio = if (reanudando) existente else 0L
            val total = if (reanudando) {
                resp.header("Content-Range")?.substringAfterLast('/', "")?.toLongOrNull() ?: (inicio + body.contentLength())
            } else {
                body.contentLength().takeIf { it > 0L } ?: (formato.tamanoBytes ?: 0L)
            }

            RandomAccessFile(parcial, "rw").use { raf ->
                if (!reanudando) raf.setLength(0L)
                raf.seek(inicio)
                val buf = ByteArray(16 * 1024)
                var descargado = inicio
                val t0 = System.nanoTime()
                body.byteStream().use { input ->
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        raf.write(buf, 0, n)
                        descargado += n
                        val seg = ((System.nanoTime() - t0) / 1e9).coerceAtLeast(0.05)
                        val vel = ((descargado - inicio) / seg).toLong()
                        val pct = if (total > 0L) ((descargado * 100L) / total).toInt().coerceIn(0, 100) else 0
                        alProgreso(ProgresoDescarga(descargado, total, pct, vel, (total - descargado).coerceAtLeast(0L)))
                    }
                }
            }
        }

        if (formato.esLossless && formato.extension == "flac") {
            val magic = ByteArray(4)
            parcial.inputStream().use { it.read(magic) }
            if (String(magic, Charsets.US_ASCII) != "fLaC") {
                parcial.delete()
                throw java.io.IOException("El archivo descargado no tiene cabecera FLAC válida")
            }
        }

        if (destinoFinal.exists()) destinoFinal.delete()
        if (!parcial.renameTo(destinoFinal)) {
            parcial.copyTo(destinoFinal, overwrite = true)
            parcial.delete()
        }
        destinoFinal
    }
}
