/*
 * Registro interno de fuentes de calidad para SOP Open (invisible para la persona).
 * Copyright © 2026 SOP
 * SPDX-License-Identifier: GPL-3.0-only
 *
 * Referencias estudiadas: BitChord / UMtify (GPL-3.0) — InternetArchiveProvider,
 * JamendoProvider, SourceHealthState y orden de fuentes.
 * Implementación propia sin ZIPs ajenos, sin comodín hosts ["*"] y sin proxies no verificados.
 */
package app.seaofproblems.plus

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.text.Normalizer
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

data class EstadoFuenteInterna(
    val id: String,
    val nombre: String,
    val activa: Boolean,
    val disponible: Boolean,
    val motivo: String,
    val fallos: Int = 0,
    val cuarentenaHastaMs: Long = 0L
)

object FuentesInternas {
    private const val PREFS = "sop_fuentes_internas"
    private const val KEY_ORDEN = "orden_v1"
    private const val KEY_JAMENDO_ID = "jamendo_client_id"
    private const val KEY_WEBDAV_URL = "webdav_url"
    private const val KEY_WEBDAV_USER = "webdav_user"
    private const val KEY_WEBDAV_PASS = "webdav_pass"
    private const val KEY_PERMITIR_DATOS = "mejorar_en_datos"

    const val ID_ARCHIVE = "internet_archive"
    const val ID_JAMENDO = "jamendo"
    const val ID_WEBDAV = "webdav"
    const val ID_QOBUZ = "qobuz"
    const val ID_LOSSLESS = "lossless_flac"
    const val ID_JIOSAAVN = "jiosaavn"
    const val ID_YT_MUSIC = "youtube_music"

    internal val ORDEN_DEFECTO = listOf(ID_QOBUZ, ID_LOSSLESS, ID_JIOSAAVN, ID_YT_MUSIC, ID_ARCHIVE, ID_JAMENDO, ID_WEBDAV)

    /** Mapea el ID interno al enum de FuentesCalidad (7 fuentes del experimento). */
    fun fuenteCalidadDe(id: String): FuenteCalidad? = when (id) {
        ID_ARCHIVE -> FuenteCalidad.INTERNET_ARCHIVE
        ID_JAMENDO -> FuenteCalidad.JAMENDO
        ID_WEBDAV -> FuenteCalidad.WEBDAV_PERSONAL
        ID_QOBUZ -> FuenteCalidad.QOBUZ_EXPERIMENTO
        ID_LOSSLESS -> FuenteCalidad.LOSSLESS_EXPERIMENTO
        ID_JIOSAAVN -> FuenteCalidad.JIOSAAVN_EXPERIMENTO
        ID_YT_MUSIC -> FuenteCalidad.YOUTUBE_MUSIC_BASE
        else -> null
    }

    /** Verifica si la fuente está habilitada por el registro FuentesExperimento. */
    fun activaEnExperimento(id: String): Boolean = FuentesExperimento.estaActiva(id)

    private data class Salud(val fallos: Int = 0, val hastaMs: Long = 0L)
    private val salud = ConcurrentHashMap<String, Salud>()

    /** Cuarentena exponencial pura: 3 fallos -> 5 min, 10 min, 20 min, tope 30 min. */
    internal fun calcularCuarentenaMs(fallos: Int, ahoraMs: Long): Long {
        if (fallos < 3) return 0L
        val exp = (fallos - 3).coerceIn(0, 3)
        val minutos = (5L shl exp).coerceAtMost(30L)
        return ahoraMs + minutos * 60_000L
    }

    fun enCuarentena(id: String, ahoraMs: Long = System.currentTimeMillis()): Boolean {
        val s = salud[id] ?: return false
        return s.hastaMs > ahoraMs
    }

    fun registrarResultado(id: String, exito: Boolean, ahoraMs: Long = System.currentTimeMillis()) {
        if (exito) {
            salud.remove(id)
            return
        }
        val previo = salud[id]?.fallos ?: 0
        val nuevo = previo + 1
        val hasta = calcularCuarentenaMs(nuevo, ahoraMs)
        salud[id] = Salud(nuevo, hasta)
    }

    fun limpiarCuarentena(id: String? = null) {
        if (id == null) salud.clear() else salud.remove(id)
    }

    private fun prefs(ctx: Context): SharedPreferences =
        ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun permitirEnDatos(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_PERMITIR_DATOS, false)
    fun fijarPermitirEnDatos(ctx: Context, si: Boolean) =
        prefs(ctx).edit().putBoolean(KEY_PERMITIR_DATOS, si).apply()

    fun orden(ctx: Context): List<String> {
        val raw = prefs(ctx).getString(KEY_ORDEN, null) ?: return ORDEN_DEFECTO
        return ordenar(raw.split(','))
    }

    internal fun ordenar(ids: List<String>) =
        (ids.map { it.trim() }.filter { it in ORDEN_DEFECTO } + ORDEN_DEFECTO).distinct()

    fun fijarOrden(ctx: Context, nuevo: List<String>) {
        val limpio = ordenar(nuevo)
        prefs(ctx).edit().putString(KEY_ORDEN, limpio.joinToString(",")).apply()
    }

    fun jamendoClientId(ctx: Context): String = prefs(ctx).getString(KEY_JAMENDO_ID, "").orEmpty().trim()
    fun guardarJamendoClientId(ctx: Context, id: String) =
        prefs(ctx).edit().putString(KEY_JAMENDO_ID, id.trim()).apply()

    /**
     * Resumen honesto de todas las fuentes pedidas (activas e inviables por licencia/seguridad).
     * Solo se muestra dentro de Ajustes / Archivos y extensiones, nunca en el reproductor.
     */
    fun estadoTodas(ctx: Context): List<EstadoFuenteInterna> {
        val ahora = System.currentTimeMillis()
        val p = prefs(ctx)
        val jamId = p.getString(KEY_JAMENDO_ID, "").orEmpty().isNotBlank()
        val davUrl = p.getString(KEY_WEBDAV_URL, "").orEmpty().startsWith("https://")
        return orden(ctx).map { id ->
            val s = salud[id]
            val cuar = s != null && s.hastaMs > ahora
            val enExp = activaEnExperimento(id)
            when (id) {
                ID_ARCHIVE -> EstadoFuenteInterna(
                    id, "Internet Archive", enExp, enExp && !cuar,
                    when {
                        !enExp -> "Desactivada en experimento"
                        cuar -> "En cuarentena temporal por fallos"
                        else -> "Activa · FLAC/WAV público sin cuenta"
                    },
                    s?.fallos ?: 0, s?.hastaMs ?: 0L
                )
                ID_JAMENDO -> EstadoFuenteInterna(
                    id, "Jamendo", enExp && jamId, enExp && jamId && !cuar,
                    when {
                        !enExp -> "Desactivada en experimento"
                        !jamId -> "Requiere tu clave propia de API (sin clave incluida)"
                        cuar -> "En cuarentena temporal por fallos"
                        else -> "Activa · API oficial con clave propia"
                    },
                    s?.fallos ?: 0, s?.hastaMs ?: 0L
                )
                ID_WEBDAV -> EstadoFuenteInterna(
                    id, "WebDAV personal", false, false,
                    when {
                        !enExp -> "Desactivada en experimento"
                        !davUrl -> "Sin servidor HTTPS configurado"
                        cuar -> "En cuarentena temporal por fallos"
                        else -> "Sin búsqueda automática disponible"
                    },
                    s?.fallos ?: 0, s?.hastaMs ?: 0L
                )
                ID_QOBUZ -> {
                    val est = MotorExtensiones.estado(ctx, ID_QOBUZ)
                    EstadoFuenteInterna(
                        ID_QOBUZ, "Qobuz", enExp && est.activa, enExp && est.activa && !cuar,
                        when {
                            !enExp -> "Desactivada en experimento"
                            cuar -> "En cuarentena temporal por fallos"
                            else -> est.motivo
                        },
                        s?.fallos ?: 0, s?.hastaMs ?: 0L
                    )
                }
                ID_LOSSLESS -> {
                    val est = MotorExtensiones.estado(ctx, ID_LOSSLESS)
                    EstadoFuenteInterna(
                        ID_LOSSLESS, "Lossless FLAC", enExp && est.activa, enExp && est.activa && !cuar,
                        when {
                            !enExp -> "Desactivada en experimento"
                            cuar -> "En cuarentena temporal por fallos"
                            else -> est.motivo
                        },
                        s?.fallos ?: 0, s?.hastaMs ?: 0L
                    )
                }
                ID_JIOSAAVN -> EstadoFuenteInterna(
                    ID_JIOSAAVN, "JioSaavn", enExp, enExp && !cuar,
                    when {
                        !enExp -> "Desactivada en experimento"
                        cuar -> "En cuarentena temporal por fallos"
                        else -> "Activa · AAC hasta 320 kbps sin cuenta"
                    },
                    s?.fallos ?: 0, s?.hastaMs ?: 0L
                )
                else -> EstadoFuenteInterna(
                    ID_YT_MUSIC, "Catálogo base", enExp, enExp,
                    "Siempre activo · Arranque rápido Opus/AAC"
                )
            }
        }
    }

    /**
     * Normalización y coincidencia estricta para evitar cambiar a una canción equivocada.
     */
    internal fun norm(s: String): String =
        Normalizer.normalize(s.lowercase(Locale.ROOT), Normalizer.Form.NFD)
            .replace(Regex("\\p{Mn}+"), "")
            .replace(Regex("[^\\p{L}\\p{N}]+"), " ")
            .trim()

    private fun tituloNormalizado(s: String) = norm(s.replace(
        Regex("""(?i)\s*[\[(]\s*(?:official (?:music )?(?:audio|video)|lyrics?|lyric video|video oficial|audio oficial)\s*[\])]\s*$"""), ""
    ))

    internal fun tokensArtista(s: String): Set<String> =
        s.removeSuffix(" - Topic").removeSuffix("VEVO")
            .split(Regex("""(?i)\s*[,;/]\s*|\s+(?:y|and|&|x|feat\.?|ft\.?|featuring)\s+"""))
            .map { norm(it) }
            .filter { it.length >= 2 }
            .toSet()

    internal fun coincidePista(
        tituloBuscado: String,
        artistaBuscado: String,
        durBuscadaSeg: Long,
        candTitulo: String,
        candArtista: String,
        candDurSeg: Long?
    ): Boolean {
        fun artista(s: String) = norm(s.trim().removeSuffix(" - Topic").removeSuffix("VEVO"))
        fun creditos(texto: String) = tokensArtista(texto)
        val autor = artista(artistaBuscado)
        val candidato = artista(candArtista)
        if (autor != candidato) {
            val pedidos = creditos(artistaBuscado)
            val obtenidos = creditos(candArtista)
            val comunes = pedidos.intersect(obtenidos)
            if (comunes.isEmpty()) return false
            if (comunes.size < 2 && pedidos.size >= 2 && obtenidos.size >= 2) return false
        }
        val ref = Grabacion(tituloNormalizado(tituloBuscado), autor, durBuscadaSeg)
        return ref.coincide(Grabacion(tituloNormalizado(candTitulo), autor, candDurSeg ?: return false))
    }

    /**
     * Consulta en orden las fuentes internas legales/activas buscando FLAC/WAV real coincidente.
     * Devuelve el primer [FlujoVerificado] o un motivo claro en español si no hubo mejora.
     */
    fun buscarMejorFlac(
        ctx: Context,
        titulo: String,
        artista: String,
        durSeg: Long
    ): Pair<FlujoVerificado?, String> {
        if (titulo.isBlank()) return null to "Sin título para buscar calidad superior"
        val motivos = ArrayList<String>()
        for (id in orden(ctx)) {
            if (id == ID_YT_MUSIC) continue
            if (!activaEnExperimento(id)) continue
            if (enCuarentena(id)) {
                motivos += "$id en cuarentena"
                continue
            }
            val inicio = android.os.SystemClock.elapsedRealtime()
            fun anotar(resultado: Pair<FlujoVerificado?, String>) {
                val nombre = when (id) {
                    ID_QOBUZ -> "Qobuz"
                    ID_LOSSLESS -> "Lossless FLAC"
                    ID_JIOSAAVN -> "JioSaavn"
                    ID_ARCHIVE -> "Internet Archive"
                    else -> "Jamendo"
                }
                val motivo = resultado.second.lowercase(Locale.ROOT)
                val estado = resultado.first?.resumen ?: when {
                    "cabecera" in motivo -> "FLAC sin verificar"
                    "coincidencia estricta" in motivo -> "título, créditos o duración incompatibles"
                    "timeout" in motivo || "tiempo" in motivo -> "tiempo agotado"
                    "http" in motivo -> "error del servicio"
                    "sin resultado" in motivo || "sin flac" in motivo -> "sin coincidencia"
                    else -> "sin audio verificable"
                }
                val ms = android.os.SystemClock.elapsedRealtime() - inicio
                motivos += "$nombre · $estado · $ms ms"
            }
            when (id) {
                ID_ARCHIVE -> {
                    val res = buscarInternetArchive(titulo, artista, durSeg)
                    anotar(res)
                    if (res.first != null) {
                        registrarResultado(ID_ARCHIVE, true)
                        return res.first to motivos.joinToString("\n")
                    }
                }
                ID_JAMENDO -> {
                    val cid = jamendoClientId(ctx)
                    if (cid.isBlank()) {
                        motivos += "Jamendo sin clave propia"
                        continue
                    }
                    val res = buscarJamendo(cid, titulo, artista, durSeg)
                    anotar(res)
                    if (res.first != null) {
                        registrarResultado(ID_JAMENDO, true)
                        return res.first to motivos.joinToString("\n")
                    }
                }
                ID_WEBDAV -> {
                    // Solo si el usuario configuró servidor HTTPS personal.
                    val url = prefs(ctx).getString(KEY_WEBDAV_URL, "").orEmpty().trim()
                    if (url.startsWith("https://")) {
                        motivos += "WebDAV sin coincidencia automática"
                    }
                }
                ID_QOBUZ, ID_LOSSLESS -> {
                    val res = MotorExtensiones.consultar(ctx, id, titulo, artista, durSeg)
                    anotar(res)
                    if (res.first != null) {
                        registrarResultado(id, true)
                        return res.first to motivos.joinToString("\n")
                    }
                }
                ID_JIOSAAVN -> {
                    val res = JioSaavnSop.buscarCoincidencia(titulo, artista, durSeg)
                    anotar(res)
                    if (res.first != null) {
                        registrarResultado(ID_JIOSAAVN, true)
                        return res.first to motivos.joinToString("\n")
                    }
                }
            }
        }
        val resumen = if (motivos.isEmpty()) {
            "Sin fuentes FLAC activas para este catálogo"
        } else {
            motivos.joinToString("\n")
        }
        return null to resumen
    }

    private fun buscarInternetArchive(titulo: String, artista: String, durSeg: Long): Pair<FlujoVerificado?, String> {
        val tClean = norm(titulo)
        val aClean = norm(artista.removeSuffix(" - Topic").removeSuffix("VEVO"))
        if (tClean.length < 2) return null to "Internet Archive: título inválido"
        val q = if (aClean.length >= 2) {
            "mediatype:(audio) AND format:(Flac) AND title:(\"$tClean\") AND (creator:(\"$aClean\") OR title:(\"$aClean\"))"
        } else {
            "mediatype:(audio) AND format:(Flac) AND title:(\"$tClean\")"
        }
        val searchUrl = "https://archive.org/advancedsearch.php?q=${URLEncoder.encode(q, "UTF-8")}&fl[]=identifier,title,creator&rows=5&output=json"
        return try {
            val req = Request.Builder().url(searchUrl).header("User-Agent", "SOP-Open/4.0").build()
            val docs = VerificadorFlujo.httpSeguro.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    registrarResultado(ID_ARCHIVE, false)
                    return null to "Internet Archive respondió HTTP ${resp.code}"
                }
                val root = JSONObject(resp.body?.string().orEmpty())
                root.optJSONObject("response")?.optJSONArray("docs") ?: JSONArray()
            }
            if (docs.length() == 0) return null to "Internet Archive: sin FLAC para esta canción"
            for (i in 0 until minOf(docs.length(), 4)) {
                val doc = docs.optJSONObject(i) ?: continue
                val identifier = doc.optString("identifier").takeIf { it.isNotBlank() } ?: continue
                val creator = doc.opt("creator")?.toString().orEmpty()
                val docTitle = doc.optString("title")
                val verif = buscarArchivoFlacEnItem(identifier, docTitle, creator, titulo, artista, durSeg)
                if (verif != null) return verif to "OK"
            }
            null to "Internet Archive: coincidencias sin FLAC válido o duración distinta"
        } catch (_: Throwable) {
            registrarResultado(ID_ARCHIVE, false)
            null to "Internet Archive: error de red"
        }
    }

    private fun buscarArchivoFlacEnItem(
        identifier: String,
        docTitle: String,
        docCreator: String,
        tituloBuscado: String,
        artistaBuscado: String,
        durSeg: Long
    ): FlujoVerificado? {
        val metaUrl = "https://archive.org/metadata/${Uri.encode(identifier)}/files"
        val req = Request.Builder().url(metaUrl).header("User-Agent", "SOP-Open/4.0").build()
        val files = VerificadorFlujo.httpSeguro.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return null
            JSONObject(resp.body?.string().orEmpty()).optJSONArray("result") ?: return null
        }
        var intentos = 0
        for (i in 0 until files.length()) {
            if (intentos >= 2) break
            val f = files.optJSONObject(i) ?: continue
            val name = f.optString("name")
            val format = f.optString("format").lowercase(Locale.ROOT)
            if (!format.contains("flac") && !name.endsWith(".flac", true)) continue
            val fTitle = f.optString("title").ifBlank { name.substringBeforeLast('.') }
            val fArtist = f.optString("artist").ifBlank { f.optString("creator").ifBlank { docCreator } }
            val fDur = f.optString("length").toDoubleOrNull()?.toLong()
            if (!coincidePista(tituloBuscado, artistaBuscado, durSeg, fTitle, fArtist, fDur)) {
                continue
            }
            intentos++
            val streamUrl = "https://archive.org/download/${Uri.encode(identifier)}/${Uri.encode(name, "/")}"
            val verif = VerificadorFlujo.probar(streamUrl, ID_ARCHIVE, "Internet Archive", durSeg, toleranciaSeg = 3L)
            if (verif != null) return verif
        }
        return null
    }

    private fun buscarJamendo(
        clientId: String,
        titulo: String,
        artista: String,
        durSeg: Long
    ): Pair<FlujoVerificado?, String> {
        val tClean = norm(titulo)
        val aClean = norm(artista.removeSuffix(" - Topic").removeSuffix("VEVO"))
        if (tClean.length < 2) return null to "Jamendo: título inválido"
        val url = buildString {
            append("https://api.jamendo.com/v3.0/tracks/?client_id=").append(URLEncoder.encode(clientId, "UTF-8"))
            append("&format=json&audioformat=flac&limit=5&namesearch=").append(URLEncoder.encode(tClean, "UTF-8"))
            if (aClean.length >= 2) append("&artist_name=").append(URLEncoder.encode(aClean, "UTF-8"))
        }
        return try {
            val req = Request.Builder().url(url).header("User-Agent", "SOP-Open/4.0").build()
            val results = VerificadorFlujo.httpSeguro.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    registrarResultado(ID_JAMENDO, false)
                    return null to "Jamendo respondió HTTP ${resp.code}"
                }
                JSONObject(resp.body?.string().orEmpty()).optJSONArray("results") ?: JSONArray()
            }
            if (results.length() == 0) return null to "Jamendo: sin FLAC para esta canción"
            for (i in 0 until minOf(results.length(), 4)) {
                val obj = results.optJSONObject(i) ?: continue
                val name = obj.optString("name")
                val artistName = obj.optString("artist_name")
                val dur = obj.optLong("duration", -1L).takeIf { it > 0L }
                val streamUrl = obj.optString("audiodl").ifBlank { obj.optString("audio") }
                if (streamUrl.isBlank() || !streamUrl.startsWith("https://")) continue
                if (!coincidePista(titulo, artista, durSeg, name, artistName, dur)) continue
                val verif = VerificadorFlujo.probar(streamUrl, ID_JAMENDO, "Jamendo", durSeg, toleranciaSeg = 3L)
                if (verif != null) return verif to "OK"
            }
            null to "Jamendo: coincidencias sin FLAC válido"
        } catch (_: Throwable) {
            registrarResultado(ID_JAMENDO, false)
            null to "Jamendo: error de red"
        }
    }
}
