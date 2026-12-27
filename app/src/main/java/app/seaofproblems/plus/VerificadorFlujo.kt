/*
 * Verificador de flujo de audio por cabecera para SOP Open.
 * Copyright © 2026 SOP
 * SPDX-License-Identifier: GPL-3.0-only
 *
 * Concepto estudiado en BitChord / UMtify (GPL-3.0): comprobar bytes iniciales
 * reales (`Range: bytes=0-65535`) antes de aceptar un stream como FLAC/WAV.
 */
package app.seaofproblems.plus

import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayInputStream
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import kotlin.math.abs

data class FlujoVerificado(
    val url: String,
    val fuenteId: String,
    val fuenteNombre: String,
    val mimeType: String,
    val codec: String,
    val bitsPorMuestra: Int?,
    val frecuenciaHz: Int?,
    val canales: Int?,
    val duracionMs: Long?,
    val esLossless: Boolean,
    val esFlacReal: Boolean,
    val resumen: String,
    val bitrateKbps: Int? = null
)

object VerificadorFlujo {
    internal fun ipNoPermitida(ip: InetAddress): Boolean =
        ip.isLoopbackAddress || ip.isLinkLocalAddress || ip.isSiteLocalAddress ||
            ip.isAnyLocalAddress || ip.isMulticastAddress ||
            (ip.address.size == 16 && (ip.address[0].toInt() and 254) == 252)

    val httpSeguro: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .followRedirects(true)
            .followSslRedirects(true)
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(7, TimeUnit.SECONDS)
            .callTimeout(9, TimeUnit.SECONDS)
            .dns(object : Dns {
                override fun lookup(hostname: String) = Dns.SYSTEM.lookup(hostname).also { ips ->
                    if (ips.any(::ipNoPermitida)) throw UnknownHostException("Host no permitido")
                }
            })
            .addNetworkInterceptor { chain ->
                val req = chain.request()
                if (!req.url.isHttps) throw java.io.IOException("Solo HTTPS permitido")
                val remota = chain.connection()?.route()?.socketAddress?.address
                if (remota == null || ipNoPermitida(remota)) {
                    throw java.io.IOException("Dirección de red no permitida")
                }
                chain.proceed(req)
            }
            .build()
    }

    /**
     * Descarga hasta 64 KB del inicio y valida firma mágica + STREAMINFO/RIFF + duración.
     * Nunca etiqueta HTML, JSON, m3u8 ni MP3 renombrado como FLAC.
     */
    fun probar(
        url: String,
        fuenteId: String,
        fuenteNombre: String,
        duracionEsperadaSeg: Long,
        toleranciaSeg: Long = 8L,
        cabecerasExtra: Map<String, String> = emptyMap()
    ): FlujoVerificado? {
        val parsed = url.toHttpUrlOrNull() ?: return null
        if (!parsed.isHttps) return null
        val reqBuilder = Request.Builder()
            .url(parsed)
            .header("User-Agent", "SOP-Open/4.0")
            .header("Range", "bytes=0-65535")
        cabecerasExtra.forEach { (k, v) -> reqBuilder.header(k, v) }
        return try {
            httpSeguro.newCall(reqBuilder.build()).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val body = resp.body ?: return null
                val ct = resp.header("Content-Type").orEmpty().lowercase()
                if (ct.contains("text/html") || ct.contains("application/json") || ct.contains("mpegurl")) {
                    return null
                }
                val bytes = leerTope(body.byteStream(), 65_536)
                val tamTotal = extraerTamanoTotal(resp.header("Content-Range"), resp.header("Content-Length"), bytes.size.toLong())
                val nombreHint = parsed.pathSegments.lastOrNull().orEmpty().ifBlank { "pista.flac" }
                validarBytes(bytes, tamTotal, url, fuenteId, fuenteNombre, nombreHint, ct, duracionEsperadaSeg, toleranciaSeg)
            }
        } catch (_: Throwable) {
            null
        }
    }

    /** Parte pura (sin red) para pruebas unitarias JVM. */
    internal fun validarBytes(
        bytes: ByteArray,
        tamTotal: Long,
        url: String,
        fuenteId: String,
        fuenteNombre: String,
        nombreHint: String,
        contentType: String?,
        duracionEsperadaSeg: Long,
        toleranciaSeg: Long = 8L
    ): FlujoVerificado? {
        if (bytes.size < 16) return null
        val analisis = AnalizadorFlacLab.analizar(
            ByteArrayInputStream(bytes),
            nombreHint,
            tamTotal.coerceAtLeast(bytes.size.toLong()),
            mimeDeclarado = contentType,
            extraerPortada = false
        )
        val cal = analisis.calidad
        val esFlac = analisis.veredicto.esFlacReal && cal.codec.equals("FLAC", ignoreCase = true)
        val esWav = cal.codec.equals("PCM", ignoreCase = true) && cal.esLosslessReal
        if (!esFlac && !esWav) return null
        val durMs = analisis.duracionMs
        if (duracionEsperadaSeg > 0L) {
            if (durMs == null || durMs <= 0L) return null
            val diff = abs(durMs / 1000L - duracionEsperadaSeg)
            if (diff > toleranciaSeg) return null
        }
        val bits = cal.bitsPorMuestra
        val hz = cal.frecuenciaHz
        val spec = listOfNotNull(
            bits?.let { "${it} bits" },
            hz?.let { AnalizadorFlacLab.formatearFrecuencia(it) }
        ).joinToString(" · ")
        val mime = if (esFlac) "audio/flac" else "audio/wav"
        val kbpsAprox = if (durMs != null && durMs > 0L && tamTotal > bytes.size && tamTotal < Long.MAX_VALUE / 8)
            (tamTotal * 8 / durMs).toInt() else null
        val resumen = buildString {
            append(if (esFlac) "FLAC" else "WAV/PCM")
            if (spec.isNotBlank()) append(" · $spec")
            if (kbpsAprox != null) append(" · ≈$kbpsAprox kbps")
            append(" · $fuenteNombre (cabecera validada)")
        }
        return FlujoVerificado(
            url = url,
            fuenteId = fuenteId,
            fuenteNombre = fuenteNombre,
            mimeType = mime,
            codec = if (esFlac) "FLAC" else "WAV/PCM",
            bitsPorMuestra = bits,
            frecuenciaHz = hz,
            canales = cal.canales,
            duracionMs = durMs,
            esLossless = true,
            esFlacReal = esFlac,
            resumen = resumen,
            bitrateKbps = kbpsAprox
        )
    }

    private fun leerTope(input: java.io.InputStream, maxBytes: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream(minOf(maxBytes, 8192))
        val buf = ByteArray(8192)
        var total = 0
        while (total < maxBytes) {
            val r = input.read(buf, 0, minOf(buf.size, maxBytes - total))
            if (r <= 0) break
            out.write(buf, 0, r)
            total += r
        }
        return out.toByteArray()
    }

    private fun extraerTamanoTotal(contentRange: String?, contentLength: String?, fallback: Long): Long {
        if (!contentRange.isNullOrBlank()) {
            val total = contentRange.substringAfterLast('/', "").trim().toLongOrNull()
            if (total != null && total > 0L) return total
        }
        return contentLength?.toLongOrNull()?.takeIf { it > 0L } ?: fallback
    }
}
