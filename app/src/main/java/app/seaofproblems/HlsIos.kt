package app.seaofproblems

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Variantes HLS que la plataforma entrega al cliente de iPhone para los formatos NORMALES (más bitrate que el DASH hermano).
 * Una sola pedida por video; si falla o no trae lista, todo queda en silencio y el menú sigue como antes.
 * No se persigue ningún formato premium ni se prueban otros clientes.
 */
object HlsIos {
    class Variante(val ancho: Int, val alto: Int, val fps: Int, val bandwidth: Int, val codecs: String, val lineaInf: String, val uri: String)
    class Lista(val cabecera: List<String>, val variantes: List<Variante>) {
        /** Lista maestra con solo esta variante (y las líneas de audio/subtítulos de la cabecera): se reproduce directamente. */
        fun maestraSolo(v: Variante): String = (cabecera + v.lineaInf + v.uri).joinToString("\n") + "\n"

        /** Lista maestra para arrancar sola (adaptable): variantes AVC (y VP9 solo por encima de la mayor AVC), con tope de altura opcional. */
        fun maestraAuto(maxAlto: Int?): String? {
            val avc = variantes.filter { it.codecs.startsWith("avc1") }
            val maxAvc = avc.maxOfOrNull { it.alto } ?: 0
            var sel = avc + variantes.filter { it.codecs.startsWith("vp09") && it.alto > maxAvc }
            if (maxAlto != null) sel = sel.filter { it.alto <= maxAlto }
            if (sel.isEmpty()) return null
            return (cabecera + sel.flatMap { listOf(it.lineaInf, it.uri) }).joinToString("\n") + "\n"
        }
    }

    private val http = OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS).build()
    internal const val VERSION = "20.10.4"
    internal const val UA = "com.google.ios.youtube/$VERSION (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)"

    // Cache de sesion: la lista de cada video se pide una sola vez (tambien se recuerda cuando no llego nada)
    private val sinLista = Lista(emptyList(), emptyList())
    private val cache = java.util.concurrent.ConcurrentHashMap<String, Lista>()
    private val cuando = java.util.concurrent.ConcurrentHashMap<String, Long>()

    // E-038: las direcciones de la lista valen unas 6 h desde que se piden, y la TV pasa días con la app abierta. Una lista
    // guardada más de 2 h se pide de nuevo: así un video, incluso de 4 h, no se queda sin dirección a mitad.
    private const val EDAD_MAXIMA_MS = 2 * 60 * 60 * 1000L

    private fun vigente(videoId: String): Lista? {
        val l = cache[videoId] ?: return null
        if (System.currentTimeMillis() - (cuando[videoId] ?: 0L) > EDAD_MAXIMA_MS) { cache.remove(videoId); cuando.remove(videoId); return null }
        return l
    }

    /** Lo ya sabido de este video en esta sesion: la lista, o null si no llego, si aun no se ha pedido o si ya es vieja. */
    fun soloCache(videoId: String): Lista? = vigente(videoId)?.takeIf { it !== sinLista }

    fun conCache(videoId: String): Lista? {
        vigente(videoId)?.let { return it.takeIf { l -> l !== sinLista } }
        val l = obtener(videoId)
        if (cache.size > 300) { cache.clear(); cuando.clear() }
        cache[videoId] = l ?: sinLista
        cuando[videoId] = System.currentTimeMillis()
        return l
    }

    /** E-038: la fuente rechazó la lista guardada de este video; la próxima vez se pide de nuevo. */
    fun olvidar(videoId: String) { cache.remove(videoId); cuando.remove(videoId) }

    fun obtener(videoId: String): Lista? = try {
        val pot = try { PoTokenPropio.getWebClientPoToken(videoId) } catch (_: Throwable) { null }
        val cliente = JSONObject().put("clientName", "IOS").put("clientVersion", VERSION).put("deviceMake", "Apple")
            .put("deviceModel", "iPhone16,2").put("osName", "iPhone").put("osVersion", "18.3.2.22D82").put("hl", "es").put("gl", "CO")
        if (pot != null && pot.visitorData.isNotBlank()) cliente.put("visitorData", pot.visitorData)
        val cuerpo = JSONObject().put("videoId", videoId).put("context", JSONObject().put("client", cliente))
            .put("contentCheckOk", true).put("racyCheckOk", true)
        if (pot != null && pot.playerRequestPoToken.isNotBlank()) {
            cuerpo.put("serviceIntegrityDimensions", JSONObject().put("poToken", pot.playerRequestPoToken))
        }
        val req = Request.Builder().url("https://www.youtube.com/youtubei/v1/player?prettyPrint=false").header("User-Agent", UA)
            .header("X-YouTube-Client-Name", "5").header("X-YouTube-Client-Version", VERSION)
            .post(cuerpo.toString().toRequestBody("application/json".toMediaType())).build()
        val respuesta = http.newCall(req).execute().use { r -> if (!r.isSuccessful) null else JSONObject(r.body?.string() ?: return@use null) }
        val hls = respuesta?.optJSONObject("streamingData")?.optString("hlsManifestUrl")?.takeIf { it.startsWith("http") }
            ?.let { PoTokenPropio.agregarPotSiFalta(it, pot?.streamingDataPoToken) }
        if (hls == null) null else {
            val texto = http.newCall(Request.Builder().url(hls).header("User-Agent", UA).build()).execute().use { r -> if (!r.isSuccessful) null else r.body?.string() }
            if (texto == null) null else interpretar(texto)
        }
    } catch (_: Throwable) { null }

    internal fun interpretar(texto: String): Lista? {
        val lineas = texto.lines().map { it.trim() }.filter { it.isNotEmpty() }
        if (lineas.firstOrNull() != "#EXTM3U") return null
        val cabecera = ArrayList<String>()
        val variantes = ArrayList<Variante>()
        var i = 0
        while (i < lineas.size) {
            val l = lineas[i]
            if (l.startsWith("#EXT-X-STREAM-INF:") && i + 1 < lineas.size && !lineas[i + 1].startsWith("#")) {
                val bw = Regex("(?:^|[:,])BANDWIDTH=(\\d+)").find(l)?.groupValues?.get(1)?.toIntOrNull() ?: 0
                val res = Regex("RESOLUTION=(\\d+)x(\\d+)").find(l)
                val fps = Regex("FRAME-RATE=(\\d+)").find(l)?.groupValues?.get(1)?.toIntOrNull() ?: 0
                val cod = Regex("CODECS=\"([^\"]*)\"").find(l)?.groupValues?.get(1) ?: ""
                val alto = res?.groupValues?.get(2)?.toIntOrNull() ?: 0
                if (bw > 0 && alto > 0) variantes.add(Variante(res!!.groupValues[1].toInt(), alto, fps, bw, cod, l, lineas[i + 1]))
                i += 2
                continue
            }
            if (l.startsWith("#") && !l.startsWith("#EXT-X-STREAM-INF") && !l.startsWith("#EXT-X-I-FRAME-STREAM-INF")) cabecera.add(l)
            i++
        }
        return if (variantes.isEmpty()) null else Lista(cabecera, variantes)
    }

    /** Una fila por altura (la de más bitrate), de mayor a menor; solo códecs que Media3 abre bien (AVC y VP9). */
    fun filas(l: Lista): List<Variante> = l.variantes.filter { it.codecs.startsWith("avc1") || it.codecs.startsWith("vp09") }
        .groupBy { it.alto }.map { (_, g) -> g.maxByOrNull { it.bandwidth }!! }.sortedByDescending { it.alto }

    fun etiqueta(v: Variante): String =
        "${v.alto}p · HLS · " + String.format(java.util.Locale.US, "%.1f", v.bandwidth / 1_000_000.0).replace('.', ',') + " Mbps"
}
