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
import kotlin.math.abs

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

    private val ORDEN_DEFECTO = listOf(ID_WEBDAV, ID_ARCHIVE, ID_JAMENDO, ID_QOBUZ, ID_LOSSLESS, ID_JIOSAAVN, ID_YT_MUSIC)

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
        val guardada = raw.split(',').map { it.trim() }.filter { it in ORDEN_DEFECTO }.distinct()
        return (guardada + ORDEN_DEFECTO.filterNot { it in guardada }).ifEmpty { ORDEN_DEFECTO }
    }

    fun fijarOrden(ctx: Context, nuevo: List<String>) {
        val limpio = (nuevo.filter { it in ORDEN_DEFECTO }.distinct() + ORDEN_DEFECTO.filterNot { it in nuevo })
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
                    id, "WebDAV personal", enExp && davUrl, enExp && davUrl && !cuar,
                    when {
                        !enExp -> "Desactivada en experimento"
                        !davUrl -> "Sin servidor HTTPS configurado"
                        cuar -> "En cuarentena temporal por fallos"
                        else -> "Activa · Tu biblioteca personal HTTPS"
                    },
                    s?.fallos ?: 0, s?.hastaMs ?: 0L
                )
                ID_QOBUZ -> EstadoFuenteInterna(
                    ID_QOBUZ, "Qobuz (experimento)", enExp, false,
                    if (enExp) "En experimento: sin proveedor propio ni proxy verificado" else "No incluida: depende de proxy de tercero sin licencia",
                    s?.fallos ?: 0, s?.hastaMs ?: 0L
                )
                ID_LOSSLESS -> EstadoFuenteInterna(
                    ID_LOSSLESS, "Lossless FLAC (experimento)", enExp, false,
                    if (enExp) "En experimento: sin mirrors verificados todavía" else "No incluida: comodín hosts \"*\" y proxies no verificados",
                    s?.fallos ?: 0, s?.hastaMs ?: 0L
                )
                ID_JIOSAAVN -> EstadoFuenteInterna(
                    ID_JIOSAAVN, "JioSaavn (experimento)", enExp, false,
                    if (enExp) "En experimento: solo AAC pendiente de reemplazo propio" else "No incluida: solo AAC (no FLAC) y descifrado no autorizado",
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
            .replace(Regex("\\([^)]*\\)|\\[[^]]*]"), " ")
            .replace(Regex("\\b(official|video|audio|lyrics|lyric|remastered|remaster|hd|4k|mv|feat|ft)\\b"), " ")
            .replace(Regex("[^\\p{L}\\p{N}]+"), " ")
            .trim()

    internal fun coincidePista(
        tituloBuscado: String,
        artistaBuscado: String,
        durBuscadaSeg: Long,
        candTitulo: String,
        candArtista: String,
        candDurSeg: Long?
    ): Boolean {
        val tb = norm(tituloBuscado)
        val tc = norm(candTitulo)
        if (tb.length < 2 || tc.length < 2) return false
        val tituloOk = tc == tb || tc.contains(tb) || (tb.contains(tc) && tc.length >= (tb.length * 0.65).toInt())
        if (!tituloOk) return false
        val ab = norm(artistaBuscado.removeSuffix(" - Topic").removeSuffix("VEVO"))
        val ac = norm(candArtista)
        if (ab.length >= 2 && ac.isNotBlank()) {
            val tokens = ab.split(' ').filter { it.length >= 2 }
            val artistaOk = ac.contains(ab) || ab.contains(ac) || tokens.any { ac.contains(it) }
            if (!artistaOk) return false
        }
        if (durBuscadaSeg > 0L && candDurSeg != null && candDurSeg > 0L) {
            if (abs(durBuscadaSeg - candDurSeg) > 10L) return false
        }
        return true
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
            when (id) {
                ID_ARCHIVE -> {
                    val res = buscarInternetArchive(titulo, artista, durSeg)
                    if (res.first != null) {
                        registrarResultado(ID_ARCHIVE, true)
                        return res.first to "FLAC verificado desde Internet Archive"
                    }
                    motivos += res.second
                }
                ID_JAMENDO -> {
                    val cid = jamendoClientId(ctx)
                    if (cid.isBlank()) {
                        motivos += "Jamendo sin clave propia"
                        continue
                    }
                    val res = buscarJamendo(cid, titulo, artista, durSeg)
                    if (res.first != null) {
                        registrarResultado(ID_JAMENDO, true)
                        return res.first to "FLAC verificado desde Jamendo"
                    }
                    motivos += res.second
                }
                ID_WEBDAV -> {
                    // Solo si el usuario configuró servidor HTTPS personal.
                    val url = prefs(ctx).getString(KEY_WEBDAV_URL, "").orEmpty().trim()
                    if (url.startsWith("https://")) {
                        motivos += "WebDAV sin coincidencia automática"
                    }
                }
                ID_QOBUZ, ID_LOSSLESS, ID_JIOSAAVN -> {
                    motivos += "$id pendiente de adaptador propio verificado"
                }
            }
        }
        val resumen = if (motivos.isEmpty()) {
            "Sin fuentes FLAC activas para este catálogo"
        } else {
            "Sin FLAC legal coincidente (${motivos.joinToString(" · ")})"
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
            if (!coincidePista(tituloBuscado, artistaBuscado, durSeg, fTitle, fArtist.ifBlank { docTitle }, fDur)) {
                continue
            }
            intentos++
            val streamUrl = "https://archive.org/download/${Uri.encode(identifier)}/${Uri.encode(name, "/")}"
            val verif = VerificadorFlujo.probar(streamUrl, ID_ARCHIVE, "Internet Archive", durSeg)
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
                val verif = VerificadorFlujo.probar(streamUrl, ID_JAMENDO, "Jamendo", durSeg)
                if (verif != null) return verif to "OK"
            }
            null to "Jamendo: coincidencias sin FLAC válido"
        } catch (_: Throwable) {
            registrarResultado(ID_JAMENDO, false)
            null to "Jamendo: error de red"
        }
    }
}
