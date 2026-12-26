package app.seaofproblems

import android.content.SharedPreferences
import app.seaofproblems.data.Http
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.text.Normalizer
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Letras, tal como las resuelve Onda (internet.js): servicios gratuitos y sin cuenta, con el MISMO orden y respaldos.
 *  1. LRCLIB /api/get con artista + título (+ duración), probando las variantes del título;
 *  2. LRCLIB /api/search?q="artista título", filtrando por duración (±15 s) y por título, prefiriendo la sincronizada;
 *  3. LRCLIB /api/search?track_name=título;
 *  4. si LRCLIB no dio letra SINCRONIZADA: NetEase (búsqueda + letra con tiempos, a veces con traducción);
 *  5. si hubo letra plana de LRCLIB, esa; y como último recurso lyrics.ovh (sin tiempos).
 * Un servicio lento no cuelga la búsqueda (6 s por petición). Los tiempos vienen de las etiquetas LRC; se aplica el
 * mismo adelanto de 0,35 s que Onda y un ajuste manual de ±5 s por canción.
 */
object Letras {
    const val ADELANTO = 0.15

    class Letra(val sincronizada: String, val plana: String, val traduccion: String = "", val fuente: String = "")
    /** [palabras]: tiempo de inicio (s) y texto de cada palabra, cuando la letra trae tiempos por palabra (formato LRC ampliado con <mm:ss.xx>); vacío = solo por línea. */
    class Linea(val t: Double, val txt: String, val palabras: List<Pair<Double, String>> = emptyList())

    /**
     * Línea sincronizada en doble línea: texto [original] y [traduccion] alineados al mismo segundo [t],
     * conservando [palabras] cuando la letra trae karaoke por palabra.
     */
    data class LineaDoble(
        val t: Double,
        val original: String,
        val traduccion: String = "",
        val palabras: List<Pair<Double, String>> = emptyList()
    ) {
        fun aLinea(): Linea = Linea(t, original, palabras)
    }

    /** Descriptor de una pista para precarga en segundo plano (canción actual y siguiente). */
    data class PistaLetra(
        val clave: String,
        val titulo: String,
        val artista: String,
        val durSeg: Double = 0.0,
        val videoId: String? = null,
        val letraEmbebida: String? = null
    )

    /** Resultado completo listo para pintar en doble línea (o en modo plano si no hay marcas de tiempo). */
    data class ResultadoDoble(
        val letra: Letra,
        val lineas: List<LineaDoble>,
        val traduccionLrc: String = "",
        val traduccionPlana: List<String> = emptyList(),
        val destino: String = "es"
    ) {
        val tieneSinc: Boolean get() = lineas.isNotEmpty()
        val tieneTraduccion: Boolean get() = lineas.any { it.traduccion.isNotBlank() } || traduccionPlana.any { it.isNotBlank() }
    }

    private val cliente: OkHttpClient by lazy {
        Http.cliente.newBuilder().callTimeout(10, TimeUnit.SECONDS).build()
    }

    private fun norm(t: String?): String {
        val s = Normalizer.normalize(t ?: "", Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "").lowercase()
        return s.replace(Regex("\\(.*?\\)|\\[.*?\\]"), " ").replace(Regex("[^a-z0-9\\u3040-\\u30ff\\u4e00-\\u9fff\\uac00-\\ud7af]+"), " ").trim()
    }
    private fun coincide(a: String?, b: String?): Boolean {
        val x = norm(a); val y = norm(b)
        return x.isNotEmpty() && y.isNotEmpty() && (x == y || x.contains(y) || y.contains(x))
    }

    // ---------- La letra tiene que ser la de la canción que suena (karaoke, fallo 1, 2026-12-06) ----------
    // Una fuente aceptaba cualquier canción con una duración parecida aunque el título fuera otro: «Smooth Criminal» traía la letra
    // de «Much Too Soon» y «REDASH : Daybreak» la de «Call My Name, Again», del mismo artista. Ahora toda fuente compara el título
    // EXACTO (sin mayúsculas, acentos, signos, paréntesis ni «feat.»), la duración y, si se sabe, el artista; si no cuadra, sigue
    // con la siguiente fuente en vez de mostrar la equivocada.
    /** Margen de duración entre la canción que suena y la de la fuente, en segundos. */
    internal const val MARGEN_DURACION = 10.0

    /** Título para comparar: sin «feat./ft./with …», sin la coletilla de versión tras un guion («- Remastered 2011»), normalizado. */
    internal fun normTitulo(t: String?): String {
        val sinFeat = (t ?: "").replace(Regex("\\s+(feat|ft|featuring|with)\\.?\\s.*$", RegexOption.IGNORE_CASE), "")
        val sinVersion = sinFeat.replace(Regex("\\s+[-–—]\\s+[^-–—]*(remaster|version|versión|edit|mono|stereo|mix)[^-–—]*$", RegexOption.IGNORE_CASE), "")
        return norm(sinVersion).replace(Regex("\\s+"), " ")
    }

    /** ¿El título de la fuente es exactamente uno de los títulos posibles de la canción que suena? */
    internal fun mismoTitulo(candidato: String?, titulos: List<String>): Boolean {
        val c = normTitulo(candidato)
        return c.isNotEmpty() && titulos.any { normTitulo(it) == c }
    }

    /** Duración de la fuente frente a la que suena: si alguna no se conoce, no descarta. */
    internal fun duracionCuadra(candidatoSeg: Double, dur: Double, margen: Double = MARGEN_DURACION): Boolean =
        dur <= 0 || candidatoSeg <= 0 || Math.abs(candidatoSeg - dur) <= margen

    /** Artistas de la canción que suena (separados por coma, «&», «feat.», «x»…). */
    internal fun artistasDe(artista: String): List<String> =
        artista.split(Regex("\\s*(?:,|&|;|/| feat\\.?| ft\\.?| x | and | y )\\s*", RegexOption.IGNORE_CASE)).map { it.trim() }.filter { norm(it).isNotEmpty() }

    /** Con artista conocido, alguno de la fuente tiene que ser uno de los de la canción (una versión de otra persona trae otros tiempos). */
    internal fun mismoArtista(candidatos: List<String?>, artista: String): Boolean {
        val propios = artistasDe(artista).map { compacto(it) }.filter { it.isNotEmpty() }
        if (propios.isEmpty()) return true
        val ajenos = candidatos.flatMap { c -> artistasDe(c ?: "") + listOfNotNull(c) }.map { compacto(it) }.filter { it.isNotEmpty() }
        return ajenos.any { a -> propios.any { p -> p == a || p.contains(a) || a.contains(p) } }
    }

    /** Artista para comparar: sin espacios (los canales escriben «MichaelJackson») ni coletillas de canal («VEVO», «- Topic», «Official»). */
    private fun compacto(a: String): String =
        norm(a.replace(Regex("\\s*-\\s*topic$|vevo$|\\s+official$|\\s+oficial$", RegexOption.IGNORE_CASE), "")).replace(" ", "")

    /** «Artista - Título» (lo normal en los títulos de video) o «Prefijo : Título» («REDASH : Daybreak», que la fuente guarda
     *  como «Daybreak»): las dos partes por separado. La de delante cuenta como posible artista. */
    private val GUION = Regex("^(.+?)\\s+[-–—]\\s+(.+)$")
    private val DOS_PUNTOS = Regex("^(.+?)\\s*[:：]\\s+(.+)$")
    private fun partesGuion(t: String): Pair<String, String>? = (GUION.find(t) ?: DOS_PUNTOS.find(t))?.let { it.groupValues[1].trim() to it.groupValues[2].trim() }
    private fun todosSegmentos(t: String): List<String> =
        t.split(Regex("\\s*(?:—|–|\\s-\\s|\\||[:：])\\s*")).map {
            it.replace(Regex("\\bEP\\s*\\d+(?:\\.\\d+)?\\b", RegexOption.IGNORE_CASE), "").replace(Regex("\\s+"), " ").trim()
        }.filter { it.isNotEmpty() }

    /** Títulos genéricos de colas/mixes o pantallas de carga que jamás deben buscarse como canción. */
    internal fun esTituloGenerico(t: String?): Boolean {
        val n = norm(t)
        if (n.isEmpty()) return true
        if (n in setOf("mix", "mi mix", "supermix", "radio", "sin titulo", "cargando", "desconocido", "music", "musica")) return true
        if (Regex("^(mi\\s+)?mix(\\s+\\d+|\\s+de\\s+.+)?$").matches(n)) return true
        return false
    }

    /** Detecta si la pista pide o pertenece al japonés (kana en título o artista). */
    internal fun esPistaJaponesa(titulo: String, artista: String = ""): Boolean {
        val hayKana = { s: String -> s.any { it in '\u3041'..'\u3096' || it in '\u30A1'..'\u30FA' } }
        return hayKana(titulo) || hayKana(artista)
    }

    /** ¿El título candidato declara una versión en otro idioma o arreglo distinto no pedido en el original? */
    internal fun esVersionOtroIdioma(candidato: String?, tituloOriginal: String): Boolean {
        val c = (candidato ?: "").lowercase()
        val o = tituloOriginal.lowercase()
        val marcas = listOf(
            "english ver", "english version", "english cover", "eng ver",
            "spanish ver", "spanish version", "spanish cover", "ver. español", "version español",
            "instrumental", "karaoke ver", "off vocal", "acapella", "a cappella", "nightcore", "slowed"
        )
        return marcas.any { m -> m in c && m !in o }
    }

    /** ¿La letra contiene algún carácter japonés (kana o kanji) en sus líneas? */
    internal fun contieneTextoJapones(l: Letra): Boolean {
        val muestra = (l.sincronizada + "\n" + l.plana)
        return muestra.any { esKana(it) || esKanji(it) }
    }

    /** Valida metadatos de cabecera LRC ([ti:], [ar:]), rango de tiempos contra [dur] e idioma japonés original. */
    internal fun letraEsValidaParaPista(l: Letra?, titulo: String, artista: String, dur: Double): Boolean {
        if (l == null || esTituloGenerico(titulo)) return false
        val lrc = l.sincronizada
        val (titulos, _) = variantes(titulo, artista)
        if (lrc.isNotBlank()) {
            val tiTag = Regex("\\[ti\\s*:([^\\]]+)]", RegexOption.IGNORE_CASE).find(lrc)?.groupValues?.get(1)?.trim()
            if (!tiTag.isNullOrBlank() && !esTituloGenerico(tiTag) && titulos.isNotEmpty() && !mismoTitulo(tiTag, titulos)) {
                return false
            }
            val arTag = Regex("\\[ar\\s*:([^\\]]+)]", RegexOption.IGNORE_CASE).find(lrc)?.groupValues?.get(1)?.trim()
            if (!arTag.isNullOrBlank() && artista.isNotBlank() && !mismoArtista(listOf(arTag), artista)) {
                return false
            }
            if (dur > 25.0) {
                val maxT = parsearLRC(lrc).maxOfOrNull { it.t } ?: 0.0
                if (maxT > dur + 25.0) return false
                if (dur >= 60.0 && maxT > 0.0 && maxT < dur * 0.25) return false
            }
        }
        if (esPistaJaponesa(titulo, artista) && !contieneTextoJapones(l)) {
            return false
        }
        return true
    }

    /**
     * Todas las comprobaciones juntas: título exacto (o la parte tras el guion de «Artista - Título» / «Juego — Personaje — Título»),
     * duración dentro del margen y artista. Si el artista no cuadra, solo vale con la duración casi idéntica (±3 s).
     */
    internal fun cuadra(tituloFuente: String?, artistasFuente: List<String?>, durFuente: Double, titulos: List<String>, artista: String, dur: Double,
                        margen: Double = MARGEN_DURACION): Boolean {
        if (esTituloGenerico(tituloFuente) || titulos.all { esTituloGenerico(it) }) return false
        if (esVersionOtroIdioma(tituloFuente, titulos.firstOrNull().orEmpty())) return false
        val partes = titulos.mapNotNull { partesGuion(it) }
        val segs = titulos.flatMap { todosSegmentos(it) }
        val ultimos = titulos.mapNotNull { t -> todosSegmentos(t).takeIf { it.size >= 2 }?.last() }
        if (!mismoTitulo(tituloFuente, titulos + partes.map { it.second } + ultimos)) return false
        if (!duracionCuadra(durFuente, dur, margen)) return false
        val artCandidatos = (listOf(artista) + partes.map { it.first } + segs.dropLast(1)).distinct()
        if (artCandidatos.any { mismoArtista(artistasFuente, it) }) return true
        return dur > 0 && durFuente > 0 && Math.abs(durFuente - dur) <= 3.0
    }

    private fun texto(url: String): String? = try {
        cliente.newCall(Request.Builder().url(url).header("User-Agent", "SeaOfProblems/1.0").build()).execute().use { r ->
            if (r.isSuccessful) r.body?.string() else null
        }
    } catch (_: Exception) { null }

    /** Misma petición con las cabeceras que NetEase espera de su propia web (sin ellas puede negar la respuesta). */
    private fun textoNetease(url: String): String? = try {
        cliente.newCall(Request.Builder().url(url).header("User-Agent", "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Chrome/120 Mobile Safari/537.36").header("Referer", "https://music.163.com/").build()).execute().use { r ->
            if (r.isSuccessful) r.body?.string() else null
        }
    } catch (_: Exception) { null }

    private fun q(s: String) = URLEncoder.encode(s, "UTF-8")

    /** Variantes del título y del artista (quita número de pista, EP/juego, paréntesis y «feat.»; separa múltiples segmentos y CJK/latino). */
    fun variantes(titulo: String, artista: String): Pair<List<String>, List<String>> {
        val bruto = titulo.replace(Regex("\\.[a-z0-9]{2,4}$", RegexOption.IGNORE_CASE), "")
        val sinNum = bruto.replace(Regex("^\\s*\\d{1,3}\\s*[.\\-_)]\\s*"), "")
        val sinParen = sinNum.replace(Regex("\\(.*?\\)|\\[.*?\\]|（.*?）|【.*?】"), " ")
            .replace(Regex("\\s+(feat|ft|featuring|with)\\.?\\s.*$", RegexOption.IGNORE_CASE), "")
            .replace(Regex("\\s+(?:official\\s+(?:music\\s+)?video|official\\s+audio|lyric\\s+video|music\\s+video|m/?v|ost|pv)\\b", RegexOption.IGNORE_CASE), "")
            .replace(Regex("\\s+"), " ").trim()
        val segmentos = sinParen.split(Regex("\\s*(?:—|–|\\s-\\s|\\||:|：)\\s*")).map { it.trim() }.filter { it.isNotEmpty() }
        val limpiaSeg: (String) -> String = { s ->
            s.replace(Regex("\\bEP\\s*\\d+(?:\\.\\d+)?\\b", RegexOption.IGNORE_CASE), "")
                .replace(Regex("\\bv\\d+(?:\\.\\d+)?\\b", RegexOption.IGNORE_CASE), "")
                .replace(Regex("\\s+"), " ").trim()
        }
        val cjkRe = Regex("[\\u3040-\\u30ff\\u4e00-\\u9fff\\uac00-\\ud7af][\\u3040-\\u30ff\\u4e00-\\u9fff\\uac00-\\ud7af\\s·]*")
        val cjk = cjkRe.findAll(sinParen).joinToString(" ") { it.value }.trim()
        val latin = sinParen.replace(Regex("[\\u3040-\\u30ff\\u4e00-\\u9fff\\uac00-\\ud7af]+"), " ").replace(Regex("\\s+"), " ").trim()
        val artsSplit = artista.split(Regex("\\s*(?:,|&|;|/| feat\\.?| ft\\.?| x | and )\\s*", RegexOption.IGNORE_CASE))
            .map { limpiaSeg(it.replace(Regex("\\s*-\\s*topic$|vevo$|\\s+official$|\\s+oficial$", RegexOption.IGNORE_CASE), "")) }
            .filter { it.isNotEmpty() }
        val art = artsSplit.firstOrNull() ?: ""
        // En streaming el título del extractor suele traer «Artista - Título» o «Juego EP2.4 — Personaje — Título»: se añade también el último segmento y los intermedios limpios como artistas candidatos
        val sinArtista = Regex("^\\s*" + Regex.escape(art) + "\\s*[-–—:|]\\s*", RegexOption.IGNORE_CASE).let { r ->
            if (art.isNotBlank() && r.containsMatchIn(sinParen)) sinParen.replace(r, "").trim() else null
        }
        val ultimoSeg = segmentos.lastOrNull()?.let(limpiaSeg)?.takeIf { segmentos.size >= 2 && it.isNotEmpty() }
        val primeroSegArt = segmentos.firstOrNull()?.let(limpiaSeg)?.takeIf { segmentos.size >= 2 && it.isNotEmpty() }
        val segsArt = if (segmentos.size >= 3) segmentos.dropLast(1).map(limpiaSeg).filter { it.isNotEmpty() } else listOfNotNull(primeroSegArt)
        val esJa = esPistaJaponesa(titulo, artista)
        val titulos = (if (esJa) listOfNotNull(cjk, sinNum, sinParen, sinArtista, ultimoSeg) else listOfNotNull(sinNum, sinParen, sinArtista, ultimoSeg, latin, cjk))
            .map { it.trim() }.filter { it.isNotEmpty() && !esTituloGenerico(it) }.distinct()
        val artistasCand = (artsSplit + segsArt + listOf("")).map { it.trim() }.distinct()
        return titulos to artistasCand
    }

    // ---------- Créditos del archivo de letra (karaoke, fallo 3, 2026-12-06) ----------
    // Algunas fuentes ponen al principio líneas con tiempo que no se cantan: «作词 : …», «作曲 : …», «Composed by：…», o el
    // título y el artista. Se mostraban como letra y hasta se marcaban como la línea actual. Nunca se muestran.
    private val CREDITO = Regex(
        "^\\s*[(（\\[【]?\\s*(?:作词|作詞|作曲|编曲|編曲|词曲|詞曲|填词|填詞|原曲|原唱|演唱|翻唱|制作人|製作人|制作|製作|监制|監製|出品|发行|發行|" +
            "混音|混缩|混縮|母带|母帶|录音|錄音|和声|和聲|配唱|吉他|贝斯|貝斯|鼓|键盘|鍵盤|弦乐|弦樂|钢琴|鋼琴|人声|人聲|统筹|統籌|策划|策劃|企划|企劃|" +
            "版权|版權|封面|视觉|視覺|OP|SP|ISRC|作詞・作曲|작사|작곡|편곡|" +
            "lyricist|lyrics|composer|composed|written|music|arranger|arrangement|arranged|producer|produced|production|mixed|mixing|mastered|mastering|" +
            "recorded|recording|engineer|vocals?|guitars?|bass|drums|piano|keyboards?|strings|programming|executive producer|publisher|label)" +
            "(?:\\s*(?:by|編|编|者))?\\s*[:：]", RegexOption.IGNORE_CASE
    )
    private val CREDITO_POR = Regex("^\\s*(?:written|composed|produced|lyrics|music|arranged|mixed|mastered)\\s+by\\s+\\S", RegexOption.IGNORE_CASE)

    /** ¿La línea es un crédito o un dato del archivo, no algo que se canta? */
    internal fun esCredito(txt: String): Boolean = CREDITO.containsMatchIn(txt) || CREDITO_POR.containsMatchIn(txt)

    /** Quita del LRC las líneas de créditos y, al principio, la que solo repite el título y el artista («Título - Artista»). */
    internal fun quitarCreditos(lrc: String, titulos: List<String> = emptyList(), artista: String = ""): String {
        if (lrc.isBlank()) return lrc
        // «Título - Artista» en los primeros 15 s; el título solo, únicamente en el segundo 0 (una canción puede empezar cantando su título)
        val soloTitulos = titulos.map { normTitulo(it) }.filter { it.isNotEmpty() }.toSet()
        val cabeceras = if (soloTitulos.isEmpty()) emptySet() else {
            val arts = (artistasDe(artista) + artista).map { normTitulo(it) }.filter { it.isNotEmpty() }
            soloTitulos.flatMap { t -> arts.flatMap { a -> listOf("$t $a", "$a $t") } }.toSet()
        }
        val marca = Regex("^((?:\\[\\d+:\\d+(?:\\.\\d+)?])+)(.*)$")
        return lrc.split(Regex("\\r?\\n")).filterNot { l ->
            val m = marca.find(l.trim()) ?: return@filterNot false
            val txt = m.groupValues[2].replace(Regex("<\\d+:\\d+(?:\\.\\d+)?>"), "").trim()
            val seg = Regex("\\[(\\d+):(\\d+(?:\\.\\d+)?)]").find(m.groupValues[1])?.let { it.groupValues[1].toDouble() * 60 + it.groupValues[2].toDouble() } ?: 0.0
            esCredito(txt) || (seg < 15 && normTitulo(txt) in cabeceras) || (seg < 1 && normTitulo(txt) in soloTitulos)
        }.joinToString("\n")
    }

    fun parsearLRC(lrc: String?): List<Linea> {
        val texto = lrc ?: ""
        val offsetSeg = Regex("\\[offset\\s*:\\s*([+-]?\\d+)\\s*]", RegexOption.IGNORE_CASE).find(texto)
            ?.groupValues?.get(1)?.toDoubleOrNull()?.div(1000.0) ?: 0.0
        val out = mutableListOf<Linea>()
        val marca = Regex("\\[(\\d+):(\\d+(?:\\.\\d+)?)]")
        for (linea in texto.split(Regex("\\r?\\n"))) {
            val marcas = marca.findAll(linea).toList()
            if (marcas.isEmpty()) continue
            val crudo = linea.replace(Regex("\\[[^\\]]*]"), "")
            // Tiempos por palabra: «<00:12.50>palabra». Sin ellos, la línea se comporta como siempre.
            val marcaPalabra = Regex("<(\\d+):(\\d+(?:\\.\\d+)?)>")
            val palabras = mutableListOf<Pair<Double, String>>()
            val tags = marcaPalabra.findAll(crudo).toList()
            if (true && tags.isNotEmpty()) {
                val inicio = crudo.take(tags.first().range.first)
                if (inicio.isNotBlank()) palabras.add(maxOf(0.0, marcas.first().groupValues[1].toDouble() * 60 + marcas.first().groupValues[2].toDouble() - offsetSeg) to inicio)
            }
            tags.forEachIndexed { k, m ->
                val fin = if (k + 1 < tags.size) tags[k + 1].range.first else crudo.length
                val pal = crudo.substring(m.range.last + 1, fin)
                val tPal = maxOf(0.0, m.groupValues[1].toDouble() * 60 + m.groupValues[2].toDouble() - offsetSeg)
                if (pal.isNotBlank()) palabras.add(tPal to pal)
                else if (true && pal.isNotEmpty() && palabras.isNotEmpty()) {
                    val previa = palabras.last()
                    palabras[palabras.lastIndex] = previa.first to (previa.second + pal)
                }
            }
            val txt = (if (palabras.isNotEmpty()) palabras.joinToString("") { it.second } else crudo.replace(marcaPalabra, "")).trim()
            if (esCredito(txt)) continue   // créditos del archivo de letra: no se cantan
            for (m in marcas) {
                val tLin = maxOf(0.0, m.groupValues[1].toDouble() * 60 + m.groupValues[2].toDouble() - offsetSeg)
                out.add(Linea(tLin, txt, palabras))
            }
        }
        return out.sortedBy { it.t }
    }

    /** Índice de la línea que suena en el segundo [seg] (-1 si todavía no empieza) */
    fun lineaActual(l: List<Linea>, seg: Double): Int {
        var lo = 0; var hi = l.size - 1; var r = -1
        while (lo <= hi) { val m = (lo + hi) ushr 1; if (l[m].t <= seg) { r = m; lo = m + 1 } else hi = m - 1 }
        return r
    }

    /** Índice de la línea doble que suena en el segundo [seg] (-1 si todavía no empieza). */
    fun lineaDobleActual(l: List<LineaDoble>, seg: Double): Int {
        var lo = 0; var hi = l.size - 1; var r = -1
        while (lo <= hi) { val m = (lo + hi) ushr 1; if (l[m].t <= seg) { r = m; lo = m + 1 } else hi = m - 1 }
        return r
    }

    /** Formatea [lineas] y [textos] a LRC estándar `[mm:ss.xx]texto` (sin marcas de palabra). */
    fun formatearLRC(lineas: List<Linea>, textos: List<String>): String {
        if (lineas.isEmpty()) return ""
        val sb = StringBuilder()
        for (i in lineas.indices) {
            val txt = textos.getOrNull(i)?.replace("\r", " ")?.replace("\n", " ")?.trim().orEmpty()
            if (txt.isEmpty()) continue
            val ms = Math.round(lineas[i].t * 1000.0).coerceAtLeast(0L)
            sb.append(marcaLrc(ms, false)).append(txt).append('\n')
        }
        return sb.toString().trimEnd('\n')
    }

    /**
     * Si [lrc] trae pares consecutivos con la misma marca de tiempo (`[00:12.00]Original\n[00:12.00]Traducción`),
     * los separa en `(lrcOriginal, lrcTraduccion)`. Si no, devuelve `(lrc.orEmpty(), "")`.
     */
    fun separarLrcBilingue(lrc: String?): Pair<String, String> {
        val bruto = lrc.orEmpty()
        if (bruto.isBlank()) return "" to ""
        val marca = Regex("\\[(\\d+):(\\d+(?:\\.\\d+)?)]")
        val items = ArrayList<Pair<Double, String>>()
        for (linea in bruto.split(Regex("\\r?\\n"))) {
            val m = marca.find(linea) ?: continue
            val txt = linea.replace(Regex("\\[[^\\]]*]"), "").replace(Regex("<\\d+:\\d+(?:\\.\\d+)?>"), "").trim()
            if (txt.isBlank() || esCredito(txt)) continue
            val t = maxOf(0.0, m.groupValues[1].toDouble() * 60 + m.groupValues[2].toDouble())
            items.add(t to txt)
        }
        if (items.size < 6) return bruto to ""
        val orig = ArrayList<Pair<Double, String>>()
        val trad = ArrayList<Pair<Double, String>>()
        var pares = 0
        var i = 0
        while (i < items.size) {
            if (i + 1 < items.size && Math.abs(items[i + 1].first - items[i].first) <= 0.02 && items[i].second != items[i + 1].second) {
                orig.add(items[i])
                trad.add(items[i + 1])
                pares++
                i += 2
            } else {
                orig.add(items[i])
                i++
            }
        }
        if (pares < 3 || pares * 2 * 100 < items.size * 60) return bruto to ""
        val sbOrig = StringBuilder()
        val sbTrad = StringBuilder()
        for ((t, tx) in orig) sbOrig.append(marcaLrc(Math.round(t * 1000.0), false)).append(tx).append('\n')
        for ((t, tx) in trad) sbTrad.append(marcaLrc(Math.round(t * 1000.0), false)).append(tx).append('\n')
        return sbOrig.toString().trimEnd('\n') to sbTrad.toString().trimEnd('\n')
    }

    /** Combina [lineasOriginales] con una lista ya alineada [traducciones] por índice. */
    fun combinarDobleLinea(lineasOriginales: List<Linea>, traducciones: List<String>): List<LineaDoble> =
        lineasOriginales.mapIndexed { i, ln ->
            val tr = if (ln.txt.isBlank()) "" else traducciones.getOrNull(i)?.trim().orEmpty()
            LineaDoble(ln.t, ln.txt, tr, ln.palabras)
        }

    /** Alinea [lrcOriginal] y [traduccion] (LRC con marcas de tiempo o texto plano) en líneas dobles sincronizadas. */
    fun alinearDobleLinea(lrcOriginal: String?, traduccion: String?, toleranciaSeg: Double = 1.5): List<LineaDoble> {
        var origLrc = lrcOriginal.orEmpty()
        var tradFuente = traduccion.orEmpty()
        if (tradFuente.isBlank() && origLrc.isNotBlank()) {
            val (o, t) = separarLrcBilingue(origLrc)
            if (t.isNotBlank()) { origLrc = o; tradFuente = t }
        }
        val orig = parsearLRC(origLrc)
        return alinearDobleLinea(orig, tradFuente, toleranciaSeg)
    }

    /** Alinea [lineasOriginales] ya parseadas con [traduccion] (LRC con marcas de tiempo o texto plano). */
    fun alinearDobleLinea(
        lineasOriginales: List<Linea>,
        traduccion: String?,
        toleranciaSeg: Double = 1.5
    ): List<LineaDoble> {
        if (lineasOriginales.isEmpty()) return emptyList()
        val tradRaw = traduccion?.trim().orEmpty()
        if (tradRaw.isEmpty()) return lineasOriginales.map { LineaDoble(it.t, it.txt, "", it.palabras) }

        val tradConTiempo = parsearLRC(tradRaw)
            .filter { it.txt.isNotBlank() && it.txt.trim() != "//" }
        if (tradConTiempo.isNotEmpty()) {
            return alinearPorTiempo(lineasOriginales, tradConTiempo, toleranciaSeg)
        }

        // Sin marcas de tiempo: alinea 1-a-1 si el número de líneas coincide (total o sin vacías)
        val planas = tradRaw.split(Regex("\\r?\\n")).map { it.trim() }.filterNot { esCredito(it) }
        if (planas.size == lineasOriginales.size) {
            return combinarDobleLinea(lineasOriginales, planas)
        }
        val origConTexto = lineasOriginales.indices.filter { lineasOriginales[it].txt.isNotBlank() }
        val tradConTexto = planas.filter { it.isNotBlank() && it != "//" }
        if (origConTexto.size == tradConTexto.size) {
            val mapa = HashMap<Int, String>(origConTexto.size)
            origConTexto.forEachIndexed { k, idxOrig -> mapa[idxOrig] = tradConTexto[k] }
            return lineasOriginales.mapIndexed { i, ln -> LineaDoble(ln.t, ln.txt, mapa[i].orEmpty(), ln.palabras) }
        }
        return lineasOriginales.map { LineaDoble(it.t, it.txt, "", it.palabras) }
    }

    /**
     * Emparejamiento monótono óptimo entre líneas originales con texto y líneas traducidas con marca de tiempo,
     * maximizando el número de aciertos dentro de [toleranciaSeg] y minimizando la diferencia de tiempo total.
     */
    private fun alinearPorTiempo(
        orig: List<Linea>,
        trad: List<Linea>,
        toleranciaSeg: Double
    ): List<LineaDoble> {
        val idxOrig = orig.indices.filter { orig[it].txt.isNotBlank() }
        val n = idxOrig.size
        val m = trad.size
        if (n == 0 || m == 0) return orig.map { LineaDoble(it.t, it.txt, "", it.palabras) }

        val asignado = HashMap<Int, String>(minOf(n, m))
        if (n.toLong() * m <= 250_000L) {
            val cols = m + 1
            val dp = DoubleArray((n + 1) * cols)
            val paso = ByteArray((n + 1) * cols) // 1 = saltar orig, 2 = saltar trad, 3 = emparejar
            for (i in n - 1 downTo 0) {
                val ti = orig[idxOrig[i]].t
                for (j in m - 1 downTo 0) {
                    val cur = i * cols + j
                    val skipO = dp[(i + 1) * cols + j]
                    val skipT = dp[i * cols + (j + 1)]
                    var best = skipO
                    var dir: Byte = 1
                    if (skipT > best) { best = skipT; dir = 2 }
                    val dt = Math.abs(ti - trad[j].t)
                    if (dt <= toleranciaSeg) {
                        val matchScore = 1000.0 - dt + dp[(i + 1) * cols + (j + 1)]
                        if (matchScore > best) { best = matchScore; dir = 3 }
                    }
                    dp[cur] = best
                    paso[cur] = dir
                }
            }
            var i = 0; var j = 0
            while (i < n && j < m) {
                when (paso[i * cols + j].toInt()) {
                    3 -> { asignado[idxOrig[i]] = trad[j].txt.trim(); i++; j++ }
                    1 -> i++
                    else -> j++
                }
            }
        } else {
            // Respaldo lineal para archivos anormalmente grandes
            var j = 0
            for (i in 0 until n) {
                val ti = orig[idxOrig[i]].t
                while (j < m && trad[j].t < ti - toleranciaSeg) j++
                if (j < m && Math.abs(trad[j].t - ti) <= toleranciaSeg) {
                    asignado[idxOrig[i]] = trad[j].txt.trim()
                    j++
                }
            }
        }
        return orig.mapIndexed { i, ln -> LineaDoble(ln.t, ln.txt, asignado[i].orEmpty(), ln.palabras) }
    }

    private fun lrclib(r: JSONObject, fuente: String) = Letra(r.optString("syncedLyrics", ""), r.optString("plainLyrics", ""), fuente = fuente)
        .takeIf { it.sincronizada.isNotBlank() || it.plana.isNotBlank() }

    private fun cuadraLrclib(r: JSONObject, titulos: List<String>, artista: String, dur: Double) =
        cuadra(r.optString("trackName"), listOf(r.optString("artistName")), r.optDouble("duration", 0.0), titulos, artista, dur)

    private fun mejor(lista: JSONArray?, titulos: List<String>, artista: String, dur: Double): JSONObject? {
        if (lista == null) return null
        val c = (0 until lista.length()).map { lista.getJSONObject(it) }.filter { r ->
            (r.optString("syncedLyrics").isNotBlank() || r.optString("plainLyrics").isNotBlank()) && cuadraLrclib(r, titulos, artista, dur)
        }
        return c.sortedWith(compareBy<JSONObject>({ if (it.optString("syncedLyrics").isNotBlank()) 0 else 1 }, { Math.abs(it.optDouble("duration", 0.0) - dur) })).firstOrNull()
    }

    private fun lrclibLetra(titulo: String, artista: String, dur: Double): Letra? {
        val (titulos, arts) = variantes(titulo, artista)
        var respaldo: Pair<Double, Letra>? = null
        for (t in titulos) for (a in arts) {
            if (a.isEmpty()) continue
            var url = "https://lrclib.net/api/get?artist_name=${q(a)}&track_name=${q(t)}"
            if (dur > 0) url += "&duration=${Math.round(dur)}"
            try {
                texto(url)?.let { JSONObject(it) }?.takeIf { cuadraLrclib(it, titulos, artista, dur) }?.let { j ->
                    val dl = lrclib(j, "LRCLIB (exacta)") ?: return@let
                    val dCand = j.optDouble("duration", 0.0)
                    val diff = if (dur > 0 && dCand > 0) Math.abs(dCand - dur) else 999.0
                    if (parsearLRC(dl.sincronizada).isNotEmpty() && (dur <= 0 || diff <= 2.5)) return dl
                    if (respaldo == null || diff < respaldo!!.first) respaldo = diff to dl
                }
            } catch (_: Exception) {}
        }
        for (t in titulos) for (a in arts) {
            try {
                val r = mejor(texto("https://lrclib.net/api/search?q=" + q("$a $t".trim()))?.let { JSONArray(it) }, titulos, artista, dur)
                if (r != null) lrclib(r, "LRCLIB (búsqueda)")?.let { dl ->
                    val dCand = r.optDouble("duration", 0.0)
                    val diff = if (dur > 0 && dCand > 0) Math.abs(dCand - dur) else 999.0
                    if (parsearLRC(dl.sincronizada).isNotEmpty()) {
                        return if (respaldo != null && parsearLRC(respaldo!!.second.sincronizada).isNotEmpty() && respaldo!!.first < diff) respaldo!!.second else dl
                    }
                    if (respaldo == null) respaldo = diff to dl
                }
            } catch (_: Exception) {}
        }
        for (t in titulos) {
            try {
                val r = mejor(texto("https://lrclib.net/api/search?track_name=" + q(t))?.let { JSONArray(it) }, titulos, artista, dur)
                if (r != null) lrclib(r, "LRCLIB (por título)")?.let { dl ->
                    if (parsearLRC(dl.sincronizada).isNotEmpty()) return dl
                    if (respaldo == null) respaldo = 999.0 to dl
                }
            } catch (_: Exception) {}
        }
        return respaldo?.second
    }

    private fun marcaLrc(ms: Long, ang: Boolean): String {
        val m = ms / 60000; val sg = (ms % 60000) / 1000.0
        val t = String.format(java.util.Locale.US, "%02d:%05.2f", m, sg)
        return if (ang) "<$t>" else "[$t]"
    }

    /**
     * Letra de NetEase («yrc») → LRC mejorado. El YRC puede venir MEZCLADO, en cualquier proporción:
     * líneas de tuplas «[ini,dur](ini,dur,0)palabra…» y líneas JSON «{"t":ini,"c":[{"tx":"…"}]}».
     * Las de tuplas llevan sus palabras; las JSON conservan texto e inicio (con palabras solo si traen su propio tiempo). Vacío si no hay nada.
     */
    fun yrcALrc(yrc: String?): String {
        if (yrc.isNullOrBlank()) return ""
        val linea = Regex("^\\[(\\d+),(\\d+)](.*)$")
        val pal = Regex("\\((\\d+),(\\d+),\\d+\\)")
        val sb = StringBuilder()
        for (l in yrc.split('\n')) {
            val t = l.trim()
            if (t.startsWith("{")) { sb.append(yrcJsonLinea(t)); continue }
            val m = linea.find(t) ?: continue
            val cuerpo = m.groupValues[3]
            val tags = pal.findAll(cuerpo).toList()
            if (tags.isEmpty()) continue
            sb.append(marcaLrc(m.groupValues[1].toLong(), false))
            tags.forEachIndexed { k, g ->
                val fin = if (k + 1 < tags.size) tags[k + 1].range.first else cuerpo.length
                sb.append(marcaLrc(g.groupValues[1].toLong(), true)).append(cuerpo.substring(g.range.last + 1, fin))
            }
            sb.append('\n')
        }
        return sb.toString()
    }

    /** Una línea JSON del YRC → «[mm:ss.xx]texto» (sin palabras) o con palabras si cada una trae su tiempo; "" si no es válida (los créditos a t=0 sin tiempos se omiten). */
    private fun yrcJsonLinea(t: String): String = try {
        val o = JSONObject(t)
        val ini = o.optLong("t", -1L)
        val c = o.optJSONArray("c")
        if (ini < 0 || c == null || c.length() == 0) ""
        else {
            val items = (0 until c.length()).mapNotNull { k ->
                val w = c.optJSONObject(k) ?: return@mapNotNull null
                val tx = w.optString("tx", "")
                if (tx.isEmpty()) return@mapNotNull null
                val tw = listOf("t", "tm", "s").firstOrNull { w.has(it) }?.let { w.optLong(it, -1L) } ?: -1L
                tx to (if (tw < 0) -1L else if (tw < ini && ini > 0) ini + tw else tw)
            }
            val texto = items.joinToString("") { it.first }
            when {
                items.isEmpty() || texto.isBlank() -> ""
                items.all { it.second >= 0 } ->
                    marcaLrc(ini, false) + items.joinToString("") { marcaLrc(it.second, true) + it.first } + "\n"
                ini == 0L -> ""   // créditos («Letra: …») sin tiempo propio
                else -> marcaLrc(ini, false) + texto + "\n"
            }
        }
    } catch (_: Exception) { "" }

    private fun neteaseLetra(titulo: String, artista: String, dur: Double): Letra? {
        val (titulos, arts) = variantes(titulo, artista)
        for (t in titulos) for (a in arts) {
            try {
                val res = textoNetease("https://music.163.com/api/cloudsearch/pc?type=1&limit=8&offset=0&s=" + q("$a $t".trim()))?.let { JSONObject(it) } ?: continue
                val songs = res.optJSONObject("result")?.optJSONArray("songs") ?: continue
                // Antes bastaba una duración a ±6 s para aceptar CUALQUIER canción de la búsqueda (así llegaba la letra de otra del
                // mismo artista). Ahora: título exacto, artista y duración
                val c = (0 until songs.length()).map { songs.getJSONObject(it) }
                    .filter { o ->
                        val ars = (0 until (o.optJSONArray("ar")?.length() ?: 0)).map { k -> o.optJSONArray("ar")?.optJSONObject(k)?.optString("name") }
                        cuadra(o.optString("name"), ars, o.optDouble("dt", 0.0) / 1000, titulos, artista, dur)
                    }
                    .map { o ->
                        val dCand = o.optDouble("dt", 0.0) / 1000
                        val peso = if (dur > 0) Math.abs(dCand - dur) else if (dCand >= 60.0) 0.0 else 999.0
                        peso to o
                    }
                    .minByOrNull { it.first } ?: continue
                val j = textoNetease("https://music.163.com/api/song/lyric?id=${c.second.optLong("id")}&lv=1&kv=1&tv=-1&yv=1")?.let { JSONObject(it) } ?: continue
                var sinc = j.optJSONObject("lrc")?.optString("lyric", "") ?: ""
                // con tiempos por palabra (karaoke) cuando la fuente los trae; si no, por línea como siempre
                val porPalabra = parsearLRC(yrcALrc(j.optJSONObject("yrc")?.optString("lyric", ""))).let { ls ->
                    if (ls.count { it.palabras.isNotEmpty() } >= 3) yrcALrc(j.optJSONObject("yrc")?.optString("lyric", "")) else ""
                }
                if (porPalabra.isNotEmpty()) sinc = porPalabra
                if (parsearLRC(sinc).isNotEmpty()) return Letra(sinc, "", j.optJSONObject("tlyric")?.optString("lyric", "") ?: "", "NetEase")
            } catch (_: Exception) {}
        }
        return null
    }

    /** Tercera fuente con tiempos, abierta y sin llaves: busca la canción y baja su letra en formato LRC (viene en base64). */
    private fun kugouLetra(titulo: String, artista: String, dur: Double): Letra? {
        val (titulos, arts) = variantes(titulo, artista)
        for (t in titulos) for (a in arts) {
            try {
                val res = texto("https://mobileservice.kugou.com/api/v3/search/song?format=json&page=1&pagesize=6&keyword=" + q("$a $t".trim()))?.let { JSONObject(it) } ?: continue
                val info = res.optJSONObject("data")?.optJSONArray("info") ?: continue
                val c = (0 until info.length()).map { info.getJSONObject(it) }
                    .firstOrNull { cuadra(it.optString("songname"), listOf(it.optString("singername")), it.optDouble("duration", 0.0), titulos, artista, dur, 6.0) } ?: continue
                val b = texto("https://lyrics.kugou.com/search?ver=1&man=yes&client=pc&keyword=&duration=${Math.round(c.optDouble("duration") * 1000)}&hash=${c.optString("hash")}")?.let { JSONObject(it) } ?: continue
                val cand = b.optJSONArray("candidates")?.optJSONObject(0) ?: continue
                val d = texto("https://lyrics.kugou.com/download?ver=1&client=pc&fmt=lrc&charset=utf8&id=${cand.optString("id")}&accesskey=${cand.optString("accesskey")}")?.let { JSONObject(it) } ?: continue
                val lrc = String(android.util.Base64.decode(d.optString("content"), android.util.Base64.DEFAULT), Charsets.UTF_8).removePrefix("﻿")
                if (parsearLRC(lrc).size >= 3) return Letra(lrc, "", fuente = "Kugou")
            } catch (_: Exception) {}
        }
        return null
    }

    private val CLAVE_KRC = intArrayOf(0x40, 0x47, 0x61, 0x77, 0x5E, 0x32, 0x74, 0x47, 0x51, 0x36, 0x31, 0x2D, 0xCE, 0xD2, 0x6E, 0x69)

    /** KRC de Kugou ya sin base64: se saltan los 4 bytes «krc1», XOR cíclico con la clave pública fija y descompresión zlib → texto UTF-8. null si no es válido. */
    internal fun krcDecodificar(datos: ByteArray): String? = try {
        if (datos.size <= 4) null
        else {
            val x = ByteArray(datos.size - 4) { i -> (datos[i + 4].toInt() xor CLAVE_KRC[i % CLAVE_KRC.size]).toByte() }
            val inf = java.util.zip.Inflater()
            inf.setInput(x)
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(8192)
            while (!inf.finished()) {
                val n = inf.inflate(buf)
                if (n == 0 && (inf.needsInput() || inf.needsDictionary())) break
                out.write(buf, 0, n)
            }
            inf.end()
            String(out.toByteArray(), Charsets.UTF_8).removePrefix("\uFEFF").takeIf { it.isNotBlank() }
        }
    } catch (_: Exception) { null }

    /**
     * KRC → LRC mejorado. Cada línea «[inicio,dur]<desp,dur,0>carácter…»: aquí el primer número de cada palabra es el
     * DESPLAZAMIENTO desde el inicio de la línea (en YRC era absoluto), así que el instante de la palabra = inicio de línea + desplazamiento.
     * Las líneas de metadatos ([ti:], [ar:], [by:]…) no encajan y se descartan.
     */
    internal fun krcALrc(krc: String?): String {
        if (krc.isNullOrBlank()) return ""
        val linea = Regex("^\\[(\\d+),(\\d+)](.*)$")
        val pal = Regex("<(\\d+),(\\d+),\\d+>")
        val sb = StringBuilder()
        for (l in krc.split('\n')) {
            val m = linea.find(l.trim()) ?: continue
            val ini = m.groupValues[1].toLong()
            val cuerpo = m.groupValues[3]
            val tags = pal.findAll(cuerpo).toList()
            if (tags.isEmpty()) continue
            sb.append(marcaLrc(ini, false))
            tags.forEachIndexed { k, g ->
                val fin = if (k + 1 < tags.size) tags[k + 1].range.first else cuerpo.length
                sb.append(marcaLrc(ini + g.groupValues[1].toLong(), true)).append(cuerpo.substring(g.range.last + 1, fin))
            }
            sb.append('\n')
        }
        return sb.toString()
    }

    /** Kugou por palabra: la misma búsqueda de candidatos (id + accesskey) pero bajando el KRC. La duración se valida DESPUÉS (±10 s): pasarla en la búsqueda filtra duro. */
    private fun kugouKaraoke(titulo: String, artista: String, dur: Double): Letra? {
        val (titulos, arts) = variantes(titulo, artista)
        for (t in titulos) for (a in arts) {
            try {
                // Kugou solo encuentra con «Artista - Título» (con guion); sin él devuelve cero candidatos
                val clave = if (a.isNotEmpty()) "$a - $t" else t
                val b = texto("https://lyrics.kugou.com/search?ver=1&man=yes&client=pc&keyword=" + q(clave))?.let { JSONObject(it) } ?: continue
                val cs = b.optJSONArray("candidates") ?: continue
                // Antes bastaba con que coincidiera el artista: también ahí entraba otra canción suya
                val cands = (0 until cs.length()).map { cs.getJSONObject(it) }.filter { c ->
                    cuadra(c.optString("song"), listOf(c.optString("singer")), c.optDouble("duration", 0.0) / 1000, titulos, artista, dur)
                }
                for (cand in cands.take(4)) {
                    val d = texto("https://lyrics.kugou.com/download?ver=1&client=pc&fmt=krc&charset=utf8&id=${cand.optString("id")}&accesskey=${cand.optString("accesskey")}")?.let { JSONObject(it) } ?: continue
                    val bytes = try { android.util.Base64.decode(d.optString("content"), android.util.Base64.DEFAULT) } catch (_: Exception) { continue }
                    val lrc = krcALrc(krcDecodificar(bytes))
                    if (parsearLRC(lrc).count { it.palabras.isNotEmpty() } >= 3) return Letra(lrc, "", fuente = "Kugou")
                }
            } catch (_: Exception) {}
        }
        return null
    }

    private const val UA_WEB = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    private fun textoConCabeceras(url: String, cabeceras: Map<String, String> = emptyMap()): String? = try {
        val b = Request.Builder().url(url).header("User-Agent", UA_WEB)
        for ((k, v) in cabeceras) b.header(k, v)
        cliente.newCall(b.build()).execute().use { r -> if (r.isSuccessful) r.body?.string() else null }
    } catch (_: Exception) { null }

    private fun postJson(url: String, cuerpo: JSONObject, cabeceras: Map<String, String> = emptyMap()): String? = try {
        val media = "application/json; charset=utf-8".toMediaType()
        val b = Request.Builder().url(url).header("User-Agent", UA_WEB).post(cuerpo.toString().toRequestBody(media))
        for ((k, v) in cabeceras) b.header(k, v)
        cliente.newCall(b.build()).execute().use { r -> if (r.isSuccessful) r.body?.string() else null }
    } catch (_: Exception) { null }

    internal fun desescaparHtml(s: String): String = s
        .replace(Regex("<br\\s*/?>", RegexOption.IGNORE_CASE), "\n")
        .replace(Regex("<[^>]+>"), "")
        .replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
        .replace("&quot;", "\"").replace("&#39;", "'").replace("&apos;", "'")
        .replace("&#x27;", "'").replace("&nbsp;", " ")

    /** Cuarta fuente sincronizada: QQ Music (búsqueda smartbox_new + letra LRC con tiempos y traducción si existe). */
    private fun qqLetra(titulo: String, artista: String, dur: Double): Letra? {
        val (titulos, arts) = variantes(titulo, artista)
        val hdr = mapOf("Referer" to "https://y.qq.com/")
        for (t in titulos) for (a in arts) {
            try {
                val raw = textoConCabeceras("https://c.y.qq.com/splcloud/fcgi-bin/smartbox_new.fcg?key=${q("$a $t".trim())}&format=json", hdr) ?: continue
                val songs = JSONObject(raw).optJSONObject("data")?.optJSONObject("song")?.optJSONArray("itemlist") ?: continue
                for (i in 0 until songs.length()) {
                    val s = songs.getJSONObject(i)
                    val name = desescaparHtml(s.optString("name"))
                    val singer = desescaparHtml(s.optString("singer"))
                    val mid = s.optString("mid").takeIf { it.isNotBlank() } ?: continue
                    if (!mismoTitulo(name, titulos)) continue
                    if (artista.isNotBlank() && singer.isNotBlank() && !mismoArtista(listOf(singer), artista)) {
                        val anyMatch = arts.any { it.isNotBlank() && mismoArtista(listOf(singer), it) }
                        if (!anyMatch) continue
                    }
                    val lrcRaw = textoConCabeceras("https://c.y.qq.com/lyric/fcgi-bin/fcg_query_lyric_new.fcg?songmid=${q(mid)}&format=json&nobase64=1", hdr) ?: continue
                    val lj = JSONObject(lrcRaw)
                    val lrc = desescaparHtml(lj.optString("lyric", "")).removePrefix("\uFEFF").trim()
                    if (parsearLRC(lrc).size >= 3) {
                        val trad = desescaparHtml(lj.optString("trans", "")).trim()
                        return Letra(lrc, "", trad, "QQ Music")
                    }
                }
            } catch (_: Exception) {}
        }
        return null
    }

    /** Quinta fuente sincronizada: Kuwo (búsqueda r.s + newh5 lrclist con marcas en segundos). */
    private fun kuwoLetra(titulo: String, artista: String, dur: Double): Letra? {
        val (titulos, arts) = variantes(titulo, artista)
        for (t in titulos) for (a in arts) {
            try {
                val raw = textoConCabeceras("https://search.kuwo.cn/r.s?all=${q("$a $t".trim())}&ft=music&rformat=json&encoding=utf8&rn=6&pn=0&vipver=1") ?: continue
                val j = JSONObject(raw.replace('\'', '"'))
                val arr = j.optJSONArray("abslist") ?: continue
                for (i in 0 until arr.length()) {
                    val s = arr.getJSONObject(i)
                    val songName = desescaparHtml(s.optString("SONGNAME"))
                    val artName = desescaparHtml(s.optString("ARTIST"))
                    val dCand = s.optDouble("DURATION", 0.0)
                    if (!cuadra(songName, listOf(artName), dCand, titulos, artista, dur)) continue
                    val rid = s.optString("MUSICRID").removePrefix("MUSIC_").trim().takeIf { it.isNotEmpty() } ?: continue
                    val lRaw = textoConCabeceras("https://m.kuwo.cn/newh5/singles/songinfoandlrc?musicId=${q(rid)}") ?: continue
                    val lrclist = JSONObject(lRaw).optJSONObject("data")?.optJSONArray("lrclist") ?: continue
                    val sb = StringBuilder()
                    for (k in 0 until lrclist.length()) {
                        val row = lrclist.getJSONObject(k)
                        val tSec = row.optString("time").toDoubleOrNull() ?: continue
                        val line = desescaparHtml(row.optString("lineLyric")).trim()
                        if (line.isBlank()) continue
                        val ms = Math.round(tSec * 1000.0).coerceAtLeast(0L)
                        sb.append(marcaLrc(ms, false)).append(line).append('\n')
                    }
                    val lrc = sb.toString()
                    if (parsearLRC(lrc).size >= 3) return Letra(lrc, "", fuente = "Kuwo")
                }
            } catch (_: Exception) {}
        }
        return null
    }

    /** Sexta fuente sincronizada: LrcApi (api.lrc.cx). */
    private fun lrcApiLetra(titulo: String, artista: String, dur: Double): Letra? {
        if (esTituloGenerico(titulo)) return null
        val (titulos, arts) = variantes(titulo, artista)
        for (t in titulos.take(3)) for (a in arts.take(3)) {
            if (t.isBlank() || esTituloGenerico(t)) continue
            try {
                val url = buildString {
                    append("https://api.lrc.cx/lyrics?title=").append(q(t))
                    if (a.isNotBlank()) append("&artist=").append(q(a))
                }
                val raw = textoConCabeceras(url)?.trim()?.takeIf { it.length > 40 && !it.startsWith("<") && !it.contains("\"code\":404") } ?: continue
                val cand = when {
                    parsearLRC(raw).size >= 3 -> Letra(raw, "", fuente = "LrcApi")
                    raw.lines().count { it.isNotBlank() } >= 5 -> Letra("", raw, fuente = "LrcApi")
                    else -> null
                }
                if (cand != null && letraEsValidaParaPista(cand, titulo, artista, dur)) return cand
            } catch (_: Exception) {}
        }
        return null
    }

    /** Séptima fuente: YouTube Music interno (next ANDROID_MUSIC -> browseId MPLYt... -> timedLyricsData; usa videoId directo si se conoce). */
    private fun ytMusicLetra(titulo: String, artista: String, videoId: String? = null, dur: Double = 0.0): Letra? {
        val esJa = esPistaJaponesa(titulo, artista)
        val ctx = JSONObject().put("client", JSONObject().put("clientName", "ANDROID_MUSIC").put("clientVersion", "7.02.52").put("hl", if (esJa) "ja" else "es").put("gl", if (esJa) "JP" else "US"))
        val candidatos = ArrayList<String>()
        if (!videoId.isNullOrBlank()) candidatos += videoId
        if (candidatos.isEmpty()) {
            val (titulos, arts) = variantes(titulo, artista)
            val ctxWeb = JSONObject().put("client", JSONObject().put("clientName", "WEB_REMIX").put("clientVersion", "1.20241120.01.00").put("hl", if (esJa) "ja" else "es").put("gl", if (esJa) "JP" else "US"))
            val qStr = listOfNotNull(arts.firstOrNull { it.isNotBlank() }, titulos.firstOrNull()).joinToString(" ").trim()
            if (qStr.isNotEmpty()) {
                val sRaw = postJson("https://music.youtube.com/youtubei/v1/search?prettyPrint=false",
                    JSONObject().put("context", ctxWeb).put("query", qStr))
                if (sRaw != null) {
                    Regex("\"videoId\"\\s*:\\s*\"([A-Za-z0-9_-]{11})\"").findAll(sRaw)
                        .map { it.groupValues[1] }.distinct().take(2).forEach { candidatos += it }
                }
            }
        }
        for (vid in candidatos.distinct()) {
            try {
                val nextRaw = postJson("https://music.youtube.com/youtubei/v1/next?prettyPrint=false",
                    JSONObject().put("context", ctx).put("videoId", vid)) ?: continue
                val bid = Regex("\"browseId\"\\s*:\\s*\"(MPLYt[^\"]+)\"").find(nextRaw)?.groupValues?.get(1) ?: continue
                val bRaw = postJson("https://music.youtube.com/youtubei/v1/browse?prettyPrint=false",
                    JSONObject().put("context", ctx).put("browseId", bid)) ?: continue
                val j = JSONObject(bRaw)
                val lrcSb = StringBuilder()
                val planas = ArrayList<String>()
                fun extraer(n: Any?) {
                    when (n) {
                        is JSONObject -> {
                            val td = n.optJSONArray("timedLyricsData")
                            if (td != null) {
                                for (i in 0 until td.length()) {
                                    val row = td.optJSONObject(i) ?: continue
                                    val tx = row.optString("lyricLine").trim()
                                    val ms = row.optJSONObject("cueRange")?.optLong("startTimeMilliseconds", -1L) ?: -1L
                                    if (ms >= 0L && tx.isNotBlank()) lrcSb.append(marcaLrc(ms, false)).append(tx).append('\n')
                                    if (tx.isNotBlank()) planas += tx
                                }
                            }
                            val desc = n.optJSONObject("description")?.optJSONArray("runs")?.let { arr ->
                                (0 until arr.length()).joinToString("") { arr.optJSONObject(it)?.optString("text", "") ?: "" }.trim()
                            }
                            if (!desc.isNullOrBlank() && planas.isEmpty()) desc.lines().filter { it.isNotBlank() }.forEach { planas += it }
                            val it = n.keys()
                            while (it.hasNext()) extraer(n.opt(it.next()))
                        }
                        is JSONArray -> for (i in 0 until n.length()) extraer(n.opt(i))
                    }
                }
                extraer(j)
                val lrc = lrcSb.toString()
                val cand = when {
                    parsearLRC(lrc).size >= 3 -> Letra(lrc, planas.joinToString("\n"), fuente = "YT Music")
                    planas.size >= 4 -> Letra("", planas.joinToString("\n"), fuente = "YT Music")
                    else -> null
                }
                if (cand != null && letraEsValidaParaPista(cand, titulo, artista, dur)) return cand
            } catch (_: Exception) {}
        }
        return null
    }

    /** Octava fuente (plana): Genius (API pública de búsqueda + extracción limpia del cuerpo de letra). */
    private fun geniusLetra(titulo: String, artista: String): Letra? {
        val (titulos, arts) = variantes(titulo, artista)
        for (t in titulos.take(3)) for (a in arts.take(2)) {
            try {
                val query = "$a $t".trim()
                val raw = textoConCabeceras("https://genius.com/api/search/multi?q=${q(query)}") ?: continue
                val secs = JSONObject(raw).optJSONObject("response")?.optJSONArray("sections") ?: continue
                var url: String? = null
                for (i in 0 until secs.length()) {
                    val sec = secs.optJSONObject(i) ?: continue
                    if (sec.optString("type") !in listOf("song", "top_hit")) continue
                    val hits = sec.optJSONArray("hits") ?: continue
                    for (k in 0 until hits.length()) {
                        val h = hits.optJSONObject(k) ?: continue
                        if (h.optString("type") != "song") continue
                        val res = h.optJSONObject("result") ?: continue
                        if (!mismoTitulo(res.optString("title"), titulos)) continue
                        val pa = res.optJSONObject("primary_artist")?.optString("name")
                        if (artista.isNotBlank() && !pa.isNullOrBlank() && !mismoArtista(listOf(pa), artista) && arts.none { it.isNotBlank() && mismoArtista(listOf(pa), it) }) continue
                        url = res.optString("url").takeIf { it.startsWith("http") }
                        if (url != null) break
                    }
                    if (url != null) break
                }
                if (url == null) continue
                val html = textoConCabeceras(url) ?: continue
                val partes = Regex("<div[^>]*data-lyrics-container=\"true\"[^>]*>(.*?)</div>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
                    .findAll(html).map { desescaparHtml(it.groupValues[1]).replace(Regex("\n{3,}"), "\n\n").trim() }
                    .filter { it.isNotBlank() }.toList()
                val txt = partes.joinToString("\n\n").trim()
                if (txt.lines().count { it.isNotBlank() } >= 5) return Letra("", txt, fuente = "Genius")
            } catch (_: Exception) {}
        }
        return null
    }

    /** Novena fuente (plana): PetitLyrics web. */
    private fun petitWebLetra(titulo: String, artista: String): Letra? {
        val (titulos, arts) = variantes(titulo, artista)
        for (t in titulos.take(3)) {
            try {
                val url = buildString {
                    append("https://petitlyrics.com/search_lyrics?title=").append(q(t))
                    val a = arts.firstOrNull { it.isNotBlank() }
                    if (a != null) append("&artist=").append(q(a))
                }
                val html = textoConCabeceras(url) ?: continue
                val id = Regex("href=\"/lyrics/(\\d+)\"").find(html)?.groupValues?.get(1) ?: continue
                val h2 = textoConCabeceras("https://petitlyrics.com/lyrics/$id") ?: continue
                val crudo = Regex("<canvas[^>]*id=\"lyrics\"[^>]*>(.*?)</canvas>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
                    .find(h2)?.groupValues?.get(1) ?: continue
                val txt = desescaparHtml(crudo).replace("\r", "").trim()
                if (txt.lines().count { it.isNotBlank() } >= 5) return Letra("", txt, fuente = "PetitLyrics")
            } catch (_: Exception) {}
        }
        return null
    }

    /** Décima fuente (plana): AZLyrics. */
    private fun azLyricsLetra(titulo: String, artista: String): Letra? {
        val (titulos, arts) = variantes(titulo, artista)
        val limpiaSlug: (String) -> String = { s -> s.lowercase().replace(Regex("^the\\s+"), "").replace(Regex("[^a-z0-9]"), "") }
        for (a in arts.take(2)) {
            val aSlug = limpiaSlug(a)
            if (aSlug.isEmpty()) continue
            for (t in titulos.take(2)) {
                val tSlug = limpiaSlug(t)
                if (tSlug.isEmpty()) continue
                try {
                    val html = textoConCabeceras("https://www.azlyrics.com/lyrics/$aSlug/$tSlug.html") ?: continue
                    val body = Regex("<!-- Usage of azlyrics\\.com content[^>]*-->(.*?)</div>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
                        .find(html)?.groupValues?.get(1) ?: continue
                    val txt = desescaparHtml(body).replace("\r", "").trim()
                    if (txt.lines().count { it.isNotBlank() } >= 5) return Letra("", txt, fuente = "AZLyrics")
                } catch (_: Exception) {}
            }
        }
        return null
    }

    private fun ovhLetra(titulo: String, artista: String): Letra? {
        val (titulos, arts) = variantes(titulo, artista)
        for (t in titulos) for (a in arts) {
            if (a.isEmpty()) continue
            try {
                val l = texto("https://api.lyrics.ovh/v1/${q(a)}/${q(t)}")?.let { JSONObject(it) }?.optString("lyrics", "")?.replace("\r", "")?.trim()
                if (l != null && l.length > 20) return Letra("", l, fuente = "lyrics.ovh")
            } catch (_: Exception) {}
        }
        return null
    }

    /** 11 fuentes reales verificadas en vivo (6 sincronizadas + 5 planas/mixtas). Nunca mostrar sus nombres en la interfaz. */
    internal val FUENTES_VERIFICADAS = listOf(
        "lrclib", "netease", "kugou", "qqmusic", "kuwo", "lrcapi",
        "ytmusic", "genius", "petitlyrics", "azlyrics", "lyricsovh"
    )

    /** ¿La letra sincronizada trae tiempos por palabra en alguna línea? */
    internal fun tienePalabras(l: Letra?): Boolean = l != null && parsearLRC(l.sincronizada).any { it.palabras.isNotEmpty() }

    /** ¿Trae líneas sincronizadas con timestamp? */
    internal fun tieneSincronizada(l: Letra?): Boolean = l != null && parsearLRC(l.sincronizada).isNotEmpty()

    /**
     * Cadena original (conservada para compatibilidad de pruebas unitarias existentes).
     */
    internal fun cadena(lrclib: () -> Letra?, netease: () -> Letra?, kugou: () -> Letra?, ovh: () -> Letra?, kugouKrc: () -> Letra? = { null }): Letra? {
        val l = try { lrclib() } catch (_: Exception) { null }
        if (tienePalabras(l)) return l
        val n = try { netease() } catch (_: Exception) { null }
        if (n != null && tienePalabras(n)) return Letra(n.sincronizada, l?.plana ?: "", n.traduccion, n.fuente)
        val k = try { kugouKrc() } catch (_: Exception) { null }
        if (k != null && tienePalabras(k)) return Letra(k.sincronizada, l?.plana ?: "", n?.traduccion ?: "", k.fuente)
        if (l != null && parsearLRC(l.sincronizada).isNotEmpty()) return l
        if (n != null) return Letra(n.sincronizada, l?.plana ?: "", n.traduccion, n.fuente)
        try { kugou()?.let { k2 -> return Letra(k2.sincronizada, l?.plana ?: "", k2.traduccion, k2.fuente) } } catch (_: Exception) {}
        if (l != null) return l
        return try { ovh() } catch (_: Exception) { null }
    }

    /**
     * Cadena priorizada de todas las fuentes:
     * 1. Busca primero sincronizada por palabra (karaoke) y sincronizada por línea en todas las fuentes de tiempos;
     * 2. Una letra plana NUNCA detiene ni pisa la búsqueda de sincronizada (se guarda como respaldo);
     * 3. Si ninguna fuente de tiempos respondió con sincronizada, devuelve el mejor respaldo plano encontrado.
     */
    internal fun cadenaAmpliada(sincronizadas: List<() -> Letra?>, planas: List<() -> Letra?>): Letra? {
        var mejorLinea: Letra? = null
        var mejorPlana: Letra? = null
        var tradExtra = ""
        fun recogerRespaldo(cand: Letra?) {
            if (cand == null) return
            if (tradExtra.isBlank() && cand.traduccion.isNotBlank()) tradExtra = cand.traduccion
            if (mejorPlana == null && cand.plana.isNotBlank()) mejorPlana = cand
        }
        for (src in sincronizadas) {
            val cand = try { src() } catch (_: Exception) { null } ?: continue
            recogerRespaldo(cand)
            if (tienePalabras(cand)) {
                val p = mejorPlana?.plana?.takeIf { cand.plana.isBlank() } ?: cand.plana
                val t = cand.traduccion.ifBlank { tradExtra }
                return Letra(cand.sincronizada, p, t, cand.fuente)
            }
            if (mejorLinea == null && tieneSincronizada(cand)) mejorLinea = cand
        }
        if (mejorLinea != null) {
            val p = mejorPlana?.plana?.takeIf { mejorLinea!!.plana.isBlank() } ?: mejorLinea!!.plana
            val t = mejorLinea!!.traduccion.ifBlank { tradExtra }
            return Letra(mejorLinea!!.sincronizada, p, t, mejorLinea!!.fuente)
        }
        for (src in planas) {
            val cand = try { src() } catch (_: Exception) { null } ?: continue
            recogerRespaldo(cand)
            if (tieneSincronizada(cand)) return Letra(cand.sincronizada, mejorPlana?.plana ?: cand.plana, cand.traduccion.ifBlank { tradExtra }, cand.fuente)
            if (cand.plana.isNotBlank()) return Letra("", cand.plana, cand.traduccion.ifBlank { tradExtra }, cand.fuente)
        }
        return mejorPlana
    }

    fun buscar(titulo: String, artista: String, durSeg: Double, videoId: String? = null): Letra? {
        if (esTituloGenerico(titulo)) return null
        fun validar(cand: Letra?): Letra? = cand?.takeIf { letraEsValidaParaPista(it, titulo, artista, durSeg) }
        var cacheLrclib: Letra? = null
        val lrclibUnaVez: () -> Letra? = { cacheLrclib ?: validar(lrclibLetra(titulo, artista, durSeg)).also { cacheLrclib = it } }
        var cacheYt: Letra? = null
        val ytUnaVez: () -> Letra? = { cacheYt ?: validar(ytMusicLetra(titulo, artista, videoId, durSeg)).also { cacheYt = it } }
        val l = cadenaAmpliada(
            sincronizadas = listOf(
                lrclibUnaVez,
                { validar(neteaseLetra(titulo, artista, durSeg)) },
                { validar(kugouKaraoke(titulo, artista, durSeg)) },
                { validar(kugouLetra(titulo, artista, durSeg)) },
                { validar(qqLetra(titulo, artista, durSeg)) },
                { validar(kuwoLetra(titulo, artista, durSeg)) },
                { validar(lrcApiLetra(titulo, artista, durSeg)) },
                ytUnaVez
            ),
            planas = listOf(
                ytUnaVez,
                { validar(geniusLetra(titulo, artista)) },
                { validar(petitWebLetra(titulo, artista)) },
                { validar(azLyricsLetra(titulo, artista)) },
                { validar(ovhLetra(titulo, artista)) }
            )
        ) ?: return null
        val titulos = variantes(titulo, artista).first
        return Letra(quitarCreditos(l.sincronizada, titulos, artista), l.plana.lines().filterNot { esCredito(it) }.joinToString("\n").trim(),
            quitarCreditos(l.traduccion), l.fuente)
    }

    /** Gancho interno de pruebas para simular la respuesta del traductor sin red. */
    @Volatile internal var traductorHttp: ((String, String) -> String?)? = null
    @Volatile internal var buscadorOverride: ((PistaLetra) -> Letra?)? = null
    @Volatile internal var traductorOverride: ((List<String>, String) -> List<String>?)? = null

    internal fun parsearRespuestaTraductor(r: String): String? = try {
        val arr = JSONArray(r).getJSONArray(0)
        (0 until arr.length()).joinToString("") { arr.getJSONArray(it).optString(0, "") }
    } catch (_: Exception) { null }

    private fun traducirTrozo(trozo: List<String>, destino: String): List<String>? {
        if (trozo.isEmpty()) return emptyList()
        val limpias = trozo.map { it.replace("\r", " ").replace("\n", " ").trim() }
        if (limpias.all { it.isEmpty() || it == "♪" }) return limpias.map { if (it == "♪") "♪" else "" }
        val marcadas = limpias.map { it.ifBlank { "·" } }
        val consulta = marcadas.joinToString("\n")
        val raw = traductorHttp?.invoke(consulta, destino)
            ?: texto("https://translate.googleapis.com/translate_a/single?client=gtx&sl=auto&tl=$destino&dt=t&q=" + q(consulta))
            ?: return null
        val todo = parsearRespuestaTraductor(raw) ?: return null
        val partes = todo.split("\n")
        if (partes.size == marcadas.size) {
            return marcadas.indices.map { k -> if (marcadas[k] == "·") "" else partes[k].trim() }
        }
        if (marcadas.size == 1) {
            return listOf(if (marcadas[0] == "·") "" else todo.replace("\n", " ").trim())
        }
        val mid = marcadas.size / 2
        val izq = traducirTrozo(limpias.subList(0, mid), destino) ?: return null
        val der = traducirTrozo(limpias.subList(mid, limpias.size), destino) ?: return null
        return izq + der
    }

    /** Traduce líneas al idioma [destino] ("es" por defecto); devuelve lista del mismo largo o null si falla la red. */
    fun traducir(lineas: List<String>, destino: String = "es"): List<String>? {
        traductorOverride?.let { return it(lineas, destino) }
        if (lineas.isEmpty()) return emptyList()
        val out = ArrayList<String>(lineas.size)
        var i = 0
        while (i < lineas.size) {
            val trozo = mutableListOf<String>()
            var largo = 0
            while (i < lineas.size && (trozo.isEmpty() || largo < 1400)) {
                val t = lineas[i].replace("\r", " ").replace("\n", " ").trim()
                trozo.add(t)
                largo += q(t.ifBlank { "·" }).length + 3
                i++
            }
            val res = traducirTrozo(trozo, destino) ?: return null
            out.addAll(res)
        }
        return out
    }

    private fun esNoLatino(c: Char): Boolean {
        val code = c.code
        return code in 0x3040..0x30FF || code in 0x4E00..0x9FFF || code in 0x3400..0x4DBF ||
            code in 0xAC00..0xD7AF || code in 0x0400..0x04FF || code in 0x0600..0x06FF ||
            code in 0x0900..0x097F || code in 0x0E00..0x0E7F
    }

    /**
     * Comprueba si [traduccion] ya sirve para [destino] sin llamar al traductor (por ejemplo, viene ya traducida
     * al español desde caché o LRC bilingüe; en cambio descarta las traducciones en chino de fuentes asiáticas cuando
     * el destino es un idioma latino como "es").
     */
    internal fun esTraduccionCompatible(traduccion: String, fuente: String, destino: String): Boolean {
        val sinTags = traduccion.replace(Regex("\\[[^\\]]*]"), "").replace(Regex("<[^>]+>"), "").trim()
        if (sinTags.isBlank()) return false
        val lang = destino.lowercase().substringBefore('-').substringBefore('_')
        if (lang in setOf("es", "en", "pt", "fr", "it", "de")) {
            if (lang == "es" && (fuente.equals("NetEase", true) || fuente.equals("QQ Music", true))) return false
            var letras = 0
            var noLatinas = 0
            for (c in sinTags) {
                if (c.isLetter()) {
                    letras++
                    if (esNoLatino(c)) noLatinas++
                }
            }
            if (letras == 0 || noLatinas * 10 > letras) return false
        }
        return true
    }

    /** Traduce líneas deduplicando textos idénticos (estribillos) y conservando el tamaño y orden exactos. */
    private fun traducirDeduplicado(lineas: List<String>, destino: String): List<String>? {
        if (lineas.isEmpty()) return emptyList()
        val unicas = ArrayList<String>()
        val idxPorTexto = HashMap<String, Int>()
        val mapa = IntArray(lineas.size) { -1 }
        lineas.forEachIndexed { i, raw ->
            val t = raw.replace("\r", " ").replace("\n", " ").trim()
            if (t.isBlank() || t == "♪" || t == "//") {
                mapa[i] = -1
            } else {
                val idx = idxPorTexto.getOrPut(t) { unicas.size.also { unicas.add(t) } }
                mapa[i] = idx
            }
        }
        if (unicas.isEmpty()) return lineas.map { if (it.trim() == "♪") "♪" else "" }
        val tradsUnicas = traducir(unicas, destino) ?: return null
        if (tradsUnicas.size != unicas.size) return null
        return lineas.indices.map { i ->
            val m = mapa[i]
            if (m < 0) "" else tradsUnicas[m]
        }
    }

    /**
     * Genera un [ResultadoDoble] con la letra [letra] y su traducción en [destino] alineada línea por línea
     * al mismo segundo (si [letra.sincronizada] tiene tiempos) o línea a línea en [ResultadoDoble.traduccionPlana].
     * Llamar fuera del hilo de pantalla.
     */
    fun prepararTraduccion(letra: Letra, destino: String = "es", forzarTraducir: Boolean = false): ResultadoDoble {
        var origLrc = letra.sincronizada
        var tradFuente = letra.traduccion
        if (tradFuente.isBlank() && origLrc.isNotBlank()) {
            val (o, t) = separarLrcBilingue(origLrc)
            if (t.isNotBlank()) { origLrc = o; tradFuente = t }
        }
        val orig = parsearLRC(origLrc)
        if (orig.isNotEmpty()) {
            if (!forzarTraducir && esTraduccionCompatible(tradFuente, letra.fuente, destino)) {
                val dobles = alinearDobleLinea(orig, tradFuente)
                val tieneAlguna = dobles.any { it.traduccion.isNotBlank() }
                if (tieneAlguna) {
                    val trads = dobles.map { it.traduccion }
                    val lrcTrad = formatearLRC(orig, trads)
                    val lOut = Letra(origLrc, letra.plana, lrcTrad, letra.fuente)
                    return ResultadoDoble(lOut, dobles, lrcTrad, trads, destino)
                }
            }
            val trads = traducirDeduplicado(orig.map { it.txt }, destino)
            if (trads != null && trads.size == orig.size) {
                val dobles = combinarDobleLinea(orig, trads)
                val lrcTrad = formatearLRC(orig, trads)
                val lOut = Letra(origLrc, letra.plana, lrcTrad, letra.fuente)
                return ResultadoDoble(lOut, dobles, lrcTrad, trads, destino)
            }
            val sinTrad = orig.map { LineaDoble(it.t, it.txt, "", it.palabras) }
            return ResultadoDoble(letra, sinTrad, "", emptyList(), destino)
        }

        val planas = letra.plana.lines().map { it.trim() }.filter { it.isNotBlank() && !esCredito(it) }
        if (planas.isEmpty()) return ResultadoDoble(letra, emptyList(), "", emptyList(), destino)
        if (!forzarTraducir && esTraduccionCompatible(tradFuente, letra.fuente, destino)) {
            val tPlanas = tradFuente.lines().map { it.trim() }.filter { it.isNotBlank() && !esCredito(it) }
            if (tPlanas.size == planas.size) {
                return ResultadoDoble(letra, emptyList(), "", tPlanas, destino)
            }
        }
        val tradPlanas = traducirDeduplicado(planas, destino).orEmpty()
        return ResultadoDoble(letra, emptyList(), "", tradPlanas, destino)
    }

    /** Busca la letra y la devuelve ya preparada con su traducción sincronizada en [destino]. Llamar fuera del hilo de pantalla. */
    fun buscarConTraduccion(
        titulo: String,
        artista: String,
        durSeg: Double,
        videoId: String? = null,
        destino: String = "es"
    ): ResultadoDoble? {
        val l = buscar(titulo, artista, durSeg, videoId) ?: return null
        return prepararTraduccion(l, destino)
    }

    // ---- caché por perfil (se guarda con el perfil y se borra con él) ----
    fun aJson(l: Letra) = JSONObject().put("s", l.sincronizada).put("p", l.plana).put("t", l.traduccion).put("f", l.fuente).toString()
    fun deJson(s: String?): Letra? = try {
        s?.let { JSONObject(it) }?.let { Letra(it.optString("s"), it.optString("p"), it.optString("t"), it.optString("f")) }
    } catch (_: Exception) { null }

    fun resultadoAJson(r: ResultadoDoble): String {
        val arr = JSONArray()
        r.traduccionPlana.forEach { arr.put(it) }
        return JSONObject()
            .put("s", r.letra.sincronizada)
            .put("p", r.letra.plana)
            .put("t", r.traduccionLrc.ifBlank { r.letra.traduccion })
            .put("f", r.letra.fuente)
            .put("tl", r.traduccionLrc)
            .put("tp", arr)
            .put("d", r.destino)
            .toString()
    }

    fun resultadoDeJson(s: String?): ResultadoDoble? = try {
        val o = s?.let { JSONObject(it) } ?: return null
        val tl = o.optString("tl", "")
        val l = Letra(o.optString("s"), o.optString("p"), tl.ifBlank { o.optString("t") }, o.optString("f"))
        val destino = o.optString("d", "es").ifBlank { "es" }
        val tpArr = o.optJSONArray("tp")
        val tp = if (tpArr != null) (0 until tpArr.length()).map { tpArr.optString(it, "") } else emptyList()
        val orig = parsearLRC(l.sincronizada)
        val dobles = when {
            orig.isEmpty() -> emptyList()
            tl.isNotBlank() -> alinearDobleLinea(orig, tl)
            tp.size == orig.size -> combinarDobleLinea(orig, tp)
            esTraduccionCompatible(l.traduccion, l.fuente, destino) -> alinearDobleLinea(orig, l.traduccion)
            else -> orig.map { LineaDoble(it.t, it.txt, "", it.palabras) }
        }
        ResultadoDoble(l, dobles, tl, if (tp.isNotEmpty()) tp else dobles.map { it.traduccion }, destino)
    } catch (_: Exception) { null }

    // ---- precarga en segundo plano para canción actual y siguiente (sin bloquear reproducción) ----
    private class EntradaCache(val durConocida: Double, val resultado: ResultadoDoble?)

    private val lockCache = Any()
    private val cacheDoble = object : LinkedHashMap<String, EntradaCache>(48, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, EntradaCache>?): Boolean = size > 48
    }
    private val enCursoDoble = HashSet<String>()
    private val callbacksDoble = HashMap<String, MutableList<(ResultadoDoble?) -> Unit>>()
    private val seqHilo = AtomicInteger(1)
    private val ejecutorPrecarga by lazy {
        Executors.newFixedThreadPool(2) { r ->
            Thread(r, "sop-letras-${seqHilo.getAndIncrement()}").apply {
                isDaemon = true
                priority = (Thread.NORM_PRIORITY - 1).coerceAtLeast(Thread.MIN_PRIORITY)
            }
        }
    }

    private fun claveCache(clave: String, destino: String) = "$destino|$clave"

    /** Limpia la caché en memoria de resultados dobles (útil en pruebas o al cambiar de perfil). */
    fun limpiarCacheDoble() {
        synchronized(lockCache) {
            cacheDoble.clear()
            callbacksDoble.clear()
        }
    }

    /**
     * Consulta instantánea (sin red) en memoria o en [prefs] del [ResultadoDoble] ya precargado para [clave] y [destino].
     * Si [exigirTraduccion] es true, devuelve null si aún no tiene líneas traducidas.
     */
    fun enCacheDoble(
        clave: String,
        destino: String = "es",
        prefs: SharedPreferences? = null,
        exigirTraduccion: Boolean = false
    ): ResultadoDoble? {
        if (clave.isBlank()) return null
        val k = claveCache(clave, destino)
        val mem = synchronized(lockCache) { cacheDoble[k]?.resultado }
        if (mem != null && (!exigirTraduccion || mem.tieneTraduccion)) return mem
        if (prefs != null) {
            val deTrad = resultadoDeJson(prefs.getString("trad_doble2:$destino:$clave", null))
            if (deTrad != null && (!exigirTraduccion || deTrad.tieneTraduccion)) {
                synchronized(lockCache) { cacheDoble[k] = EntradaCache(1.0, deTrad) }
                return deTrad
            }
            if (!exigirTraduccion) {
                val base = deJson(prefs.getString("letra5:$clave", null))
                if (base != null) {
                    val tradLegacy = if (destino == "es") prefs.getString("trad:$clave", null)?.let { raw ->
                        try { JSONArray(raw).let { a -> (0 until a.length()).map { a.getString(it) } } } catch (_: Exception) { null }
                    } else null
                    val orig = parsearLRC(base.sincronizada)
                    val res = when {
                        orig.isNotEmpty() && tradLegacy != null && tradLegacy.size == orig.size -> {
                            val lrcT = formatearLRC(orig, tradLegacy)
                            ResultadoDoble(base, combinarDobleLinea(orig, tradLegacy), lrcT, tradLegacy, destino)
                        }
                        orig.isNotEmpty() && esTraduccionCompatible(base.traduccion, base.fuente, destino) -> {
                            val dobles = alinearDobleLinea(orig, base.traduccion)
                            val lrcT = formatearLRC(orig, dobles.map { it.traduccion })
                            ResultadoDoble(base, dobles, lrcT, dobles.map { it.traduccion }, destino)
                        }
                        orig.isNotEmpty() -> {
                            ResultadoDoble(base, orig.map { LineaDoble(it.t, it.txt, "", it.palabras) }, "", emptyList(), destino)
                        }
                        else -> ResultadoDoble(base, emptyList(), "", emptyList(), destino)
                    }
                    synchronized(lockCache) { cacheDoble[k] = EntradaCache(1.0, res) }
                    return res
                }
            }
        }
        return null
    }

    private fun construirEmbebida(crudo: String?): Letra? {
        val texto = crudo?.let { quitarCreditos(it) }?.takeIf { it.isNotBlank() } ?: return null
        val (origLrc, tradLrc) = separarLrcBilingue(texto)
        val lineas = parsearLRC(origLrc)
        return if (lineas.isNotEmpty()) {
            Letra(origLrc, lineas.joinToString("\n") { it.txt }, tradLrc, "Del archivo")
        } else {
            Letra("", texto.lines().filterNot { esCredito(it) }.joinToString("\n").trim(), fuente = "Del archivo")
        }
    }

    /**
     * Precarga en segundo plano (sin bloquear reproducción ni hilo de pantalla) la letra y su traducción
     * sincronizada línea por línea para [actual] y opcionalmente [siguiente].
     * - Deduplica trabajos en curso para la misma pista y entrega el resultado a todos los observadores pendientes.
     * - [alEstarActual] puede invocarse primero con la letra original (si la traducción no está en caché) y una segunda
     *   vez en cuanto termina la traducción sincronizada; si ya estaba traducida/en caché, se invoca una sola vez.
     */
    fun precargarCola(
        actual: PistaLetra?,
        siguiente: PistaLetra? = null,
        destino: String = "es",
        incluirTraduccion: Boolean = true,
        prefs: SharedPreferences? = null,
        lectorLocal: ((String) -> String?)? = null,
        alEstarActual: ((ResultadoDoble?) -> Unit)? = null
    ) {
        if (actual != null && actual.clave.isNotBlank()) {
            lanzarPrecargaPista(actual, destino, incluirTraduccion, prefs, lectorLocal, alEstarActual)
        } else {
            alEstarActual?.invoke(null)
        }
        if (siguiente != null && siguiente.clave.isNotBlank() && siguiente.clave != actual?.clave) {
            lanzarPrecargaPista(siguiente, destino, incluirTraduccion, prefs, lectorLocal, null)
        }
    }

    private fun lanzarPrecargaPista(
        pista: PistaLetra,
        destino: String,
        incluirTraduccion: Boolean,
        prefs: SharedPreferences?,
        lectorLocal: ((String) -> String?)?,
        callback: ((ResultadoDoble?) -> Unit)?
    ) {
        val k = claveCache(pista.clave, destino)
        val previaMem = synchronized(lockCache) { cacheDoble[k] }
        val yaCompletaMem = previaMem != null &&
            (previaMem.resultado != null || previaMem.durConocida > 0.0) &&
            (previaMem.resultado == null || !incluirTraduccion || previaMem.resultado.tieneTraduccion ||
                (previaMem.resultado.lineas.isEmpty() && previaMem.resultado.letra.plana.isBlank()))

        if (yaCompletaMem && (pista.durSeg <= 0.0 || previaMem!!.durConocida > 0.0 || previaMem.resultado != null)) {
            callback?.invoke(previaMem!!.resultado)
            return
        }

        val dePrefs = if (prefs != null) enCacheDoble(pista.clave, destino, prefs, exigirTraduccion = false) else null
        if (dePrefs != null && (!incluirTraduccion || dePrefs.tieneTraduccion)) {
            callback?.invoke(dePrefs)
            return
        }
        if (dePrefs != null && callback != null) {
            // Pintar inmediatamente la letra en caché mientras la traducción termina en segundo plano
            callback(dePrefs)
        } else if (previaMem?.resultado != null && callback != null) {
            callback(previaMem.resultado)
        }

        val iniciar: Boolean
        synchronized(lockCache) {
            if (callback != null) callbacksDoble.getOrPut(k) { mutableListOf() }.add(callback)
            iniciar = enCursoDoble.add(k)
        }
        if (!iniciar) return

        ejecutorPrecarga.execute {
            try {
                trabajarPrecargaPista(pista, k, destino, incluirTraduccion, prefs, lectorLocal, dePrefs ?: previaMem?.resultado)
            } catch (_: Throwable) {
                notificarCallbacks(k, null)
            } finally {
                synchronized(lockCache) { enCursoDoble.remove(k) }
            }
        }
    }

    private fun notificarCallbacks(k: String, res: ResultadoDoble?, limpiar: Boolean = true) {
        val lista = synchronized(lockCache) {
            val l = callbacksDoble[k]?.toList().orEmpty()
            if (limpiar) callbacksDoble.remove(k)
            l
        }
        for (cb in lista) {
            try { cb(res) } catch (_: Throwable) {}
        }
    }

    private fun trabajarPrecargaPista(
        pista: PistaLetra,
        k: String,
        destino: String,
        incluirTraduccion: Boolean,
        prefs: SharedPreferences?,
        lectorLocal: ((String) -> String?)?,
        basePrevia: ResultadoDoble?
    ) {
        if (esTituloGenerico(pista.titulo) && pista.letraEmbebida.isNullOrBlank()) {
            notificarCallbacks(k, null)
            return
        }
        var base = basePrevia?.letra
        var esEmbebida = false
        if (base == null) {
            val crudoLocal = pista.letraEmbebida ?: try { lectorLocal?.invoke(pista.clave) } catch (_: Throwable) { null }
            val embebida = construirEmbebida(crudoLocal)
            val guardada = prefs?.let { deJson(it.getString("letra5:${pista.clave}", null)) }
                ?.takeIf { letraEsValidaParaPista(it, pista.titulo, pista.artista, pista.durSeg) }
            if (embebida != null && embebida.sincronizada.isNotBlank()) {
                esEmbebida = true
                val conPalabras = guardada?.takeIf { tienePalabras(it) && !tienePalabras(embebida) }
                base = conPalabras ?: embebida
            } else {
                base = guardada?.takeIf { embebida == null || it.sincronizada.isNotBlank() } ?: embebida
            }
        }

        // Si no hay letra o falta karaoke/sincronización, buscar en la red (respetando buscadorOverride en pruebas)
        if (base == null || (!tienePalabras(base) && pista.durSeg > 0.0 && base.sincronizada.isBlank())) {
            val buscada = try {
                buscadorOverride?.invoke(pista) ?: buscar(pista.titulo, pista.artista, pista.durSeg, pista.videoId)
            } catch (_: Throwable) { null }
            val buscadaValida = buscada?.takeIf {
                buscadorOverride != null || letraEsValidaParaPista(it, pista.titulo, pista.artista, pista.durSeg)
            }
            if (buscadaValida != null) {
                val mejora = base == null || tienePalabras(buscadaValida) || (base.sincronizada.isBlank() && buscadaValida.sincronizada.isNotBlank())
                if (mejora) {
                    base = buscadaValida
                    esEmbebida = false
                    if (prefs != null && pista.durSeg > 0.0) {
                        prefs.edit().putString("letra5:${pista.clave}", aJson(buscadaValida)).apply()
                    }
                }
            }
        }

        if (base == null) {
            if (pista.durSeg > 0.0) synchronized(lockCache) { cacheDoble[k] = EntradaCache(pista.durSeg, null) }
            notificarCallbacks(k, null)
            return
        }

        val orig = parsearLRC(base.sincronizada)
        val yaTieneTrad = esTraduccionCompatible(base.traduccion, base.fuente, destino)
        if (!incluirTraduccion || yaTieneTrad) {
            val res = if (yaTieneTrad) prepararTraduccion(base, destino) else ResultadoDoble(
                base,
                orig.map { LineaDoble(it.t, it.txt, "", it.palabras) },
                "",
                emptyList(),
                destino
            )
            synchronized(lockCache) { cacheDoble[k] = EntradaCache(pista.durSeg, res) }
            if (prefs != null && res.tieneTraduccion && (pista.durSeg > 0.0 || esEmbebida)) {
                prefs.edit().putString("trad_doble2:$destino:${pista.clave}", resultadoAJson(res)).apply()
            }
            notificarCallbacks(k, res)
            return
        }

        // Entregar la letra original enseguida si todavía no estaba pintada, y luego traducir sin frenar
        val inicial = ResultadoDoble(base, orig.map { LineaDoble(it.t, it.txt, "", it.palabras) }, "", emptyList(), destino)
        synchronized(lockCache) { cacheDoble[k] = EntradaCache(pista.durSeg, inicial) }
        if (basePrevia == null) notificarCallbacks(k, inicial, limpiar = false)

        val traducida = prepararTraduccion(base, destino)
        synchronized(lockCache) { cacheDoble[k] = EntradaCache(pista.durSeg, traducida) }
        if (prefs != null && traducida.tieneTraduccion && (pista.durSeg > 0.0 || esEmbebida)) {
            prefs.edit().putString("trad_doble2:$destino:${pista.clave}", resultadoAJson(traducida)).apply()
        }
        if (traducida.tieneTraduccion) {
            notificarCallbacks(k, traducida)
        } else {
            synchronized(lockCache) { callbacksDoble.remove(k) }
        }
    }

    // ---------- Pronunciación (sin red, solo tablas): hangul → romanización revisada, kana → Hepburn; kanji y lo demás → null ----------
    private val HG_INICIAL = arrayOf("g", "kk", "n", "d", "tt", "r", "m", "b", "pp", "s", "ss", "", "j", "jj", "ch", "k", "t", "p", "h")
    private val HG_VOCAL = arrayOf("a", "ae", "ya", "yae", "eo", "e", "yeo", "ye", "o", "wa", "wae", "oe", "yo", "u", "wo", "we", "wi", "yu", "eu", "ui", "i")
    private val HG_FINAL = arrayOf("", "k", "k", "k", "n", "n", "n", "t", "l", "k", "m", "l", "l", "l", "p", "l", "m", "p", "p", "t", "t", "ng", "t", "t", "k", "t", "p", "t")
    // Al enlazar con una sílaba que empieza por vocal (ㅇ): lo que se queda y lo que pasa como inicial de la siguiente
    private val HG_ENLACE = arrayOf(
        "" to "", "" to "g", "" to "kk", "k" to "s", "" to "n", "n" to "j", "n" to "", "" to "d", "" to "r", "l" to "g", "l" to "m", "l" to "b", "l" to "s",
        "l" to "t", "l" to "p", "l" to "", "" to "m", "" to "b", "p" to "s", "" to "s", "" to "ss", "ng" to "", "" to "j", "" to "ch", "" to "k", "" to "t", "" to "p", "" to ""
    )

    internal fun romanizarHangul(l: String): String {
        val sb = StringBuilder()
        var finalPrevio = ""
        var movida: String? = null   // inicial que la sílaba anterior pasó a esta por el enlace
        for ((i, c) in l.withIndex()) {
            if (c !in '가'..'힣') { sb.append(c); finalPrevio = ""; movida = null; continue }
            val n = c - '가'
            val ini = n / 588; val voc = (n % 588) / 28; val fin = n % 28
            val sig = l.getOrNull(i + 1)
            val enlaza = fin != 0 && fin != 21 && sig != null && sig in '가'..'힣' && ((sig - '가') / 588) == 11
            val inicial = movida ?: if (ini == 5 && finalPrevio == "l") "l" else HG_INICIAL[ini]
            movida = null
            sb.append(inicial).append(HG_VOCAL[voc])
            if (enlaza) { sb.append(HG_ENLACE[fin].first); movida = HG_ENLACE[fin].second; finalPrevio = HG_ENLACE[fin].first }
            else { sb.append(HG_FINAL[fin]); finalPrevio = HG_FINAL[fin] }
        }
        return sb.toString()
    }

    private val KANA = mapOf(
        "あ" to "a", "い" to "i", "う" to "u", "え" to "e", "お" to "o", "か" to "ka", "き" to "ki", "く" to "ku", "け" to "ke", "こ" to "ko",
        "さ" to "sa", "し" to "shi", "す" to "su", "せ" to "se", "そ" to "so", "た" to "ta", "ち" to "chi", "つ" to "tsu", "て" to "te", "と" to "to",
        "な" to "na", "に" to "ni", "ぬ" to "nu", "ね" to "ne", "の" to "no", "は" to "ha", "ひ" to "hi", "ふ" to "fu", "へ" to "he", "ほ" to "ho",
        "ま" to "ma", "み" to "mi", "む" to "mu", "め" to "me", "も" to "mo", "や" to "ya", "ゆ" to "yu", "よ" to "yo",
        "ら" to "ra", "り" to "ri", "る" to "ru", "れ" to "re", "ろ" to "ro", "わ" to "wa", "を" to "o", "ん" to "n",
        "が" to "ga", "ぎ" to "gi", "ぐ" to "gu", "げ" to "ge", "ご" to "go", "ざ" to "za", "じ" to "ji", "ず" to "zu", "ぜ" to "ze", "ぞ" to "zo",
        "だ" to "da", "ぢ" to "ji", "づ" to "zu", "で" to "de", "ど" to "do", "ば" to "ba", "び" to "bi", "ぶ" to "bu", "べ" to "be", "ぼ" to "bo",
        "ぱ" to "pa", "ぴ" to "pi", "ぷ" to "pu", "ぺ" to "pe", "ぽ" to "po", "ゔ" to "vu",
        "ぁ" to "a", "ぃ" to "i", "ぅ" to "u", "ぇ" to "e", "ぉ" to "o"
    )
    private val KANA_PEQ = mapOf("ゃ" to "ya", "ゅ" to "yu", "ょ" to "yo")

    // Katakana → hiragana (mismo orden en Unicode, 0x60 de distancia); la «ー» alarga la vocal anterior
    private fun aHiragana(c: Char): Char = if (c in '\u30A1'..'\u30F6') (c - 0x60) else c

    internal fun romanizarKana(l: String): String {
        val sb = StringBuilder()
        var i = 0
        var geminar = false
        fun poner(r: String) {
            var t = r
            if (geminar) { t = if (t.startsWith("ch")) "t$t" else t.take(1) + t; geminar = false }
            sb.append(t)
        }
        var anteriorKana: Boolean? = null   // para separar con un espacio lo que se lee (kana) de lo que se deja tal cual (kanji, letras)
        while (i < l.length) {
            val c = aHiragana(l[i])
            val sig = l.getOrNull(i + 1)?.let { aHiragana(it) }
            val esKana = c in 'ぁ'..'ゖ' || c == 'ー' || c == 'ゝ' || c == 'ゞ'
            if (!c.isWhitespace()) {
                if (anteriorKana != null && anteriorKana != esKana && sb.isNotEmpty() && !sb.last().isWhitespace() && !(c in ".,!?;:)(「」、。")) sb.append(' ')
                anteriorKana = esKana
            } else anteriorKana = null
            when {
                c == 'っ' -> { geminar = true; i++ }
                c == 'ー' -> {
                    val v = sb.lastOrNull { it in "aiueo" }
                    val mac = when (v) { 'a' -> 'ā'; 'i' -> 'ī'; 'u' -> 'ū'; 'e' -> 'ē'; 'o' -> 'ō'; else -> null }
                    if (mac != null && sb.isNotEmpty() && sb.last() == v) sb.setLength(sb.length - 1).also { sb.append(mac) }
                    i++
                }
                sig != null && KANA_PEQ.containsKey(sig.toString()) && KANA[c.toString()]?.let { it.length >= 2 && it.last() == 'i' } == true -> {
                    val base = KANA[c.toString()]!!.dropLast(1)
                    val yo = KANA_PEQ[sig.toString()]!!
                    // しゃ → sha, ちゃ → cha, じゃ → ja; los demás: kya, nya…
                    val r = when (base) { "sh" -> "sh" + yo.drop(1); "ch" -> "ch" + yo.drop(1); "j" -> "j" + yo.drop(1); else -> base + yo }
                    poner(r); i += 2
                }
                KANA.containsKey(c.toString()) -> { poner(KANA[c.toString()]!!); i++ }
                c in '\u3041'..'\u3096' || c == 'ゝ' || c == 'ゞ' -> { i++ }
                else -> { sb.append(l[i]); i++ }
            }
        }
        return sb.toString()
    }

    // ---- Japonés con kanji: el diccionario (sin red) da la lectura de cada palabra; se carga una sola vez y solo cuando hace falta ----
    private val tokenizador by lazy {
        // E-034: la carga del diccionario se mide; si en un aparato real pasa de 15 s llega al reportero (sin letra ni datos personales)
        val t0 = System.nanoTime()
        com.atilika.kuromoji.ipadic.Tokenizer().also {
            cargaDiccionarioMs = (System.nanoTime() - t0) / 1_000_000
            if (cargaDiccionarioMs > 15_000) try { RegistroLocal.registrar("letras", RuntimeException("Diccionario japonés lento: carga de $cargaDiccionarioMs ms"), "Letras") } catch (_: Throwable) {}
        }
    }
    @Volatile var cargaDiccionarioMs = -1L
        private set

    /** Palabras que el diccionario parte mal (lee el número y el contador por separado: «ichi nin»). */
    private val LECTURAS_JUNTAS = mapOf("一人" to "ヒトリ", "二人" to "フタリ")

    private fun esKanji(c: Char) = c in '一'..'鿿' || c in '㐀'..'䶿'
    private fun esKana(c: Char) = c in 'ぁ'..'ゖ' || c in 'ァ'..'ヺ'

    /** Lectura completa de una línea japonesa (kanji incluido), por palabras separadas con espacio; null si no se pudo. Pesada la primera vez: llamar fuera del hilo de pantalla. */
    private fun leerJaponesCompleto(linea: String): String? = try {
        val sb = StringBuilder()
        var anteriorJa = false
        val tokens = tokenizador.tokenize(linea)
        var sokuon = ""   // «っ» al final de una palabra (降っ|て): dobla la consonante de la siguiente; suelta se perdía («fu te»)
        var i = 0
        while (i < tokens.size) {
            val t = tokens[i]
            var surf = t.surface
            var lectura = listOf(t.pronunciation, t.reading).firstOrNull { !it.isNullOrBlank() && it != "*" }
            val junta = tokens.getOrNull(i + 1)?.let { LECTURAS_JUNTAS[surf + it.surface] }
            if (junta != null) { surf += tokens[i + 1].surface; lectura = junta; i++ }
            i++
            if (surf.isBlank()) { if (sb.isNotEmpty() && !sb.last().isWhitespace()) sb.append(' '); anteriorJa = false; sokuon = ""; continue }
            val esJa = surf.any { esKanji(it) || esKana(it) }
            if (lectura != null && esJa) {
                lectura = sokuon + lectura; sokuon = ""
                if (lectura.length > 1 && (lectura.last() == 'ッ' || lectura.last() == 'っ') && tokens.getOrNull(i)?.surface?.any { esKana(it) || esKanji(it) } == true) {
                    sokuon = lectura.last().toString(); lectura = lectura.dropLast(1)
                }
            } else sokuon = ""
            val romaji = if (lectura != null && esJa) romanizarKana(lectura) else surf
            val palabra = surf[0].isLetterOrDigit()
            // Lo que va pegado al verbo (auxiliares y «te/de»: aishiteru, ikou, sakende) no se separa
            val pegado = junta == null && (t.partOfSpeechLevel1 == "助動詞" || (t.partOfSpeechLevel1 == "助詞" && t.partOfSpeechLevel2 == "接続助詞") ||
                (t.partOfSpeechLevel1 == "動詞" && t.partOfSpeechLevel2 == "非自立" && surf[0] in "てでと"))   // てる / とく contraídos
            val espacio = !pegado && sb.isNotEmpty() && !sb.last().isWhitespace() && sb.last() != '(' && ((esJa && (anteriorJa || sb.last().isLetterOrDigit())) || (!esJa && palabra && anteriorJa))
            if (espacio) sb.append(' ')
            sb.append(romaji)
            anteriorJa = esJa
        }
        sb.toString().trim().takeIf { it.isNotBlank() && it != linea.trim() }
    } catch (t: Throwable) { android.util.Log.e("LetrasJa", "No se pudo leer el japonés", t); null }

    /**
     * Pronunciación de toda una letra. Si es una canción japonesa (mucho kana), cada línea con kanji o kana se lee con el diccionario;
     * si no, cada línea sale de las tablas simples ([romanizar]). Una letra en chino (solo hanzi) no se toca. Llamar fuera del hilo de pantalla.
     */
    fun pronunciacionDeLetra(lineas: List<String>): List<String?> {
        val conTexto = lineas.filter { it.isNotBlank() }
        val japonesa = conTexto.isNotEmpty() && conTexto.count { l -> l.any { esKana(it) } } * 100 >= conTexto.size * 30
        val cantonesa = Pronunciacion.esCantonesa(lineas)
        return lineas.map { l ->
            when {
                japonesa && l.any { esKanji(it) || esKana(it) } && l.none { it in '가'..'힣' } -> leerJaponesCompleto(l) ?: romanizar(l)
                Pronunciacion.tieneEscrituraNueva(l) -> Pronunciacion.linea(l, cantonesa)   // han (no japonés), devanagari, árabe, tai, cirílico, griego, etc.
                else -> romanizar(l)
            }
        }
    }

    /** Pronunciación de una línea: hangul → romanización revisada; kana → Hepburn (el kanji que la acompañe se deja tal cual); sin nada que convertir → null. */
    fun romanizar(linea: String): String? {
        val hangul = linea.any { it in '\uAC00'..'\uD7A3' }
        val kana = linea.any { it in '\u3041'..'\u3096' || it in '\u30A1'..'\u30FA' }
        val kanji = linea.any { it in '\u4E00'..'\u9FFF' || it in '\u3400'..'\u4DBF' }
        val r = when {
            hangul && !kana -> romanizarHangul(linea)
            kana && !hangul -> romanizarKana(linea)   // con kanji, solo se lee lo que está en kana: sin diccionario el kanji se deja tal cual
            else -> return null
        }.trim()
        return r.takeIf { it.isNotBlank() && it != linea.trim() }
    }
}
