package app.seaofproblems

import android.content.Context
import android.net.Uri
import android.util.Log
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Laboratorio experimental de rutas de clientes InnerTube para medir el corte HTTP 403 en dispositivo real.
 *
 * Adaptado a partir de las definiciones públicas de clientes, construcción de peticiones y rotación de
 * `visitorData` de Morphe (fork de ReVanced), bajo GPL-3.0. Ver `avisos/Morphe-NOTICE.txt` (GPLv3 §7).
 * SOP Open no usa esa marca como propia ni incluye MicroG ni cookies ajenas.
 *
 * Interruptor apagado por defecto (`OFF`). No promete eliminar el HTTP 403.
 */
object LabRutasClientes {

    private const val TAG = "SopLabRuta"
    private const val PREFS = "sop_lab_clientes"
    private const val KEY_MODO = "modo_ruta"
    private const val KEY_VISITORS = "visitors_por_cliente"
    internal const val VISITOR_TTL_MS = 30L * 24 * 60 * 60 * 1000L
    private const val CORTE_MINUTO_MS = 45_000L
    private const val PLAYER_URL = "https://youtubei.googleapis.com/youtubei/v1/player?prettyPrint=false"
    private const val VISITOR_URL =
        "https://youtubei.googleapis.com/youtubei/v1/visitor_id?prettyPrint=false&fields=responseContext.visitorData"
    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

    enum class RutaCliente(
        val id: Int,
        val clientName: String,
        val deviceMake: String,
        val deviceModel: String,
        val osName: String,
        val osVersion: String,
        val androidSdkVersion: String?,
        val clientVersion: String,
        val platform: String?,
        val userAgent: String,
        val requireJS: Boolean,
        val requirePoToken: Boolean,
        val requireSABR: Boolean,
        val etiqueta: String
    ) {
        VISIONOS_1_02(
            id = 101,
            clientName = "VISIONOS",
            deviceMake = "Apple",
            deviceModel = "RealityDevice14,1",
            osName = "visionOS",
            osVersion = "26.6.1",
            androidSdkVersion = null,
            clientVersion = "1.02",
            platform = null,
            userAgent = "com.google.visionosyoutube/1.02 (RealityDevice14,1; U; CPU visionOS 26_6_1 like Mac OS X; en_US) gzip",
            requireJS = false,
            requirePoToken = false,
            requireSABR = false,
            etiqueta = "visionOS 1.02"
        ),
        TV_DASH(
            id = 7,
            clientName = "TVHTML5",
            deviceMake = "Samsung",
            deviceModel = "SmartTV",
            osName = "Tizen",
            osVersion = "2.4.0",
            androidSdkVersion = null,
            clientVersion = "5.20150304",
            platform = "TV",
            userAgent = "Mozilla/5.0 (SMART-TV; Linux; Tizen 2.4.0) AppleWebKit/538.1 (KHTML, like Gecko) Version/2.4.0 TV Safari/538.1",
            requireJS = true,
            requirePoToken = false,
            requireSABR = false,
            etiqueta = "TV_DASH"
        ),
        TV_SABR(
            id = 7,
            clientName = "TVHTML5",
            deviceMake = "Sony",
            deviceModel = "PS4",
            osName = "PlayStation 4",
            osVersion = "",
            androidSdkVersion = null,
            clientVersion = "7.20261007.13.00",
            platform = "GAME_CONSOLE",
            userAgent = "Mozilla/5.0 (PS4; Leanback Shell) Gecko/20100101 Firefox/65.0 LeanbackShell/01.00.01.75 Sony PS4/ (PS4, , no, CH)",
            requireJS = true,
            requirePoToken = false,
            requireSABR = true,
            etiqueta = "TV_SABR"
        ),
        ANDROID_VR_DASH(
            id = 28,
            clientName = "ANDROID_VR",
            deviceMake = "Pico",
            deviceModel = "A8110",
            osName = "Android",
            osVersion = "10",
            androidSdkVersion = "29",
            clientVersion = "1.64.34",
            platform = null,
            userAgent = "com.google.android.apps.youtube.vr.pico/1.64.34 (Linux; U; Android 10; en_US; A8110 Build/5.13.7)",
            requireJS = false,
            requirePoToken = false,
            requireSABR = false,
            etiqueta = "VR_DASH"
        ),
        TV_SIMPLY(
            id = 75,
            clientName = "TVHTML5_SIMPLY",
            deviceMake = "Sony",
            deviceModel = "PS4",
            osName = "PlayStation 4",
            osVersion = "",
            androidSdkVersion = null,
            clientVersion = "1.1",
            platform = "GAME_CONSOLE",
            userAgent = "Mozilla/5.0 (PS4; Leanback Shell) Gecko/20100101 Firefox/65.0 LeanbackShell/01.00.01.75 Sony PS4/ (PS4, , no, CH)",
            requireJS = true,
            requirePoToken = true,
            requireSABR = false,
            etiqueta = "TV_SIMPLY"
        )
    }

    enum class ModoLab(val codigo: String, val etiqueta: String) {
        PRINCIPAL_VISIONOS("visionos_principal", "Principal"),
        OFF("off", "Base"),
        AUTO("auto", "Auto"),
        SOLO_VISIONOS_1_02("visionos_1_02", "Solo respaldo"),
        SOLO_TV_DASH("tv_dash", "TV 1"),
        SOLO_TV_SABR("tv_sabr", "TV 2"),
        SOLO_ANDROID_VR_DASH("android_vr_dash", "Alternativa");

        // El nombre persistido de Principal se conserva para las instalaciones existentes.
        fun usaMovil() = this == PRINCIPAL_VISIONOS || this == AUTO

        companion object {
            fun desde(raw: String?): ModoLab = values().firstOrNull { it.codigo == raw } ?: PRINCIPAL_VISIONOS
        }
    }

    internal data class VisitorGuardado(val visitorId: String, val fetchedMs: Long) {
        fun vigente(ahoraMs: Long): Boolean =
            visitorId.isNotBlank() && (ahoraMs - fetchedMs) in 0L until VISITOR_TTL_MS
    }

    internal data class PistaLab(
        val itag: Int,
        val url: String,
        val mimeBase: String,
        val codecs: String,
        val bitrate: Int,
        val width: Int,
        val height: Int,
        val fps: Int,
        val initStart: Int,
        val initEnd: Int,
        val indexStart: Int,
        val indexEnd: Int,
        val esAudio: Boolean,
        val lang: String?,
        val pista: String = "",
        val nombre: String = "",
        val predeterminada: Boolean = false
    )

    internal data class ResultadoParse(
        val status: String,
        val motivo: String?,
        val duracionSeg: Long,
        val videosAdaptativos: List<PistaLab>,
        val audiosAdaptativos: List<PistaLab>,
        val progresivos: List<PistaLab>,
        val hlsManifestUrl: String?,
        val dashMpdUrl: String?,
        val tieneSabr: Boolean,
        val totalDirectos: Int,
        val totalCifrados: Int,
        val visitorDataRespuesta: String?
    )

    data class ResultadoRuta(
        val ruta: RutaCliente,
        val ok: Boolean,
        val uri: Uri? = null,
        val mimeType: String? = null,
        val motivo: String = "",
        val httpCode: Int = 0,
        val status: String = "",
        val calidadResumen: String = "",
        val hlsReserva: String? = null,
        val alturaElegida: Int? = null,
        val alturas: List<Int> = emptyList()
    )

    /** User-Agent coherente para descargas `googlevideo.com` mientras una ruta de laboratorio está activa. */
    @Volatile
    var uaMediosActual: String? = null

    @Volatile
    var rutaActivaActual: RutaCliente? = null

    @Volatile
    var ultimoResumen: String = "Sin pruebas aún"

    private val visitorsMemoria = ConcurrentHashMap<String, VisitorGuardado>()

    @Volatile
    private var visitorsCargados = false

    private val http: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .callTimeout(20, TimeUnit.SECONDS)
            .build()
    }

    fun modoActivo(ctx: Context): ModoLab {
        val raw = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_MODO, ModoLab.PRINCIPAL_VISIONOS.codigo)
        return ModoLab.desde(raw)
    }

    fun guardarModo(ctx: Context, modo: ModoLab) {
        ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_MODO, modo.codigo).apply()
        if (modo == ModoLab.OFF) limpiarEstadoActivo()
        Log.i(TAG, "modo=${modo.codigo}")
    }

    fun limpiarEstadoActivo() {
        uaMediosActual = null
        rutaActivaActual = null
    }

    fun rutasParaModo(modo: ModoLab, tienePoTokenValido: Boolean = false): List<RutaCliente> = when (modo) {
        ModoLab.OFF -> emptyList()
        ModoLab.PRINCIPAL_VISIONOS, ModoLab.SOLO_VISIONOS_1_02 -> listOf(RutaCliente.VISIONOS_1_02)
        ModoLab.AUTO -> buildList {
            add(RutaCliente.VISIONOS_1_02)
            add(RutaCliente.TV_DASH)
            add(RutaCliente.TV_SABR)
            add(RutaCliente.ANDROID_VR_DASH)
            if (tienePoTokenValido) add(RutaCliente.TV_SIMPLY)
        }
        ModoLab.SOLO_TV_DASH -> listOf(RutaCliente.TV_DASH)
        ModoLab.SOLO_TV_SABR -> listOf(RutaCliente.TV_SABR)
        ModoLab.SOLO_ANDROID_VR_DASH -> listOf(RutaCliente.ANDROID_VR_DASH)
    }

    fun cantidadVisitorsGuardados(ctx: Context): Int {
        asegurarVisitorsCargados(ctx)
        val ahora = System.currentTimeMillis()
        return visitorsMemoria.values.count { it.vigente(ahora) }
    }

    fun rotarTodosVisitors(ctx: Context) {
        asegurarVisitorsCargados(ctx)
        visitorsMemoria.clear()
        guardarVisitors(ctx)
        Log.i(TAG, "visitors_rotados=todos")
    }

    fun alRecibirError403(ctx: Context, ruta: RutaCliente?, posMs: Long, detalle: String?) {
        val r = ruta ?: rutaActivaActual ?: return
        val corteMinuto = posMs >= CORTE_MINUTO_MS
        Log.i(
            TAG,
            "err ruta=${r.name} pos_s=${String.format(java.util.Locale.US, "%.2f", posMs / 1000.0)} " +
                "corte_min=$corteMinuto rotar=true detalle=${detalle?.take(80).orEmpty().replace('\n', ' ')}"
        )
        rotarVisitor(ctx, r)
    }

    private fun rotarVisitor(ctx: Context, ruta: RutaCliente) {
        asegurarVisitorsCargados(ctx)
        visitorsMemoria.remove(ruta.name)
        guardarVisitors(ctx)
    }

    private fun asegurarVisitorsCargados(ctx: Context) {
        if (visitorsCargados) return
        synchronized(this) {
            if (visitorsCargados) return
            val raw = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(KEY_VISITORS, null)
            if (!raw.isNullOrBlank()) {
                runCatching {
                    val json = JSONObject(raw)
                    val ahora = System.currentTimeMillis()
                    val keys = json.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        val o = json.optJSONObject(k) ?: continue
                        val g = VisitorGuardado(o.optString("v", ""), o.optLong("t", 0L))
                        if (g.vigente(ahora)) visitorsMemoria[k] = g
                    }
                }
            }
            visitorsCargados = true
        }
    }

    private fun guardarVisitors(ctx: Context) {
        val json = JSONObject()
        for ((k, v) in visitorsMemoria) {
            json.put(k, JSONObject().put("v", v.visitorId).put("t", v.fetchedMs))
        }
        ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_VISITORS, json.toString()).apply()
    }

    internal fun guardarVisitorEnMemoriaYDisco(
        mapa: MutableMap<String, VisitorGuardado>,
        ruta: RutaCliente,
        visitorId: String,
        ahoraMs: Long
    ) {
        if (visitorId.isNotBlank()) {
            mapa[ruta.name] = VisitorGuardado(visitorId, ahoraMs)
        }
    }

    internal fun leerVisitorVigente(
        mapa: Map<String, VisitorGuardado>,
        ruta: RutaCliente,
        ahoraMs: Long
    ): String? = mapa[ruta.name]?.takeIf { it.vigente(ahoraMs) }?.visitorId

    private fun obtenerVisitorData(ctx: Context, ruta: RutaCliente): Pair<String?, String> {
        asegurarVisitorsCargados(ctx)
        val ahora = System.currentTimeMillis()
        visitorsMemoria[ruta.name]?.takeIf { it.vigente(ahora) }?.let {
            val edadSeg = ((ahora - it.fetchedMs) / 1000L).coerceAtLeast(0L)
            return it.visitorId to "cache_${edadSeg}s"
        }
        val body = construirCuerpoVisitorId(ruta)
        val req = Request.Builder()
            .url(VISITOR_URL)
            .header("Content-Type", "application/json")
            .header("User-Agent", ruta.userAgent)
            .header("X-YouTube-Client-Name", ruta.id.toString())
            .header("X-YouTube-Client-Version", ruta.clientVersion)
            .post(body.toRequestBody(JSON_MEDIA))
            .build()
        return try {
            http.newCall(req).execute().use { r ->
                if (!r.isSuccessful) return null to "visitor_http_${r.code}"
                val json = JSONObject(r.body?.string().orEmpty())
                val vd = json.optJSONObject("responseContext")?.optString("visitorData").orEmpty()
                if (vd.isBlank() || vd == "null") return null to "visitor_vacio"
                visitorsMemoria[ruta.name] = VisitorGuardado(vd, ahora)
                guardarVisitors(ctx)
                vd to "fresco"
            }
        } catch (t: Throwable) {
            null to "visitor_err_${t.javaClass.simpleName}"
        }
    }

    internal fun construirCuerpoVisitorId(ruta: RutaCliente): String {
        val client = JSONObject()
            .put("clientName", ruta.clientName)
            .put("clientVersion", ruta.clientVersion)
            .put("hl", "es")
            .put("gl", "CO")
            .put("utcOffsetMinutes", 0)
        ruta.platform?.takeIf { it.isNotBlank() }?.let { client.put("platform", it) }
        val context = JSONObject()
            .put("client", client)
            .put("request", JSONObject().put("useSsl", true))
            .put("user", JSONObject().put("lockedSafetyMode", false))
        return JSONObject().put("context", context).toString()
    }

    internal fun construirCuerpoPlayer(
        ruta: RutaCliente,
        videoId: String,
        visitorData: String?,
        signatureTimestamp: Int?,
        poToken: String? = null
    ): String {
        val client = JSONObject()
            .put("deviceMake", ruta.deviceMake)
            .put("deviceModel", ruta.deviceModel)
            .put("clientName", ruta.clientName)
            .put("clientVersion", ruta.clientVersion)
            .put("osName", ruta.osName)
            .put("osVersion", ruta.osVersion)
            .put("hl", "es")
            .put("gl", "CO")
        if (!visitorData.isNullOrBlank()) {
            client.put("visitorData", visitorData)
        }
        ruta.androidSdkVersion?.takeIf { it.isNotBlank() }?.let {
            client.put("androidSdkVersion", it)
        }
        ruta.platform?.takeIf { it.isNotBlank() }?.let {
            client.put("platform", it)
        }
        val context = JSONObject().put("client", client)
        val root = JSONObject()
            .put("contentCheckOk", true)
            .put("racyCheckOk", true)
            .put("videoId", videoId)

        if (ruta.requireJS) {
            client.put("configInfo", JSONObject().put("appInstallData", ""))
            context.put("user", JSONObject().put("lockedSafetyMode", false))
            val contentPlayback = JSONObject()
                .put("referer", "https://www.youtube.com/tv#/watch?v=$videoId")
                .put("html5Preference", "HTML5_PREF_WANTS")
            if (signatureTimestamp != null) {
                contentPlayback.put("signatureTimestamp", signatureTimestamp)
            }
            val caps = JSONObject()
                .put("supportsVp9Encoding", true)
                .put("supportXhr", true)
            root.put(
                "playbackContext",
                JSONObject()
                    .put("contentPlaybackContext", contentPlayback)
                    .put("devicePlaybackCapabilities", caps)
            )
        }
        if (ruta.requirePoToken && !poToken.isNullOrBlank()) {
            root.put("serviceIntegrityDimensions", JSONObject().put("poToken", poToken))
        }
        root.put("context", context)
        return root.toString()
    }

    internal fun construirCabecerasPlayer(ruta: RutaCliente): Map<String, String> = mapOf(
        "Content-Type" to "application/json",
        "User-Agent" to ruta.userAgent,
        "X-YouTube-Client-Name" to ruta.id.toString(),
        "X-YouTube-Client-Version" to ruta.clientVersion,
        "Accept-Language" to "es-419,es;q=0.9"
    )

    internal fun parsearRespuestaPlayer(jsonTexto: String): ResultadoParse {
        val root = try {
            JSONObject(jsonTexto)
        } catch (_: Throwable) {
            return ResultadoParse("JSON_INVALIDO", "respuesta_no_json", 0, emptyList(), emptyList(), emptyList(), null, null, false, 0, 0, null)
        }
        val visitorResp = root.optJSONObject("responseContext")?.optString("visitorData")?.takeIf { it.isNotBlank() && it != "null" }
        val playStatus = root.optJSONObject("playabilityStatus")
        val status = playStatus?.optString("status").orEmpty().ifBlank { "SIN_STATUS" }
        val reason = playStatus?.optString("reason").orEmpty().ifBlank { null }
        val dur = root.optJSONObject("videoDetails")?.optString("lengthSeconds")?.toLongOrNull() ?: 0L
        if (status != "OK") {
            return ResultadoParse(
                status = status,
                motivo = reason ?: status,
                duracionSeg = dur,
                videosAdaptativos = emptyList(),
                audiosAdaptativos = emptyList(),
                progresivos = emptyList(),
                hlsManifestUrl = null,
                dashMpdUrl = null,
                tieneSabr = false,
                totalDirectos = 0,
                totalCifrados = 0,
                visitorDataRespuesta = visitorResp
            )
        }
        val sd = root.optJSONObject("streamingData")
        val tieneSabr = !sd?.optString("serverAbrStreamingUrl").isNullOrBlank()
        val hls = sd?.optString("hlsManifestUrl")?.takeIf { it.startsWith("https://") }
        val dashUrl = sd?.optString("dashManifestUrl")?.takeIf { it.startsWith("https://") }
        var totalDirectos = 0
        var totalCifrados = 0
        val videosAdap = mutableListOf<PistaLab>()
        val audiosAdap = mutableListOf<PistaLab>()
        val prog = mutableListOf<PistaLab>()

        fun leerLista(arr: JSONArray?, adaptativa: Boolean) {
            if (arr == null) return
            for (i in 0 until arr.length().coerceAtMost(256)) {
                val f = arr.optJSONObject(i) ?: continue
                val url = f.optString("url", "")
                val cipher = f.optString("signatureCipher", "").ifBlank { f.optString("cipher", "") }
                if (url.startsWith("https://")) totalDirectos++ else if (cipher.isNotBlank()) totalCifrados++
                if (!url.startsWith("https://")) continue
                val mimeFull = f.optString("mimeType", "")
                val mimeBase = mimeFull.substringBefore(';').trim()
                val codecs = Regex("""codecs="([^"]+)"""").find(mimeFull)?.groupValues?.get(1).orEmpty()
                val init = f.optJSONObject("initRange")
                val idx = f.optJSONObject("indexRange")
                val esAudio = mimeBase.startsWith("audio/")
                val pista = PistaLab(
                    itag = f.optInt("itag", 0),
                    url = url,
                    mimeBase = mimeBase,
                    codecs = codecs,
                    bitrate = f.optInt("bitrate", 0),
                    width = f.optInt("width", 0),
                    height = f.optInt("height", 0),
                    fps = f.optInt("fps", 0),
                    initStart = init?.optString("start")?.toIntOrNull() ?: 0,
                    initEnd = init?.optString("end")?.toIntOrNull() ?: 0,
                    indexStart = idx?.optString("start")?.toIntOrNull() ?: 0,
                    indexEnd = idx?.optString("end")?.toIntOrNull() ?: 0,
                    esAudio = esAudio,
                    lang = f.optJSONObject("audioTrack")?.optString("id")?.substringBefore('.')?.takeIf { it.isNotBlank() },
                    pista = f.optJSONObject("audioTrack")?.optString("id").orEmpty(),
                    nombre = f.optJSONObject("audioTrack")?.optString("displayName").orEmpty(),
                    predeterminada = f.optJSONObject("audioTrack")?.optBoolean("audioIsDefault") == true
                )
                if (!adaptativa) {
                    if (mimeBase.startsWith("video/")) prog.add(pista)
                } else {
                    if (esAudio) audiosAdap.add(pista)
                    else if (mimeBase.startsWith("video/")) videosAdap.add(pista)
                }
            }
        }
        leerLista(sd?.optJSONArray("formats"), adaptativa = false)
        leerLista(sd?.optJSONArray("adaptiveFormats"), adaptativa = true)
        return ResultadoParse(
            status = status,
            motivo = null,
            duracionSeg = dur,
            videosAdaptativos = videosAdap,
            audiosAdaptativos = audiosAdap,
            progresivos = prog,
            hlsManifestUrl = hls,
            dashMpdUrl = dashUrl,
            tieneSabr = tieneSabr,
            totalDirectos = totalDirectos,
            totalCifrados = totalCifrados,
            visitorDataRespuesta = visitorResp
        )
    }

    internal fun construirMpdXml(
        duracionSeg: Long,
        videos: List<PistaLab>,
        audios: List<PistaLab>,
        alturaTope: Int?
    ): Pair<String, String>? {
        if (duracionSeg <= 0 || videos.isEmpty() || audios.isEmpty()) return null
        val filtrados = if (alturaTope != null && videos.any { it.height <= alturaTope }) {
            videos.filter { it.height <= alturaTope }
        } else videos
        val maxAlturaDisp = videos.maxOfOrNull { it.height } ?: 0
        val maxAltura = filtrados.maxOfOrNull { it.height } ?: return null
        fun claseCodec(v: PistaLab): Int = when {
            v.codecs.startsWith("avc") -> 0
            v.codecs.startsWith("vp09") || v.codecs.startsWith("vp9") -> 1
            else -> 2
        }
        val claseElegida = filtrados.filter { it.height == maxAltura }.minOf { claseCodec(it) }
        val grupoVideo = filtrados.filter { claseCodec(it) == claseElegida }
        val repsVideo = grupoVideo
            .groupBy { it.height }
            .mapNotNull { (_, lista) -> lista.maxByOrNull { it.bitrate } }
            .sortedByDescending { it.height }
        if (repsVideo.isEmpty()) return null
        fun original(a: PistaLab) = a.nombre.contains("original", true) || a.pista.endsWith(".4")
        fun doblaje(a: PistaLab) = a.nombre.contains("dubbed", true) || a.nombre.contains("doblad", true)
        val pistas = audios.groupBy { it.pista.ifBlank { it.lang ?: it.nombre } }.values.map { grupo ->
            grupo.maxWith(compareBy<PistaLab> { it.mimeBase == "audio/mp4" }.thenBy { it.bitrate })
        }.sortedWith(compareByDescending<PistaLab> { original(it) }.thenBy { doblaje(it) }
            .thenByDescending { it.predeterminada }.thenByDescending { it.lang?.substringBefore('-') == "es" })

        val esc: (String) -> String = {
            it.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;").replace("'", "&apos;")
        }
        val sb = StringBuilder()
        sb.append("""<?xml version="1.0" encoding="UTF-8"?>""")
        sb.append("""<MPD xmlns="urn:mpeg:dash:schema:mpd:2011" type="static" mediaPresentationDuration="PT${duracionSeg}S" minBufferTime="PT2S" profiles="urn:mpeg:dash:profile:isoff-on-demand:2011"><Period>""")
        sb.append("""<AdaptationSet id="0" mimeType="${esc(repsVideo.first().mimeBase)}" startWithSAP="1" subsegmentAlignment="true">""")
        for (v in repsVideo) {
            val codec = v.codecs.ifBlank { "avc1.640028" }
            val bw = if (v.bitrate > 0) v.bitrate else 1_000_000
            sb.append("""<Representation id="v${v.itag}" codecs="${esc(codec)}" bandwidth="$bw" width="${v.width}" height="${v.height}"""")
            if (v.fps > 0) sb.append(""" frameRate="${v.fps}"""")
            sb.append("""><BaseURL>${esc(v.url)}</BaseURL>""")
            if (v.initEnd > 0 && v.indexEnd > 0) {
                sb.append("""<SegmentBase indexRange="${v.indexStart}-${v.indexEnd}"><Initialization range="${v.initStart}-${v.initEnd}"/></SegmentBase>""")
            }
            sb.append("</Representation>")
        }
        sb.append("</AdaptationSet>")
        for ((i, audio) in pistas.withIndex()) {
            val idioma = audio.lang?.let { """ lang="${esc(it)}"""" }.orEmpty()
            val aCodec = audio.codecs.ifBlank { "mp4a.40.2" }
            val aBw = if (audio.bitrate > 0) audio.bitrate else 128_000
            sb.append("""<AdaptationSet id="${i+1}"$idioma mimeType="${esc(audio.mimeBase)}" startWithSAP="1" subsegmentAlignment="true">""")
            if (audio.nombre.isNotBlank()) sb.append("<Label>${esc(audio.nombre)}</Label>")
            val rol = when {
                original(audio) -> "main"
                doblaje(audio) -> "dub"
                else -> null
            }
            if (rol != null) sb.append("""<Role schemeIdUri="urn:mpeg:dash:role:2011" value="$rol"/>""")
            sb.append("""<Representation id="a${audio.itag}_$i" codecs="${esc(aCodec)}" bandwidth="$aBw">""")
            sb.append("""<AudioChannelConfiguration schemeIdUri="urn:mpeg:dash:23003:3:audio_channel_configuration:2011" value="2"/>""")
            sb.append("""<BaseURL>${esc(audio.url)}</BaseURL>""")
            if (audio.initEnd > 0 && audio.indexEnd > 0) {
                sb.append("""<SegmentBase indexRange="${audio.indexStart}-${audio.indexEnd}"><Initialization range="${audio.initStart}-${audio.initEnd}"/></SegmentBase>""")
            }
            sb.append("</Representation></AdaptationSet>")
        }
        sb.append("</Period></MPD>")
        val audio = pistas.first()
        val aCodec = audio.codecs.ifBlank { "mp4a.40.2" }
        val aBw = if (audio.bitrate > 0) audio.bitrate else 128_000
        val topV = repsVideo.first()
        val resumen = "DASH v=${topV.codecs.ifBlank { topV.mimeBase }}@${topV.height}p/${maxAlturaDisp}p a=${aCodec}@${aBw / 1000}kbps"
        return sb.toString() to resumen
    }

    /** Resuelve según el [ModoLab] activo. En modos `SOLO_*` no hace fallback oculto a otro cliente. */
    fun resolverVideo(
        ctx: Context,
        videoId: String,
        alturaTope: Int?,
        duracionRespaldoSeg: Long = 0L
    ): ResultadoRuta {
        val modo = modoActivo(ctx)
        // Solo pedir PoToken si el modo AUTO agota las 4 rutas primarias (evita contaminar o retrasar rutas sin PoToken).
        val rutas = rutasParaModo(modo, tienePoTokenValido = false)
        var ultimo = ResultadoRuta(
            ruta = rutas.firstOrNull() ?: RutaCliente.VISIONOS_1_02,
            ok = false,
            motivo = "modo_off"
        )
        for (ruta in rutas) {
            val res = consultarRuta(ctx, ruta, videoId, alturaTope, duracionRespaldoSeg, null, null)
            ultimo = res
            if (res.ok) {
                rutaActivaActual = ruta
                uaMediosActual = ruta.userAgent
                ultimoResumen = "${ruta.etiqueta} · ${res.calidadResumen} (HTTP ${res.httpCode})"
                return res
            }
        }
        if (modo == ModoLab.AUTO) {
            val poToken = try {
                PoTokenPropio.getWebClientPoToken(videoId)?.takeIf {
                    it.playerRequestPoToken.isNotBlank() && it.visitorData.isNotBlank()
                }
            } catch (_: Throwable) {
                null
            }
            if (poToken != null) {
                val resSimply = consultarRuta(
                    ctx, RutaCliente.TV_SIMPLY, videoId, alturaTope, duracionRespaldoSeg,
                    poToken.playerRequestPoToken, poToken.visitorData
                )
                ultimo = resSimply
                if (resSimply.ok) {
                    rutaActivaActual = RutaCliente.TV_SIMPLY
                    uaMediosActual = RutaCliente.TV_SIMPLY.userAgent
                    ultimoResumen = "${RutaCliente.TV_SIMPLY.etiqueta} · ${resSimply.calidadResumen} (HTTP ${resSimply.httpCode})"
                    return resSimply
                }
            } else {
                Log.i(TAG, "skip ruta=TV_SIMPLY vid=$videoId motivo=sin_potoken")
            }
        }
        limpiarEstadoActivo()
        ultimoResumen = "${ultimo.ruta.etiqueta} · FALLÓ: ${ultimo.motivo} (HTTP ${ultimo.httpCode})"
        return ultimo
    }

    /** Prepara la opción TV sin cambiar el cliente de la sesión que sigue sonando. */
    internal fun prepararTv(ctx: Context, id: String, tope: Int?, segundos: Long): ResultadoRuta =
        consultarRuta(ctx, RutaCliente.VISIONOS_1_02, id, tope, segundos, null, null, paraTv = true)

    internal fun respaldoMovil(ctx: Context, id: String, tope: Int?, segundos: Long) =
        consultarRuta(ctx, RutaCliente.VISIONOS_1_02, id, tope, segundos, null, null)

    private fun consultarRuta(
        ctx: Context,
        ruta: RutaCliente,
        videoId: String,
        alturaTope: Int?,
        duracionRespaldoSeg: Long,
        poToken: String?,
        visitorToken: String?,
        paraTv: Boolean = false
    ): ResultadoRuta {
        val (visitor, visitorEstado) = if (ruta.requirePoToken && !visitorToken.isNullOrBlank()) {
            visitorToken to "potoken_pair"
        } else {
            obtenerVisitorData(ctx, ruta)
        }
        val sts = if (ruta.requireJS) runCatching { PoTokenPropio.obtenerSignatureTimestamp() }.getOrNull() else null
        val payload = construirCuerpoPlayer(ruta, videoId, visitor, sts, poToken)
        val reqBuilder = Request.Builder().url(PLAYER_URL)
        for ((k, v) in construirCabecerasPlayer(ruta)) {
            reqBuilder.header(k, v)
        }
        val req = reqBuilder.post(payload.toRequestBody(JSON_MEDIA)).build()
        return try {
            http.newCall(req).execute().use { resp ->
                val code = resp.code
                val texto = resp.body?.string().orEmpty()
                if (code == 403 || code == 429) {
                    rotarVisitor(ctx, ruta)
                }
                if (!resp.isSuccessful) {
                    Log.i(TAG, "req ruta=${ruta.name} vid=$videoId http=$code status=HTTP_ERROR visitor=$visitorEstado sts=${sts != null}")
                    return ResultadoRuta(ruta, ok = false, motivo = "HTTP $code", httpCode = code, status = "HTTP_$code")
                }
                val p = parsearRespuestaPlayer(texto)
                if (p.status == "OK" && org.json.JSONObject(texto).optJSONObject("videoDetails")
                        ?.optString("videoId")?.takeIf { it.isNotBlank() }?.let { it != videoId } == true)
                    return ResultadoRuta(ruta, false, motivo = "Video distinto")
                if (!p.visitorDataRespuesta.isNullOrBlank() && !ruta.requirePoToken) {
                    asegurarVisitorsCargados(ctx)
                    visitorsMemoria[ruta.name] = VisitorGuardado(p.visitorDataRespuesta, System.currentTimeMillis())
                    guardarVisitors(ctx)
                }
                if (p.status != "OK") {
                    if (p.status == "LOGIN_REQUIRED") rotarVisitor(ctx, ruta)
                    Log.i(TAG, "req ruta=${ruta.name} vid=$videoId http=$code status=${p.status} motivo=${p.motivo} visitor=$visitorEstado sts=${sts != null}")
                    return ResultadoRuta(ruta, ok = false, motivo = p.motivo ?: p.status, httpCode = code, status = p.status)
                }
                val dur = if (p.duracionSeg > 0) p.duracionSeg else duracionRespaldoSeg
                val videosRes = if (ruta.requireJS) p.videosAdaptativos.map { it.copy(url = runCatching { ResolvedorN.transformarUrl(it.url) }.getOrDefault(it.url)) } else p.videosAdaptativos
                val audiosRes = if (ruta.requireJS) p.audiosAdaptativos.map { it.copy(url = runCatching { ResolvedorN.transformarUrl(it.url) }.getOrDefault(it.url)) } else p.audiosAdaptativos

                val compatibles = if (!paraTv && ruta == RutaCliente.VISIONOS_1_02) videosRes.filter { v ->
                    v.height in 1..2160 && TvTecho.admite(ctx, v.codecs, v.width, v.height, v.fps)
                } else videosRes
                val admisibles = if (!paraTv) compatibles.filter { alturaTope == null || it.height in 1..alturaTope } else videosRes.filter { v ->
                    PoliticaRutaTv.alturaAdmitida(v.height, alturaTope) &&
                        TvTecho.admite(ctx, v.codecs, v.width, v.height, v.fps)
                }
                if (BuildConfig.DEBUG) Log.i("SopVideo", "respaldo pistas=" + videosRes.map { it.itag to it.height })
                val mpd = construirMpdXml(dur, admisibles, audiosRes, alturaTope)
                if (mpd != null) {
                    val b64 = android.util.Base64.encodeToString(mpd.first.toByteArray(Charsets.UTF_8), android.util.Base64.NO_WRAP)
                    val uri = Uri.parse("data:application/dash+xml;base64,$b64")
                    Log.i(TAG, "req ruta=${ruta.name} vid=$videoId http=$code status=OK dur=$dur directos=${p.totalDirectos} cifrados=${p.totalCifrados} sabr=${p.tieneSabr} hls=${p.hlsManifestUrl != null} chosen=${mpd.second} visitor=$visitorEstado sts=${sts != null}")
                    return ResultadoRuta(ruta, ok = true, uri = uri, mimeType = "application/dash+xml", httpCode = code, status = "OK", calidadResumen = mpd.second, hlsReserva = p.hlsManifestUrl, alturaElegida = admisibles.maxOf { it.height }, alturas = compatibles.map { it.height }.distinct())
                }
                if (paraTv) return ResultadoRuta(ruta, false, motivo = "Sin pistas compatibles con esta pantalla")
                if (!p.dashMpdUrl.isNullOrBlank()) {
                    Log.i(TAG, "req ruta=${ruta.name} vid=$videoId http=$code status=OK dur=$dur directos=${p.totalDirectos} cifrados=${p.totalCifrados} sabr=${p.tieneSabr} chosen=DASH_URL visitor=$visitorEstado sts=${sts != null}")
                    return ResultadoRuta(ruta, ok = true, uri = Uri.parse(p.dashMpdUrl), mimeType = "application/dash+xml", httpCode = code, status = "OK", calidadResumen = "DASH_URL")
                }
                val progBest = p.progresivos.filter { alturaTope == null || it.height in 1..alturaTope }.maxByOrNull { it.height }
                if (progBest != null) {
                    val urlFinal = if (ruta.requireJS) runCatching { ResolvedorN.transformarUrl(progBest.url) }.getOrDefault(progBest.url) else progBest.url
                    val cal = "PROG ${progBest.codecs.ifBlank { progBest.mimeBase }}@${progBest.height}p"
                    Log.i(TAG, "req ruta=${ruta.name} vid=$videoId http=$code status=OK dur=$dur directos=${p.totalDirectos} cifrados=${p.totalCifrados} sabr=${p.tieneSabr} chosen=$cal visitor=$visitorEstado sts=${sts != null}")
                    return ResultadoRuta(ruta, ok = true, uri = Uri.parse(urlFinal), mimeType = progBest.mimeBase, httpCode = code, status = "OK", calidadResumen = cal, alturaElegida = progBest.height, alturas = listOf(progBest.height))
                }
                if (!p.hlsManifestUrl.isNullOrBlank()) {
                    Log.i(TAG, "req ruta=${ruta.name} vid=$videoId http=$code status=OK dur=$dur directos=${p.totalDirectos} cifrados=${p.totalCifrados} sabr=${p.tieneSabr} chosen=HLS visitor=$visitorEstado sts=${sts != null}")
                    return ResultadoRuta(ruta, ok = true, uri = Uri.parse(p.hlsManifestUrl), mimeType = "application/x-mpegURL", httpCode = code, status = "OK", calidadResumen = "HLS")
                }
                val motivo = when {
                    p.tieneSabr && p.totalDirectos == 0 && p.totalCifrados == 0 -> "SOLO_SABR (sin URL DASH directa)"
                    p.totalCifrados > 0 && p.totalDirectos == 0 -> "SOLO_CIPHER (${p.totalCifrados} con signatureCipher)"
                    else -> "SIN_FORMATO_DIRECTO (directos=${p.totalDirectos} cifrados=${p.totalCifrados} sabr=${p.tieneSabr})"
                }
                Log.i(TAG, "req ruta=${ruta.name} vid=$videoId http=$code status=OK dur=$dur directos=${p.totalDirectos} cifrados=${p.totalCifrados} sabr=${p.tieneSabr} chosen=NINGUNO motivo=$motivo visitor=$visitorEstado sts=${sts != null}")
                ResultadoRuta(ruta, ok = false, motivo = motivo, httpCode = code, status = "SIN_FORMATO")
            }
        } catch (t: Throwable) {
            val m = "${t.javaClass.simpleName}: ${t.message.orEmpty().take(60)}"
            Log.i(TAG, "req ruta=${ruta.name} vid=$videoId http=0 status=EXC motivo=$m visitor=$visitorEstado")
            ResultadoRuta(ruta, ok = false, motivo = m, status = "EXC")
        }
    }
}
