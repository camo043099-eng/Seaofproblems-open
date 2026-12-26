package app.seaofproblems

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.text.Normalizer
import java.util.concurrent.TimeUnit

/**
 * Filtros reales dentro de canales (Lo más reciente, Popularidad, Más reproducciones y Videos antiguos)
 * consultando los chips/continuaciones de YouTube en `/youtubei/v1/browse` para el catálogo completo del canal,
 * tanto para celular como para TV (ambas ediciones PRO y AVANZADO).
 */
object CanalFiltros {

    data class Resultado(
        val items: List<ItemLista>,
        val tokensPorOrden: Map<String, String>,
        val continuacion: String?
    )

    private const val URL_BROWSE = "https://www.youtube.com/youtubei/v1/browse?prettyPrint=false"
    private const val UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/136.0.0.0 Safari/537.36"
    private val JSON_MIME = "application/json; charset=utf-8".toMediaType()

    private val http: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .build()
    }

    private fun contexto(): JSONObject = JSONObject().put(
        "client",
        JSONObject()
            .put("clientName", "WEB")
            .put("clientVersion", "2.20261125.01.00")
            .put("hl", "es")
            .put("gl", "CO")
    )

    private fun postBrowse(cuerpo: JSONObject): JSONObject? = try {
        val req = Request.Builder()
            .url(URL_BROWSE)
            .header("User-Agent", UA)
            .header("Origin", "https://www.youtube.com")
            .post(cuerpo.toString().toRequestBody(JSON_MIME))
            .build()
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) null
            else resp.body?.string()?.takeIf { it.isNotBlank() }?.let { JSONObject(it) }
        }
    } catch (_: Throwable) {
        null
    }

    /** Params estándar de pestañas del canal si no se descubren desde la raíz del canal. */
    private fun paramsDefectoTab(tab: String): String = when (tab) {
        "shorts" -> "EgZzaG9ydHPyBgUKA5oBAA%3D%3D"
        "livestreams" -> "EgdzdHJlYW1z8gYECgJ6AA%3D%3D"
        else -> "EgZ2aWRlb3PyBgQKAjoA"
    }

    /** Carga la pestaña del canal (y sus tokens reales de Recientes / Populares / Más antiguos) o pagina/filtra por token. */
    fun cargarTab(
        canalId: String,
        canalNombre: String,
        canalUrl: String,
        tab: String,
        orden: String
    ): Resultado? {
        if (!canalId.startsWith("UC")) return null
        val paramsTab = descubrirParamsTab(canalId, tab) ?: paramsDefectoTab(tab)
        val raiz = postBrowse(
            JSONObject()
                .put("context", contexto())
                .put("browseId", canalId)
                .put("params", java.net.URLDecoder.decode(paramsTab, "UTF-8"))
        ) ?: return null
        val inicial = parsearRespuesta(raiz, canalNombre, canalUrl, esShortTab = tab == "shorts")
        if (orden == "recientes" || inicial.tokensPorOrden.isEmpty()) return inicial
        val claveChip = if (orden == "antiguos") "antiguos" else "populares"
        val token = inicial.tokensPorOrden[claveChip] ?: return inicial
        val filtrado = cargarContinuacion(token, canalNombre, canalUrl, esShortTab = tab == "shorts")
        return filtrado?.copy(tokensPorOrden = inicial.tokensPorOrden) ?: inicial
    }

    fun cargarContinuacion(
        token: String,
        canalNombre: String,
        canalUrl: String,
        esShortTab: Boolean
    ): Resultado? {
        if (token.isBlank()) return null
        val j = postBrowse(JSONObject().put("context", contexto()).put("continuation", token)) ?: return null
        return parsearRespuesta(j, canalNombre, canalUrl, esShortTab)
    }

    private fun descubrirParamsTab(canalId: String, tabObjetivo: String): String? {
        val raiz = postBrowse(JSONObject().put("context", contexto()).put("browseId", canalId)) ?: return null
        val tabs = raiz.optJSONObject("contents")?.optJSONObject("twoColumnBrowseResultsRenderer")?.optJSONArray("tabs")
            ?: return null
        for (i in 0 until tabs.length()) {
            val tr = tabs.optJSONObject(i)?.optJSONObject("tabRenderer") ?: continue
            val t = norm(tr.optString("title"))
            val url = tr.optJSONObject("endpoint")?.optJSONObject("commandMetadata")?.optJSONObject("webCommandMetadata")?.optString("url").orEmpty()
            val coincide = when (tabObjetivo) {
                "shorts" -> url.endsWith("/shorts") || t.contains("short")
                "livestreams" -> url.endsWith("/streams") || t.contains("directo") || t.contains("live")
                else -> url.endsWith("/videos") || t == "videos" || t == "vdeos"
            }
            if (coincide) {
                tr.optJSONObject("endpoint")?.optJSONObject("browseEndpoint")?.optString("params")
                    ?.takeIf { it.isNotBlank() }?.let { return it }
            }
        }
        return null
    }

    internal fun parsearRespuesta(
        j: JSONObject,
        canalNombre: String,
        canalUrl: String,
        esShortTab: Boolean
    ): Resultado {
        val tokens = LinkedHashMap<String, String>()
        val items = ArrayList<ItemLista>()
        var continuacion: String? = null

        recorrer(j) { k, v ->
            when (k) {
                "chipCloudChipRenderer" -> if (v is JSONObject) {
                    val texto = norm(textoDe(v.optJSONObject("text")))
                    val tok = v.optJSONObject("navigationEndpoint")?.optJSONObject("continuationCommand")?.optString("token")
                        ?.takeIf { it.isNotBlank() }
                    registrarChip(texto, tok, tokens)
                }
                "chipViewModel" -> if (v is JSONObject) {
                    val texto = norm(textoDeCualquiera(v.opt("text")).ifBlank { textoDeCualquiera(v.opt("displayName")) })
                    val cmd = v.optJSONObject("tapCommand")?.optJSONObject("innertubeCommand")
                        ?: v.optJSONObject("navigationEndpoint")
                    val tok = cmd?.optJSONObject("continuationCommand")?.optString("token")?.takeIf { it.isNotBlank() }
                    registrarChip(texto, tok, tokens)
                }
                "lockupViewModel" -> if (v is JSONObject && v.optString("contentType") == "LOCKUP_CONTENT_TYPE_VIDEO") {
                    parsearLockupVideo(v, canalNombre, canalUrl, esShortTab)?.let { items += it }
                }
                "videoRenderer" -> if (v is JSONObject) {
                    parsearVideoRenderer(v, canalNombre, canalUrl, esShortTab)?.let { items += it }
                }
                "shortsLockupViewModel" -> if (v is JSONObject) {
                    parsearShortLockup(v, canalNombre, canalUrl)?.let { items += it }
                }
                "reelItemRenderer" -> if (v is JSONObject) {
                    parsearReelItem(v, canalNombre, canalUrl)?.let { items += it }
                }
                "continuationItemRenderer" -> if (v is JSONObject && continuacion == null) {
                    continuacion = v.optJSONObject("continuationEndpoint")
                        ?.optJSONObject("continuationCommand")?.optString("token")?.takeIf { it.isNotBlank() }
                }
            }
        }

        return Resultado(items.distinctBy { it.url }, tokens, continuacion)
    }

    private fun registrarChip(texto: String, tok: String?, tokens: MutableMap<String, String>) {
        if (tok == null || texto.isBlank()) return
        when {
            texto.contains("antigu") || texto.contains("oldest") -> tokens["antiguos"] = tok
            texto.contains("popular") -> tokens["populares"] = tok
            texto.contains("recient") || texto.contains("latest") || texto.contains("nuevo") -> tokens["recientes"] = tok
        }
    }

    private fun parsearLockupVideo(v: JSONObject, canalNombre: String, canalUrl: String, esShortTab: Boolean): ItemLista? {
        val id = v.optString("contentId").takeIf { it.length == 11 } ?: return null
        val md = v.optJSONObject("metadata")?.optJSONObject("lockupMetadataViewModel") ?: return null
        val titulo = textoDe(md.optJSONObject("title")).ifBlank { return null }
        val rows = md.optJSONObject("metadata")?.optJSONObject("contentMetadataViewModel")?.optJSONArray("metadataRows")
        var vistas = -1L
        var fechaTxt: String? = null
        if (rows != null) {
            for (r in 0 until rows.length()) {
                val parts = rows.optJSONObject(r)?.optJSONArray("metadataParts") ?: continue
                for (p in 0 until parts.length()) {
                    val tx = textoDe(parts.optJSONObject(p)?.optJSONObject("text")).trim()
                    if (tx.isBlank()) continue
                    val txLow = tx.lowercase()
                    if (vistas < 0L && (txLow.contains("vista") || txLow.contains("visualiz") || txLow.contains("view") || Regex("^\\d+(?:[.,]\\d+)?\\s*(?:k|m|b|mil)?$", RegexOption.IGNORE_CASE).matches(txLow))) {
                        val vNum = parsearVistas(tx)
                        if (vNum >= 0L) vistas = vNum
                    } else if (fechaTxt == null && Regex("\\d+\\s*(?:segundo|minuto|hora|d[ií]a|semana|mes|a[nñ]o|second|minute|hour|day|week|month|year)", RegexOption.IGNORE_CASE).containsMatchIn(tx)) {
                        fechaTxt = tx
                    }
                }
            }
        }
        var durTxt = ""
        var directo = false
        val img = v.optJSONObject("contentImage")
        recorrer(img) { k, x ->
            if ((k == "thumbnailOverlayBadgeViewModel" || k == "thumbnailBadgeViewModel") && x is JSONObject) {
                val t = x.optString("text").trim()
                val st = x.optString("badgeStyle")
                if (st.contains("LIVE", true) || t.equals("EN VIVO", true) || t.equals("LIVE", true)) directo = true
                else if (durTxt.isBlank() && Regex("^\\d+(?::\\d{2}){1,2}$").matches(t)) durTxt = t
            }
        }
        val sources = img?.optJSONObject("thumbnailViewModel")?.optJSONObject("image")?.optJSONArray("sources")
        val mini = mejorFuente(sources) ?: "https://i.ytimg.com/vi/$id/hqdefault.jpg"
        val esShort = esShortTab || v.toString().contains("/shorts/")
        return ItemLista(
            titulo = titulo,
            canal = canalNombre.ifBlank { null },
            duracionSeg = if (directo) 0L else duracionDe(durTxt),
            miniaturaUrl = mini,
            url = if (esShort) "https://www.youtube.com/shorts/$id" else "https://www.youtube.com/watch?v=$id",
            vistas = vistas,
            fechaTexto = fechaTxt,
            esDirecto = directo,
            fechaMs = fechaAprox(fechaTxt),
            canalUrl = canalUrl.ifBlank { null },
            esShortMarca = esShort
        )
    }

    private fun textoDeCualquiera(n: Any?): String = when (n) {
        is String -> n
        is JSONObject -> textoDe(n)
        else -> ""
    }

    private fun parsearVideoRenderer(v: JSONObject, canalNombre: String, canalUrl: String, esShortTab: Boolean): ItemLista? {
        val id = v.optString("videoId").takeIf { it.length == 11 } ?: return null
        val titulo = textoDe(v.optJSONObject("title")).ifBlank { return null }
        val dur = duracionDe(textoDe(v.optJSONObject("lengthText")))
        val fechaTxt = textoDe(v.optJSONObject("publishedTimeText")).takeIf { it.isNotBlank() }
        val vistasTxt = textoDe(v.optJSONObject("viewCountText")).ifBlank { textoDe(v.optJSONObject("shortViewCountText")) }
        val vistas = parsearVistas(vistasTxt)
        val mini = mejorMiniatura(v.optJSONObject("thumbnail")) ?: "https://i.ytimg.com/vi/$id/hqdefault.jpg"
        val directo = v.has("upcomingEventData") || textoDe(v.optJSONObject("lengthText")).equals("EN VIVO", true)
        val esShort = esShortTab || v.optJSONObject("navigationEndpoint")?.optJSONObject("reelWatchEndpoint") != null
        val url = if (esShort) "https://www.youtube.com/shorts/$id" else "https://www.youtube.com/watch?v=$id"
        return ItemLista(
            titulo = titulo,
            canal = canalNombre.ifBlank { null },
            duracionSeg = if (directo) 0L else dur,
            miniaturaUrl = mini,
            url = url,
            vistas = vistas,
            fechaTexto = fechaTxt,
            esDirecto = directo,
            fechaMs = fechaAprox(fechaTxt),
            canalUrl = canalUrl.ifBlank { null },
            esShortMarca = esShort
        )
    }

    private fun parsearShortLockup(v: JSONObject, canalNombre: String, canalUrl: String): ItemLista? {
        val id = v.optJSONObject("onTap")?.optJSONObject("innertubeCommand")?.optJSONObject("reelWatchEndpoint")
            ?.optString("videoId")?.takeIf { it.length == 11 } ?: return null
        val md = v.optJSONObject("overlayMetadata")
        val titulo = md?.optJSONObject("primaryText")?.optString("content")?.takeIf { it.isNotBlank() } ?: return null
        val vistasTxt = md.optJSONObject("secondaryText")?.optString("content")
        val sources = v.optJSONObject("thumbnailViewModel")?.optJSONObject("thumbnailViewModel")
            ?.optJSONObject("image")?.optJSONArray("sources")
        val mini = mejorFuente(sources) ?: "https://i.ytimg.com/vi/$id/hqdefault.jpg"
        return ItemLista(
            titulo = titulo,
            canal = canalNombre.ifBlank { null },
            duracionSeg = 0L,
            miniaturaUrl = mini,
            url = "https://www.youtube.com/shorts/$id",
            vistas = parsearVistas(vistasTxt),
            canalUrl = canalUrl.ifBlank { null },
            esShortMarca = true
        )
    }

    private fun parsearReelItem(v: JSONObject, canalNombre: String, canalUrl: String): ItemLista? {
        val id = v.optString("videoId").takeIf { it.length == 11 } ?: return null
        val titulo = textoDe(v.optJSONObject("headline")).ifBlank { return null }
        val vistasTxt = textoDe(v.optJSONObject("viewCountText"))
        val mini = mejorMiniatura(v.optJSONObject("thumbnail")) ?: "https://i.ytimg.com/vi/$id/hqdefault.jpg"
        return ItemLista(
            titulo = titulo,
            canal = canalNombre.ifBlank { null },
            duracionSeg = 0L,
            miniaturaUrl = mini,
            url = "https://www.youtube.com/shorts/$id",
            vistas = parsearVistas(vistasTxt),
            canalUrl = canalUrl.ifBlank { null },
            esShortMarca = true
        )
    }

    /** Convierte cadenas como «1,4 M de vistas», «320 K visualizaciones», «1.2M views» o «45.231 vistas» a número de vistas. */
    internal fun parsearVistas(texto: String?): Long {
        if (texto.isNullOrBlank()) return -1L
        val l = texto.lowercase().replace('\u00A0', ' ').trim()
        if (l.contains("sin visualiz") || l.contains("no views")) return 0L
        val m = Regex("""(\d+(?:[.,]\d+)?)\s*(k|m|b|mil|mill[oó]n(?:es)?)?""", RegexOption.IGNORE_CASE).find(l) ?: return -1L
        val numRaw = m.groupValues[1]
        val sufijo = m.groupValues[2].lowercase()
        return if (sufijo.isEmpty()) {
            numRaw.replace(".", "").replace(",", "").toLongOrNull() ?: -1L
        } else {
            val base = numRaw.replace(',', '.').toDoubleOrNull() ?: return -1L
            val mult = when {
                sufijo == "k" || sufijo == "mil" -> 1_000.0
                sufijo == "m" || sufijo.startsWith("mill") -> 1_000_000.0
                sufijo == "b" -> 1_000_000_000.0
                else -> 1.0
            }
            (base * mult).toLong()
        }
    }

    private fun duracionDe(s: String?): Long {
        if (s.isNullOrBlank()) return 0L
        val p = s.trim().split(':').mapNotNull { it.toLongOrNull() }
        return when (p.size) {
            2 -> p[0] * 60 + p[1]
            3 -> p[0] * 3600 + p[1] * 60 + p[2]
            else -> 0L
        }
    }

    private fun fechaAprox(t: String?): Long {
        if (t.isNullOrBlank()) return 0L
        val m = Regex("""(\d+)\s*(segundo|minuto|hora|d[ií]a|semana|mes|a[nñ]o|second|minute|hour|day|week|month|year)""", RegexOption.IGNORE_CASE).find(t) ?: return 0L
        val n = m.groupValues[1].toLong()
        val u = m.groupValues[2].lowercase()
        val seg = when {
            u.startsWith("seg") || u.startsWith("sec") -> 1L
            u.startsWith("min") -> 60L
            u.startsWith("hor") || u.startsWith("hou") -> 3600L
            u.startsWith("d") -> 86_400L
            u.startsWith("sem") || u.startsWith("wee") -> 7 * 86_400L
            u.startsWith("mes") || u.startsWith("mon") -> 30 * 86_400L
            else -> 365 * 86_400L
        }
        return System.currentTimeMillis() - n * seg * 1000
    }

    private fun textoDe(o: JSONObject?): String {
        if (o == null) return ""
        o.optString("simpleText").takeIf { it.isNotBlank() }?.let { return it }
        o.optString("content").takeIf { it.isNotBlank() }?.let { return it }
        val runs = o.optJSONArray("runs") ?: return ""
        val sb = StringBuilder()
        for (i in 0 until runs.length()) sb.append(runs.optJSONObject(i)?.optString("text").orEmpty())
        return sb.toString()
    }

    private fun mejorMiniatura(t: JSONObject?): String? = mejorFuente(t?.optJSONArray("thumbnails"))

    private fun mejorFuente(arr: JSONArray?): String? {
        if (arr == null || arr.length() == 0) return null
        var bestUrl: String? = null
        var bestW = -1
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val u = o.optString("url").takeIf { it.isNotBlank() } ?: continue
            val w = o.optInt("width", 0)
            if (w >= bestW) { bestW = w; bestUrl = u }
        }
        return bestUrl
    }

    private fun norm(s: String): String = Normalizer.normalize(s, Normalizer.Form.NFD)
        .replace(Regex("\\p{Mn}+"), "").lowercase().trim()

    private fun recorrer(n: Any?, vis: (String, Any) -> Unit) {
        when (n) {
            is JSONObject -> {
                val ks = n.keys()
                while (ks.hasNext()) {
                    val k = ks.next()
                    val v = n.opt(k) ?: continue
                    vis(k, v)
                    if (v is JSONObject || v is JSONArray) recorrer(v, vis)
                }
            }
            is JSONArray -> for (i in 0 until n.length()) {
                val v = n.opt(i) ?: continue
                if (v is JSONObject || v is JSONArray) recorrer(v, vis)
            }
        }
    }
}
