package app.seaofproblems

import app.seaofproblems.data.Http
import okhttp3.Request
import org.json.JSONObject
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import java.text.Normalizer
import kotlin.math.abs

/**
 * Parte 38 — enlaces de Spotify SIN cuenta, SIN llave y SIN audio de Spotify (referencia: downtify spotify.py / providers.py find_match /
 * file_naming.py). Solo se leen los metadatos PÚBLICOS de https://open.spotify.com/embed/<tipo>/<id> (nombre, artistas, duración, portada)
 * y cada pista se empareja con YouTube por título normalizado y duración. No hay búsqueda por texto en Spotify.
 * El «embed» sin sesión entrega como máximo 100 pistas por lista; el resto queda fuera y se avisa.
 */
object Spotify {
    class Pista(val id: String, val titulo: String, val artistas: String, val duracionMs: Long, var portada: String?) {
        val principal: String get() = artistas.substringBefore(",").trim()
    }

    class Coleccion(val tipo: String, val id: String, val nombre: String, val subtitulo: String, val portada: String?, val pistas: List<Pista>, val truncada: Boolean) {
        /** Total que anuncia el origen (0 = no se supo). Puede ser mayor que lo que llega: la fuente entrega lo que entrega. */
        var anunciadas: Int = 0
        /** Ids de pistas que el usuario quitó de su lista guardada: «Refrescar» no las vuelve a traer. */
        var descartadas: Set<String> = emptySet()
    }

    const val MAX_EMBED = 100

    private val RE_WEB = Regex("""open\.spotify\.com/(?:intl-[a-z]{2,3}(?:-[a-z]{2,3})?/)?(?:embed/)?(track|album|playlist|artist)/([A-Za-z0-9]{10,30})""")
    private val RE_URI = Regex("""^spotify:(track|album|playlist|artist):([A-Za-z0-9]{10,30})$""")

    /** (tipo, id) de un enlace open.spotify.com o de un URI spotify:, o null. */
    fun parse(texto: String): Pair<String, String>? {
        val t = texto.trim()
        RE_URI.find(t)?.let { return it.groupValues[1] to it.groupValues[2] }
        if (!t.contains("open.spotify.com")) return null
        return RE_WEB.find(t)?.let { it.groupValues[1] to it.groupValues[2] }
    }

    private fun embed(tipo: String, id: String): JSONObject {
        val req = Request.Builder().url("https://open.spotify.com/embed/$tipo/$id")
            .header("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/124 Mobile Safari/537.36").build()
        val html = Http.cliente.newCall(req).execute().use { r ->
            if (!r.isSuccessful) throw java.io.IOException("Spotify respondió ${r.code}")
            r.body?.string() ?: throw java.io.IOException("Respuesta vacía")
        }
        val m = Regex("""<script id="__NEXT_DATA__" type="application/json">(.*?)</script>""", RegexOption.DOT_MATCHES_ALL).find(html)
            ?: throw java.io.IOException("Spotify no entregó datos")
        return JSONObject(m.groupValues[1]).getJSONObject("props").getJSONObject("pageProps").getJSONObject("state").getJSONObject("data").getJSONObject("entity")
    }

    private fun mayorImagen(e: JSONObject): String? {
        e.optJSONObject("visualIdentity")?.optJSONArray("image")?.let { a ->
            var mejor: String? = null; var alto = -1
            for (i in 0 until a.length()) { val o = a.getJSONObject(i); if (o.optInt("maxHeight") > alto) { alto = o.optInt("maxHeight"); mejor = o.optString("url") } }
            if (mejor != null) return mejor
        }
        return e.optJSONObject("coverArt")?.optJSONArray("sources")?.let { a ->
            (0 until a.length()).map { a.getJSONObject(it) }.maxByOrNull { it.optInt("height", 0) }?.optString("url")
        }
    }

    private fun artistasDe(e: JSONObject): String {
        val a = e.optJSONArray("artists")
        if (a != null && a.length() > 0) return (0 until a.length()).joinToString(", ") { a.getJSONObject(it).optString("name") }
        return e.optString("subtitle").replace(' ', ' ').split(",").joinToString(", ") { it.trim() }
    }

    fun obtener(tipo: String, id: String): Coleccion {
        val e = embed(tipo, id)
        if (tipo == "track") {
            val p = Pista(id, e.optString("title").ifBlank { e.optString("name") }, artistasDe(e), e.optLong("duration"), mayorImagen(e))
            return Coleccion("track", id, p.titulo, p.artistas, p.portada, listOf(p), false)
        }
        val portada = mayorImagen(e)
        val lista = e.optJSONArray("trackList")
        val pistas = ArrayList<Pista>()
        if (lista != null) for (i in 0 until lista.length()) {
            val o = lista.getJSONObject(i)
            val uri = o.optString("uri")
            if (!uri.startsWith("spotify:track:")) continue
            pistas.add(Pista(uri.removePrefix("spotify:track:"), o.optString("title"), artistasDe(o), o.optLong("duration"),
                if (tipo == "album") portada else null))   // álbum: todas comparten su portada; en listas/artista se pide por pista al necesitarla
        }
        val nombre = e.optString("title").ifBlank { e.optString("name") }
        val sub = if (tipo == "artist") "Éxitos de $nombre" else sinMarca(e.optString("subtitle"))
        return Coleccion(tipo, id, nombre, sub, portada, pistas, pistas.size >= MAX_EMBED)
    }

    /** El texto del enlace puede nombrar al servicio de origen («… · Nombre»): la interfaz nunca lo nombra. */
    fun sinMarca(s: String): String = s.replace(' ', ' ')
        .replace(Regex("""(?i)\bspotify\b"""), " ").replace(Regex("""^[\s·•|,.\-]+|[\s·•|,.\-]+$"""), "").replace(Regex("""\s{2,}"""), " ").trim()

    private val cachePortadas = java.util.concurrent.ConcurrentHashMap<String, String>()

    /** Portada de la pista (la de su álbum); si no vino en la lista, se pide al «embed» de la pista. */
    fun portadaDe(p: Pista): String? {
        p.portada?.let { return it }
        cachePortadas[p.id]?.let { return it }
        return try { mayorImagen(embed("track", p.id))?.also { cachePortadas[p.id] = it; p.portada = it } } catch (_: Exception) { null }
    }

    // ---------------------------------------------------------------- emparejamiento con YouTube (find_match de downtify)
    private val RUIDO_PAREN = Regex("""[\(\[][^\)\]]*\b(remaster\w*|remasteriz\w*|live|en vivo|official|oficial|video|vídeo|audio|lyrics?|letra|visuali[sz]er|mv|hd|4k|explicit|mono|stereo|deluxe|bonus|version|versión)\b[^\)\]]*[\)\]]""")
    private val RUIDO_COLA = Regex("""\s+-\s+(\d{4}\s+)?(remaster\w*|live\b.*|en vivo.*|mono\b.*|stereo\b.*|single version.*|radio edit.*|official.*)$""")
    private val FEAT = Regex("""[\(\[]?\b(feat|ft|featuring|with)\b\.?[^\)\]]*[\)\]]?""")

    /** Título comparable: sin tildes, sin «(Remastered)», «- Live», «(Official Video)», sin «feat.», sin signos; «AC/DC» = «ACDC». */
    fun normalizar(s: String): String {
        var t = Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD).replace(Regex("""\p{Mn}+"""), "")
        t = t.replace(RUIDO_PAREN, " ").replace(RUIDO_COLA, " ").replace(FEAT, " ")
        t = t.replace(Regex("""[/.'’`]"""), "")
        return t.replace(Regex("""[^a-z0-9 ]+"""), " ").replace(Regex("""\s+"""), " ").trim()
    }

    private fun tokens(s: String) = normalizar(s).split(" ").filter { it.isNotBlank() }.toSet()

    class Candidato(val url: String, val titulo: String, val canal: String?, val duracionSeg: Long)

    enum class Tipo { EMPAREJADA, RESPALDO, NINGUNA }
    class Emparejo(val tipo: Tipo, val candidato: Candidato?)

    private val PALABRAS_VERSION = Regex("""\b(live|en vivo|concierto|cover|karaoke|reaction|reaccion|remix|instrumental|sped up|slowed|8d)\b""", RegexOption.IGNORE_CASE)

    /** Duración aceptable: ≤ 10 s o ≤ 15 % de diferencia. */
    fun duracionAceptable(spMs: Long, ytSeg: Long): Boolean {
        if (spMs <= 0 || ytSeg <= 0) return false
        val diff = abs(ytSeg - spMs / 1000.0)
        return diff <= 10.0 || diff <= 0.15 * (spMs / 1000.0)
    }

    private fun puntuar(p: Pista, c: Candidato): Double? {
        val tSp = tokens(p.titulo)
        if (tSp.isEmpty()) return null
        val tc = tokens(c.titulo)
        val artistas = tokens(p.artistas)
        val cobertura = tSp.count { it in tc }.toDouble() / tSp.size
        if (cobertura < 0.8) return null
        if (!duracionAceptable(p.duracionMs, c.duracionSeg)) return null
        val canalTok = tokens(c.canal ?: "")
        val artistaOk = artistas.any { it in tc || it in canalTok } || normalizar(c.canal ?: "").replace(" ", "").contains(normalizar(p.principal).replace(" ", ""))
        if (!artistaOk) return null
        val extra = tc.count { it !in tSp && it !in artistas }.toDouble() / maxOf(1, tc.size)
        var s = 2.0 * cobertura + 1.0 - extra
        if (PALABRAS_VERSION.containsMatchIn(c.titulo) && !PALABRAS_VERSION.containsMatchIn(p.titulo)) s -= 1.2   // en vivo / remix / cover que no era lo pedido
        s -= abs(c.duracionSeg - p.duracionMs / 1000.0) / 60.0
        return s
    }

    fun buscarYt(q: String, soloMusica: Boolean): List<Candidato> = try {
        val ex = if (soloMusica) Sitios.youtube.getSearchExtractor(q, listOf("music_songs"), "") else Sitios.youtube.getSearchExtractor(q)
        ex.fetchPage()
        ex.initialPage.items.filterIsInstance<StreamInfoItem>().filter { !it.url.isNullOrBlank() }.take(10)
            .map { Candidato(it.url, it.name ?: "", it.uploaderName, it.duration) }
    } catch (_: Exception) { emptyList() }

    /** Elige el mejor candidato aceptable; si ninguno lo es, el PRIMER resultado de YouTube como respaldo; si no hay resultados, ninguno. */
    fun elegir(p: Pista, candidatos: List<Candidato>): Pair<Emparejo?, Candidato?> {
        val mejor = candidatos.mapNotNull { c -> puntuar(p, c)?.let { c to it } }.maxByOrNull { it.second }?.first
        return if (mejor != null) Emparejo(Tipo.EMPAREJADA, mejor) to null else null to candidatos.firstOrNull()
    }

    fun emparejar(p: Pista): Emparejo {
        val consulta = "${p.principal} ${normalizar(p.titulo)}".trim()
        val musica = buscarYt(consulta, true)
        val (ok1, primero1) = elegir(p, musica)
        if (ok1 != null) return ok1
        val general = buscarYt(consulta, false)
        val (ok2, primero2) = elegir(p, general)
        if (ok2 != null) return ok2
        val respaldo = primero1 ?: primero2
        return if (respaldo != null) Emparejo(Tipo.RESPALDO, respaldo) else Emparejo(Tipo.NINGUNA, null)
    }

    /**
     * «Buscar de nuevo»: búsqueda fresca con otras formas del título (las de Letras.variantes: sin paréntesis, sin «feat.», sin número,
     * solo latino / solo CJK) y con o sin artista. Gana la primera pareja aceptable; si ninguna lo es, el primer resultado como respaldo.
     */
    fun reemparejar(p: Pista): Emparejo {
        val (titulos, artistas) = Letras.variantes(p.titulo, p.principal)
        val consultas = LinkedHashSet<String>()
        for (t in (titulos + normalizar(p.titulo)).filter { it.isNotBlank() }) for (a in (artistas + p.principal).distinct()) consultas.add("$a $t".trim())
        var respaldo: Candidato? = null
        for (q in consultas.take(5)) {
            for (soloMusica in listOf(true, false)) {
                val (ok, primero) = elegir(p, buscarYt(q, soloMusica))
                if (ok != null) return ok
                if (respaldo == null) respaldo = primero
            }
        }
        return if (respaldo != null) Emparejo(Tipo.RESPALDO, respaldo) else Emparejo(Tipo.NINGUNA, null)
    }

    /** Total de canciones que anuncia la página pública del enlace (0 si no se pudo leer; es solo un dato informativo). */
    fun totalAnunciado(tipo: String, id: String): Int = try {
        val req = Request.Builder().url("https://open.spotify.com/$tipo/$id")
            .header("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/124 Mobile Safari/537.36").build()
        val html = Http.cliente.newCall(req).execute().use { r -> if (r.isSuccessful) r.body?.string() ?: "" else "" }
        Regex("""<meta name="music:song_count" content="(\d+)"""").find(html)?.groupValues?.get(1)?.toIntOrNull() ?: 0
    } catch (_: Exception) { 0 }
}
