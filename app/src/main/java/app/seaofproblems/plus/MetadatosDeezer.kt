/*
 * Consulta de metadatos públicos de Deezer para SOP Open.
 * SOLO metadatos (título, artistas, álbum, pista y duración). NUNCA obtiene ni reproduce audio de Deezer.
 * Copyright © 2026 SOP
 * SPDX-License-Identifier: GPL-3.0-only
 */
package app.seaofproblems.plus

import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

data class FichaDeezer(
    val titulo: String,
    val artistas: List<String>,
    val album: String,
    val numeroPista: Int?,
    val duracionSeg: Long,
    val esInstrumental: Boolean
) {
    val artistaPrincipal: String get() = artistas.firstOrNull().orEmpty()
    val artistasTexto: String get() = artistas.joinToString(", ")
}

object MetadatosDeezer {
    private const val SEARCH_URL = "https://api.deezer.com/search"
    private val cache = ConcurrentHashMap<String, FichaDeezer>()

    private fun norm(s: String): String = FuentesInternas.norm(s)

    private fun esInstrumental(titulo: String): Boolean {
        val low = titulo.lowercase(Locale.ROOT)
        return "instrumental" in low || "karaoke" in low || "off vocal" in low
    }

    /**
     * Consulta la ficha pública de Deezer para enriquecer artistas múltiples, álbum y duración.
     * Devuelve null si no hay red o no existe una coincidencia fiable.
     */
    fun buscarFicha(titulo: String, artista: String, durSeg: Long): FichaDeezer? {
        val tClean = titulo.trim()
        if (tClean.length < 2) return null
        val key = "${norm(tClean)}|${norm(artista)}|$durSeg"
        cache[key]?.let { return it }

        val artistaPrincipal = artista
            .removeSuffix(" - Topic")
            .removeSuffix("VEVO")
            .split(Regex("\\s+(?:y|and|&|feat\\.?|ft\\.?)\\s+|,", RegexOption.IGNORE_CASE))
            .firstOrNull()
            ?.trim()
            .orEmpty()

        val consultas = listOfNotNull(
            if (artistaPrincipal.isNotBlank()) "$tClean $artistaPrincipal" else null,
            tClean
        ).distinct()

        val wantInst = esInstrumental(tClean)
        for (q in consultas) {
            val ficha = runCatching { consultar(q, tClean, artista, durSeg, wantInst) }.getOrNull()
            if (ficha != null) {
                cache[key] = ficha
                return ficha
            }
        }
        return null
    }

    private fun consultar(
        query: String,
        tituloBuscado: String,
        artistaBuscado: String,
        durSeg: Long,
        wantInst: Boolean
    ): FichaDeezer? {
        val url = SEARCH_URL.toHttpUrl().newBuilder()
            .addQueryParameter("q", query)
            .addQueryParameter("limit", "10")
            .build()
        val req = Request.Builder().url(url).header("User-Agent", "SOP-Open/4.0").build()
        val data = VerificadorFlujo.httpSeguro.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return null
            JSONObject(resp.body?.string().orEmpty()).optJSONArray("data") ?: JSONArray()
        }
        val tNorm = norm(tituloBuscado)
        val aNormTokens = FuentesInternas.tokensArtista(artistaBuscado)

        for (i in 0 until data.length()) {
            val obj = data.optJSONObject(i) ?: continue
            val candTitle = obj.optString("title").trim()
            val candDur = obj.optLong("duration", 0L)
            if (candTitle.isBlank() || candDur <= 0L) continue
            if (durSeg > 0L && abs(candDur - durSeg) > 4L) continue
            if (wantInst != esInstrumental(candTitle)) continue
            if (norm(candTitle) != tNorm && !norm(candTitle).startsWith("$tNorm ")) continue

            val artistas = LinkedHashSet<String>()
            obj.optJSONObject("artist")?.optString("name")?.takeIf { it.isNotBlank() }?.let { artistas += it.trim() }
            obj.optJSONArray("contributors")?.let { c ->
                for (j in 0 until c.length()) {
                    c.optJSONObject(j)?.optString("name")?.takeIf { it.isNotBlank() }?.let { artistas += it.trim() }
                }
            }
            if (aNormTokens.isNotEmpty()) {
                val candTokens = artistas.flatMap { FuentesInternas.tokensArtista(it) }.toSet()
                if (aNormTokens.none { it in candTokens }) continue
            }
            val album = obj.optJSONObject("album")?.optString("title").orEmpty().trim()
            val trackPos = obj.optInt("track_position", 0).takeIf { it > 0 }
            return FichaDeezer(
                titulo = candTitle,
                artistas = artistas.toList(),
                album = album,
                numeroPista = trackPos,
                duracionSeg = candDur,
                esInstrumental = esInstrumental(candTitle)
            )
        }
        return null
    }
}
