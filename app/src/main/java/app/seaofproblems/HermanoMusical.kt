package app.seaofproblems

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/** La otra cara de una cancion: su video oficial (cuando suena como pista de audio) o su cancion (cuando suena como video).
 *  Sin cuenta no se puede pedir el «hermano» directo, asi que se busca en el catalogo musical por titulo + artista y solo
 *  se acepta una coincidencia EXACTA de ambos; si no la hay, no hay otra cara y no se ofrece el cambio. */
object HermanoMusical {
    class Par(val id: String, val titulo: String, val artista: String, val duracionSeg: Long) {
        val url get() = "https://www.youtube.com/watch?v=$id"
        val miniatura get() = "https://i.ytimg.com/vi/$id/hqdefault.jpg"
    }

    private val http = OkHttpClient.Builder().connectTimeout(12, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).build()
    private const val UA = "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"
    private const val FILTRO_VIDEOS = "EgWKAQIQAWoKEAkQBRAKEAMQBA=="
    internal const val FILTRO_CANCIONES = "EgWKAQIIAWoKEAkQBRAKEAMQBA=="

    fun limpio(t: String): String = t.lowercase()
        .replace(Regex("[(\\[].*?[)\\]]"), " ")
        .replace(Regex("[^\\p{L}\\p{N} ]"), " ")
        .replace(Regex("\\s+"), " ").trim()

    /** «Skillet - Topic» → «Skillet»; «Skillet - Monster (Official Video)» → titulo sin el artista delante. */
    fun artistaDe(canal: String?): String = (canal ?: "").replace(Regex("(?i)\\s*-\\s*(topic|tema)\\s*$"), "").replace(Regex("(?i)vevo$"), "").trim()

    fun tituloDe(titulo: String, artista: String): String {
        var t = titulo.trim()
        val a = artista.trim()
        if (a.isNotEmpty()) {
            val m = Regex("^" + Regex.escape(a) + "\\s*[-\u2013\u2014:|]\\s*", RegexOption.IGNORE_CASE).find(t)
            if (m != null) t = t.substring(m.range.last + 1)
        }
        return t.replace(Regex("(?i)\\s*[\\[(]?\\s*(official\\s*(music\\s*)?video|video\\s*oficial|videoclip|official\\s*audio|audio\\s*oficial)\\s*[\\])]?\\s*$"), "").trim()
    }

    private fun llamar(cuerpo: JSONObject): JSONObject? = try {
        cuerpo.put("context", JSONObject().put("client", JSONObject().put("clientName", "WEB_REMIX").put("clientVersion", "1.20250310.01.00").put("hl", "es-419").put("gl", "CO")))
        val req = Request.Builder().url("https://music.youtube.com/youtubei/v1/search?prettyPrint=false").header("User-Agent", UA)
            .header("Origin", "https://music.youtube.com").post(cuerpo.toString().toRequestBody("application/json".toMediaType())).build()
        http.newCall(req).execute().use { r -> if (!r.isSuccessful) null else JSONObject(r.body?.string() ?: return@use null) }
    } catch (_: Throwable) { null }

    private fun recorrer(n: Any?, f: (JSONObject) -> Unit) {
        when (n) {
            is JSONObject -> { n.optJSONObject("musicResponsiveListItemRenderer")?.let(f); for (k in n.keys()) recorrer(n.opt(k), f) }
            is JSONArray -> for (i in 0 until n.length()) recorrer(n.opt(i), f)
        }
    }

    private fun textoCol(r: JSONObject, i: Int): String {
        val runs = r.optJSONArray("flexColumns")?.optJSONObject(i)?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")
            ?.optJSONObject("text")?.optJSONArray("runs") ?: return ""
        return (0 until runs.length()).joinToString("") { runs.optJSONObject(it)?.optString("text") ?: "" }
    }

    private fun segundos(s: String): Long {
        val p = s.trim().split(":").mapNotNull { it.toLongOrNull() }
        return if (p.size in 2..3 && p.size == s.trim().split(":").size) p.fold(0L) { a, b -> a * 60 + b } else 0L
    }

    /** null = no se pudo consultar (sin red); lista vacia = consultado y sin coincidencia exacta. */
    private fun buscar(titulo: String, artista: String, duracionSeg: Long, filtro: String, mismoTitulo: Boolean): List<Par>? {
        val j = llamar(JSONObject().put("query", "$titulo $artista".trim()).put("params", filtro)) ?: return null
        val tl = limpio(titulo); val al = limpio(artista)
        val out = ArrayList<Par>()
        recorrer(j) { r ->
            val id = r.optJSONObject("playlistItemData")?.optString("videoId").orEmpty()
            if (id.length != 11) return@recorrer
            val nombre = textoCol(r, 0)
            val partes = textoCol(r, 1).split("\u2022").map { it.trim() }.filter { it.isNotEmpty() }
            if (limpio(nombre) != tl) return@recorrer
            if (al.isEmpty() || partes.none { limpio(it) == al }) return@recorrer
            val dur = partes.map { segundos(it) }.lastOrNull { it > 0 } ?: 0L
            if (duracionSeg > 0 && dur > 0 && Math.abs(dur - duracionSeg) > 45) return@recorrer
            out.add(Par(id, nombre, artista, dur))
        }
        return out
    }

    /** Video oficial de la cancion (primer resultado con titulo y artista exactos). null = sin red; Par? vacio = no tiene. */
    fun videoDe(titulo: String, artista: String, duracionSeg: Long): Resultado {
        val l = buscar(titulo, artista, duracionSeg, FILTRO_VIDEOS, true) ?: return Resultado(false, null)
        return Resultado(true, l.firstOrNull())
    }

    /** Version de audio (la cancion) de un video. */
    fun cancionDe(titulo: String, artista: String, duracionSeg: Long): Resultado {
        val l = buscar(titulo, artista, duracionSeg, FILTRO_CANCIONES, true) ?: return Resultado(false, null)
        return Resultado(true, l.firstOrNull())
    }

    class Resultado(val consultado: Boolean, val par: Par?)
}
