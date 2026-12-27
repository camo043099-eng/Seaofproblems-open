/*
 * Cliente JioSaavn para SOP Open.
 * Adaptado de UMtify (https://github.com/UjjalMallik/UMtify, JioSaavnService.kt) bajo GPL-3.0.
 * Copyright © 2026 SOP / UMtify contributors
 * SPDX-License-Identifier: GPL-3.0-only
 */
package app.seaofproblems.plus

import android.util.Base64
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

internal data class PistaJioSaavn(
    val id: String,
    val titulo: String,
    val artista: String,
    val album: String,
    val duracionSeg: Long,
    val urlCifrada: String,
    val soporta320: Boolean,
    val explicita: Boolean
)

internal data class FlujoJioSaavn(val url: String, val kbps: Int?)

object JioSaavnSop {
    private const val BASE_URL = "https://www.jiosaavn.com/api.php"
    private const val USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.0.0 Safari/537.36"
    private const val DES_KEY = "38346591"

    private val RENDITION_REGEX = Regex("_(48|96|160|320)\\.(mp4|aac|mp3)(?=[?#]|$)", RegexOption.IGNORE_CASE)

    /** Selecciona la mejor variante real sin mentir sobre el bitrate. */
    internal fun seleccionarMejorFlujo(urlDescifrada: String, soporta320: Boolean): FlujoJioSaavn? {
        if (urlDescifrada.isBlank()) return null
        val match = RENDITION_REGEX.find(urlDescifrada) ?: return FlujoJioSaavn(urlDescifrada, null)
        val ofrecido = match.groupValues[1].toIntOrNull() ?: return FlujoJioSaavn(urlDescifrada, null)
        if (ofrecido == 320) return FlujoJioSaavn(urlDescifrada, 320)
        if (!soporta320) return FlujoJioSaavn(urlDescifrada, ofrecido)
        val ext = match.groupValues[2]
        return FlujoJioSaavn(urlDescifrada.replaceRange(match.range, "_320.$ext"), 320)
    }

    internal fun descifrarUrl(cifrada: String): String {
        val limpia = cifrada.trim()
        if (limpia.isBlank()) return ""
        return try {
            val secretKey = SecretKeySpec(DES_KEY.toByteArray(Charsets.UTF_8), "DES")
            val cipher = Cipher.getInstance("DES/ECB/PKCS5Padding")
            cipher.init(Cipher.DECRYPT_MODE, secretKey)
            val bytes = Base64.decode(limpia, Base64.DEFAULT)
            String(cipher.doFinal(bytes), Charsets.UTF_8).trim()
        } catch (_: Throwable) {
            ""
        }
    }

    private fun extraerJson(texto: String): JSONObject? {
        val t = texto.trim()
        val inicio = t.indexOf('{')
        if (inicio < 0) return null
        return runCatching { JSONObject(t.substring(inicio)) }.getOrNull()
    }

    private fun limpiarEntidades(s: String): String = s
        .replace("&quot;", "\"")
        .replace("&#039;", "'")
        .replace("&apos;", "'")
        .replace("&amp;", "&")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .trim()

    private fun parsearArtista(moreInfo: JSONObject): String {
        val map = moreInfo.optJSONObject("artist_map")?.optJSONArray("primary_artists")
        if (map != null && map.length() > 0) {
            val nombres = (0 until map.length()).mapNotNull { i ->
                map.optJSONObject(i)?.optString("name")?.takeIf { it.isNotBlank() }?.let(::limpiarEntidades)
            }
            if (nombres.isNotEmpty()) return nombres.joinToString(", ")
        }
        val primary = moreInfo.optString("primary_artists")
        if (primary.isNotBlank()) return limpiarEntidades(primary)
        val singers = moreInfo.optString("singers")
        return limpiarEntidades(singers)
    }

    internal fun buscarPistas(consulta: String): List<PistaJioSaavn> {
        val q = consulta.trim()
        if (q.length < 2) return emptyList()
        val url = BASE_URL.toHttpUrl().newBuilder()
            .addQueryParameter("__call", "search.getResults")
            .addQueryParameter("_format", "json")
            .addQueryParameter("_marker", "0")
            .addQueryParameter("api_version", "4")
            .addQueryParameter("ctx", "web6dot0")
            .addQueryParameter("q", q)
            .addQueryParameter("p", "1")
            .addQueryParameter("n", "10")
            .build()
        val req = Request.Builder()
            .url(url)
            .header("Accept", "application/json, text/plain, */*")
            .header("User-Agent", USER_AGENT)
            .header("X-Forwarded-For", "49.36.0.1")
            .header("X-Real-IP", "49.36.0.1")
            .header("Accept-Language", "en-IN,en;q=0.9,es;q=0.8")
            .header("Cookie", "explicit_content=1")
            .build()
        val root = VerificadorFlujo.httpSeguro.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw java.io.IOException("JioSaavn HTTP ${resp.code}")
            extraerJson(resp.body?.string().orEmpty()) ?: return emptyList()
        }
        val arr = root.optJSONArray("results") ?: JSONArray()
        val salida = ArrayList<PistaJioSaavn>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val more = obj.optJSONObject("more_info") ?: JSONObject()
            val enc = more.optString("encrypted_media_url")
            if (enc.isBlank()) continue
            val dur = more.optString("duration").toDoubleOrNull()?.toLong() ?: 0L
            val has320Raw = more.optString("320kbps")
            val soporta320 = has320Raw.equals("true", ignoreCase = true) || has320Raw == "1"
            val expRaw = obj.optString("explicit_content")
            val explicita = expRaw == "1" || expRaw.equals("true", ignoreCase = true)
            salida += PistaJioSaavn(
                id = obj.optString("id"),
                titulo = limpiarEntidades(obj.optString("title")),
                artista = parsearArtista(more),
                album = limpiarEntidades(more.optString("album")),
                duracionSeg = dur,
                urlCifrada = enc,
                soporta320 = soporta320,
                explicita = explicita
            )
        }
        return salida.sortedByDescending { it.explicita }
    }

    /**
     * Busca en JioSaavn aplicando coincidencia estricta y devolviendo un [FlujoVerificado]
     * con el bitrate real (320/160/96 kbps) o motivo claro si no coincide o falla.
     */
    fun buscarCoincidencia(
        titulo: String,
        artista: String,
        durSeg: Long
    ): Pair<FlujoVerificado?, String> {
        val artistaLimpio = artista.trim().removeSuffix(" - Topic").removeSuffix("VEVO").trim()
        val query = if (artistaLimpio.isNotBlank()) "$titulo $artistaLimpio" else titulo
        return try {
            val pistas = buscarPistas(query)
            if (pistas.isEmpty()) return null to "JioSaavn: sin resultados"
            for (pista in pistas) {
                if (!FuentesInternas.coincidePista(titulo, artista, durSeg, pista.titulo, pista.artista, pista.duracionSeg)) {
                    continue
                }
                val descifrada = descifrarUrl(pista.urlCifrada)
                val mejor = seleccionarMejorFlujo(descifrada, pista.soporta320) ?: continue
                if (!mejor.url.startsWith("https://")) continue
                val kbps = mejor.kbps
                val mime = if (mejor.url.substringBefore('?').endsWith(".mp3", true)) "audio/mpeg" else "audio/mp4"
                val codec = if (mime == "audio/mpeg") "MP3" else "AAC"
                val resumen = buildString {
                    append(codec)
                    if (kbps != null) append(" · $kbps kbps")
                    append(" · JioSaavn")
                }
                return FlujoVerificado(
                    url = mejor.url,
                    fuenteId = FuentesInternas.ID_JIOSAAVN,
                    fuenteNombre = "JioSaavn",
                    mimeType = mime,
                    codec = codec,
                    bitsPorMuestra = null,
                    frecuenciaHz = null,
                    canales = 2,
                    duracionMs = pista.duracionSeg * 1000L,
                    esLossless = false,
                    esFlacReal = false,
                    resumen = resumen,
                    bitrateKbps = kbps
                ) to "OK"
            }
            null to "JioSaavn: sin coincidencia estricta"
        } catch (e: Throwable) {
            null to "JioSaavn: ${e.message ?: "error de red"}"
        }
    }
}
