package app.seaofproblems

import android.net.Uri
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URI
import java.net.URL

/**
 * Pieza 13 (SOP 2.2) + Resolvedor de enlaces (2026-12-25):
 * - Quita parámetros de rastreo conservando lo que identifica el contenido.
 * - Extrae URLs pegadas en la barra de búsqueda o compartidas, limpiando puntuación final.
 * - Resuelve redirecciones HTTP de enlaces cortos (con límite de saltos y protección SSRF).
 */
object Enlaces {
    private val RASTREO = setOf(
        "si", "feature", "pp", "fbclid", "gclid", "igshid", "ref", "ref_src",
        "cbrd", "mc_cid", "mc_eid", "spm", "sc_channel", "sc_campaign", "source", "sharetype"
    )
    private val HOSTS_CORTOS = setOf(
        "bit.ly", "tinyurl.com", "t.co", "ow.ly", "is.gd", "buff.ly", "rebrand.ly",
        "shorturl.at", "cutt.ly", "goo.gl", "lnkd.in", "dlvr.it", "rb.gy", "tiny.cc",
        "s.id", "vm.tiktok.com", "vt.tiktok.com", "on.soundcloud.com", "snd.click"
    )
    private val EXT_MEDIA_DIRECTA = setOf("mp4", "mkv", "webm", "mov", "m4v", "mp3", "flac", "m4a", "ogg", "opus", "wav", "m3u8")

    private fun esRastreo(k: String): Boolean {
        val m = k.lowercase()
        return m in RASTREO || m.startsWith("utm_")
    }

    /** Devuelve el mismo enlace sin parámetros de seguimiento. Si no se puede interpretar, lo deja como estaba. */
    fun limpio(url: String): String = try {
        val u = Uri.parse(url)
        val q = u.queryParameterNames
        if (q.none { esRastreo(it) }) url
        else {
            val b = u.buildUpon().clearQuery()
            for (k in q) if (!esRastreo(k)) for (v in u.getQueryParameters(k)) b.appendQueryParameter(k, v)
            b.build().toString()
        }
    } catch (_: Throwable) {
        limpiarSinAndroid(url)
    }

    /** Variante pura (usable también en pruebas JVM donde `android.net.Uri` es stub). */
    fun limpiarSinAndroid(url: String): String = try {
        val u = URI(url)
        val q = u.rawQuery ?: return url
        val partes = q.split('&').filter { p ->
            val clave = p.substringBefore('=').lowercase()
            clave.isNotEmpty() && !esRastreo(clave)
        }
        if (partes.size == q.split('&').size) url
        else {
            val nuevaQuery = if (partes.isEmpty()) null else partes.joinToString("&")
            URI(u.scheme, u.rawAuthority, u.rawPath, nuevaQuery, u.rawFragment).toString()
        }
    } catch (_: Exception) { url }

    /** Extrae la primera URL http(s) de un texto y recorta puntuación pegada al final. */
    fun extraerUrl(texto: String?): String? {
        if (texto.isNullOrBlank()) return null
        val m = Regex("""https?://\S+""", RegexOption.IGNORE_CASE).find(texto) ?: return null
        val cruda = m.value.trimEnd('.', ',', ';', ':', '!', '?', ')', ']', '}', '"', '\'', '>', '»', '”', '’')
        return cruda.takeIf { it.startsWith("http://", true) || it.startsWith("https://", true) }
    }

    /** Detecta si una URL apunta a un host acortador conocido que conviene resolver en red. */
    fun esEnlaceCorto(url: String): Boolean = try {
        val h = URI(url).host?.lowercase()?.removePrefix("www.").orEmpty()
        h in HOSTS_CORTOS
    } catch (_: Exception) { false }

    /** Detecta si la URL apunta directamente a un archivo de audio o video reproducible. */
    fun esMediaDirecta(url: String): Boolean = try {
        val p = URI(url).rawPath.orEmpty().lowercase()
        val ext = p.substringAfterLast('.', "")
        ext in EXT_MEDIA_DIRECTA
    } catch (_: Exception) { false }

    /** Detecta enlaces reproducibles de plataformas soportadas, medios directos o acortadores. */
    fun esUrlParaSop(url: String): Boolean {
        val h = try { URI(url).host?.lowercase().orEmpty() } catch (_: Exception) { return false }
        if (h.isBlank()) return false
        return h.contains("youtube.com") || h.contains("youtu.be") ||
            h.contains("soundcloud.com") || h.contains("spotify.com") ||
            h in HOSTS_CORTOS || h.removePrefix("www.") in HOSTS_CORTOS ||
            esMediaDirecta(url)
    }

    /** Clasificación básica sin red para decidir cómo abrir un enlace en SOP. */
    fun esAudioDirecto(url: String): Boolean {
        val p = try { URI(url).rawPath.orEmpty().lowercase() } catch (_: Exception) { return false }
        return p.substringAfterLast('.', "") in setOf("mp3", "flac", "m4a", "ogg", "opus", "wav")
    }

    /** Bloquea hosts locales/privados para no usar el resolvedor hacia la LAN ni loopback (SSRF). */
    internal fun hostSeguro(host: String?): Boolean {
        if (host.isNullOrBlank()) return false
        val low = host.lowercase()
        if (low == "localhost" || low.endsWith(".local")) return false
        return try {
            val addrs = InetAddress.getAllByName(host)
            addrs.isNotEmpty() && addrs.none {
                it.isLoopbackAddress || it.isAnyLocalAddress || it.isSiteLocalAddress || it.isLinkLocalAddress
            }
        } catch (_: Exception) { false }
    }

    /**
     * Sigue redirecciones HTTP hasta [maxSaltos] veces (plazo corto de 4 s por salto).
     * Devuelve la URL final limpia sin rastreadores, o la original si no se pudo resolver.
     * Llamar siempre fuera del hilo principal.
     */
    fun resolverRedireccion(urlOriginal: String, maxSaltos: Int = 5): String {
        var actual = limpiarSinAndroid(urlOriginal)
        var saltos = 0
        while (saltos < maxSaltos) {
            val uri = try { URI(actual) } catch (_: Exception) { return actual }
            val esquema = uri.scheme?.lowercase().orEmpty()
            if (esquema != "http" && esquema != "https") return urlOriginal
            if (!hostSeguro(uri.host)) return urlOriginal
            val conn = try {
                (URL(actual).openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = false
                    requestMethod = "HEAD"
                    connectTimeout = 4000
                    readTimeout = 4000
                    setRequestProperty("User-Agent", "Mozilla/5.0")
                }
            } catch (_: Exception) { return actual }
            try {
                val code = conn.responseCode
                if (code == 405 || code == 403 || code == 400) {
                    // Algunos servidores acortadores rechazan HEAD: probar GET sin leer el cuerpo
                    conn.disconnect()
                    val g = (URL(actual).openConnection() as HttpURLConnection).apply {
                        instanceFollowRedirects = false
                        requestMethod = "GET"
                        connectTimeout = 4000
                        readTimeout = 4000
                        setRequestProperty("User-Agent", "Mozilla/5.0")
                    }
                    try {
                        val gc = g.responseCode
                        val loc = g.getHeaderField("Location")
                        if (gc in 300..399 && !loc.isNullOrBlank()) {
                            actual = limpiarSinAndroid(URI(actual).resolve(loc).toString())
                            saltos++
                            continue
                        }
                        return actual
                    } finally { g.disconnect() }
                }
                val loc = conn.getHeaderField("Location")
                if (code in 300..399 && !loc.isNullOrBlank()) {
                    actual = limpiarSinAndroid(URI(actual).resolve(loc).toString())
                    saltos++
                    continue
                }
                return actual
            } catch (_: Exception) {
                return actual
            } finally {
                try { conn.disconnect() } catch (_: Exception) {}
            }
        }
        return actual
    }
}
