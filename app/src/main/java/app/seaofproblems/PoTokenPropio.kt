package app.seaofproblems

import android.content.Context
import android.util.Log
import app.seaofproblems.data.Http
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import org.schabi.newpipe.extractor.services.youtube.PoTokenProvider
import org.schabi.newpipe.extractor.services.youtube.PoTokenResult

/**
 * Pieza 2: proveedor propio de poToken para SOP (sesión anónima, sin cookies ni cuentas).
 *
 * Implementa [PoTokenProvider] de NewPipeExtractor y se enchufa con
 * `YoutubeStreamExtractor.setPoTokenProvider(PoTokenPropio)` además de integrarse en
 * [app.seaofproblems.data.OkHttpDownloader] y [HlsIos].
 *
 * Flujo BotGuard propio:
 * 1) Solicita `visitorData` anónimo a `/youtubei/v1/visitor_id`.
 * 2) Obtiene el reto BotGuard (`interpreterUrl`, `program`, `globalName`) vía `/youtubei/v1/att/get`
 *    (con respaldo en `Waa/Create`).
 * 3) Ejecuta la VM en un WebView oculto y efímero ([BotGuardWebView]).
 * 4) Intercambia el snapshot en `Waa/GenerateIT` por el `integrityToken` y acuña poTokens por
 *    visitante y por video.
 */
object PoTokenPropio : PoTokenProvider {

    private const val TAG = "PoTokenPropio"
    @Volatile private var solicitudWeb: String? = null

    internal fun solicitudPublica(js: String): String? {
        val bloque = js.substringAfter("html5_web_po_request_key", "").take(200).substringBefore('}')
        return Regex("""[?]\s*["'][\w-]{20}["']\s*:\s*["']([\w-]{20})["']""")
            .find(bloque)?.groupValues?.get(1)
    }
    internal const val WEB_CLIENT_VERSION = "2.20250310.01.00"
    internal const val MIN_LONGITUD_POTOKEN = 90
    internal const val MAX_LONGITUD_POTOKEN = 256
    internal const val MAX_REINTENTOS_LONGITUD = 3

    internal fun esLongitudEstandar(token: String): Boolean {
        val maxLen = if (RecetaSesion.actual.get() != null) 1024 else MAX_LONGITUD_POTOKEN
        return token.length in MIN_LONGITUD_POTOKEN..maxLen
    }
    const val USER_AGENT_WEB =
        "Mozilla/5.0 (Linux; Android 12) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"
    internal const val MWEB_CLIENT_NAME = "MWEB"
    internal const val MWEB_CLIENT_ID = 2L
    internal const val MWEB_CLIENT_VERSION = "2.20250310.01.00"
    internal const val USER_AGENT_MWEB =
        "Mozilla/5.0 (iPad; CPU OS 16_7_10 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/16.6 Mobile/15E148 Safari/604.1,gzip(gfe)"

    @Volatile
    private var uaUnificadoCache: String? = null

    /** Quita la marca `wv` del user-agent del WebView del aparato para mantener una sola identidad sin `wv`. */
    internal fun normalizarUserAgentSinWv(uaRaw: String): String {
        val limpio = uaRaw
            .replace(Regex(""";\s*wv\b""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""\bwv\b""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""\s{2,}"""), " ")
            .trim()
        return limpio.ifBlank { USER_AGENT_WEB }
    }

    /** User-agent unificado desde página inicial hasta GenerateIT (sin `wv` cuando `ENSAYO_MWEB` está activo). */
    internal fun userAgentUnificado(): String {
        if (!BuildConfig.ENSAYO_MWEB) return USER_AGENT_WEB
        uaUnificadoCache?.let { return it }
        val raw = appContext?.let { ctx ->
            try { android.webkit.WebSettings.getDefaultUserAgent(ctx) } catch (_: Throwable) { null }
        }.orEmpty()
        return normalizarUserAgentSinWv(raw).also { uaUnificadoCache = it }
    }

    /** User-agent para el cliente MWEB en `/youtubei/v1/player` y SABR cuando `ENSAYO_MWEB` está activo. */
    internal fun userAgentMweb(): String = USER_AGENT_MWEB

    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    private val PROTO_JSON_MEDIA = "application/json+protobuf".toMediaType()

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var apiKeyWaaCache: String? = null

    @Volatile
    private var baseJsUrlCache: String? = null

    @Volatile
    private var signatureTimestampCache: Int? = null

    val gestor = PoTokenGestor()

    val ultimoErrorReal: String?
        get() = gestor.ultimoErrorReal

    fun inicializar(context: Context) {
        appContext = context.applicationContext
        ResolvedorN.inicializar(context)
        if (BuildConfig.ENSAYO_MWEB) {
            Thread({
                runCatching { prepararAcunadorAlArrancar(context.applicationContext) }
            }, "sop-pot-prewarm").start()
        }
    }

    /** Prepara un acuñador BotGuard guardado en segundo plano al arrancar (solo con `-PensayoMweb=true`). */
    internal fun prepararAcunadorAlArrancar(context: Context): Boolean {
        if (!BuildConfig.ENSAYO_MWEB) return false
        return try {
            val ua = userAgentUnificado()
            val visitorData = obtenerVisitorData(null)
            val reto = obtenerRetoBotGuard(visitorData, null)
            BotGuardWebView.AcunadorBotGuard.preparar(
                context = context,
                interpreterUrl = reto.interpreterUrl,
                program = reto.program,
                globalName = reto.globalName,
                visitorData = visitorData,
                userAgent = ua
            ) { snapshot ->
                val resp = intercambiarGenerateIT(snapshot, null)
                resp.integrityToken to resp.ttlSeg
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Precalentamiento de acuñador omitido: ${t.message}")
            BotGuardWebView.AcunadorBotGuard.descartar()
            false
        }
    }

    override fun getWebClientPoToken(videoId: String): PoTokenResult? {
        val ctx = appContext ?: return null.also {
            gestor.registrarError("Contexto de aplicación no inicializado para poToken")
        }
        val traza=if(BuildConfig.DIAGNOSTICO_INTEGRIDAD)
            runCatching { DiagnosticoIntegridad.abrir(videoId,ctx.externalCacheDir) }.getOrNull() else null
        val token = gestor.obtener(videoId) { id ->
            try { generarNuevoToken(ctx,id,traza) }
            catch(e:Exception) { traza?.fallo(e); throw e }
        }
        if(traza!=null) runCatching { DiagnosticoIntegridad.registrar(traza,token!=null) }
        if (token == null) {
            Log.w(TAG, "Proveedor de sesión sin resultado")
            return null
        }
        return PoTokenResult(
            token.visitorData,
            token.playerRequestPoToken,
            token.streamingDataPoToken
        )
    }

    /**
     * Pista 3: el observador usa una sesión anónima propia (sin mezclar con la caché de
     * NewPipeExtractor) para garantizar que visitante, reto, ficha y SABR pertenezcan al mismo par de carga.
     */
    internal fun observarSesion(videoId:String, traza:TrazaSesion) : PoTokenResult? {
        val ctx=appContext ?: return null.also { traza.paso("sin_contexto") }
        val token=if (BuildConfig.ENSAYO_MWEB) {
            traza.paso("ua_sin_wv")
            val visGuardado = BotGuardWebView.AcunadorBotGuard.visitorDataActual()
            val desdeGuardado = if (!visGuardado.isNullOrBlank()) {
                val par = BotGuardWebView.AcunadorBotGuard.acunar(videoId)
                if (par != null && esLongitudEstandar(par.first) && esLongitudEstandar(par.second)) {
                    traza.paso("acunador_guardado_ok")
                    PoTokenGestor.TokenMinteado(
                        visitorData = visGuardado,
                        playerRequestPoToken = par.first,
                        streamingDataPoToken = par.second,
                        expiraEnMs = System.currentTimeMillis() + (PoTokenGestor.TTL_POR_DEFECTO_SEG * 1000L)
                    )
                } else {
                    traza.paso("acunador_guardado_rechazado")
                    BotGuardWebView.AcunadorBotGuard.descartar()
                    null
                }
            } else null
            desdeGuardado ?: gestor.obtenerConReintentoAcunador(
                videoId = videoId,
                maxIntentos = PoTokenGestor.MAX_REINTENTOS_ACUNADOR,
                descartarAcunador = { BotGuardWebView.AcunadorBotGuard.descartar() },
                alDescartar = { n -> traza.paso("acunador_descartado_$n") }
            ) { id, _ ->
                generarNuevoTokenDesdeCero(ctx, id, traza)
            }
        } else {
            try {
                generarNuevoToken(ctx,videoId,traza)
            } catch (e:Exception) {
                traza.fallo(e)
                return null
            }
        }
        if (token == null) return null
        traza.visitante=token.visitorData
        traza.paso("pot_len_${token.playerRequestPoToken.length}_${token.streamingDataPoToken.length}")
        traza.paso("token_disponible")
        return PoTokenResult(token.visitorData,token.playerRequestPoToken,token.streamingDataPoToken)
    }

    /** Pista 2: re-emite un poToken nuevo en caliente manteniendo el mismo visitorData. */
    internal fun reemitirConMismoVisitante(
        videoId: String,
        visitorData: String,
        traza: TrazaSesion? = null,
        usarVideoToken: Boolean = false
    ): ByteArray? {
        val ctx = appContext ?: return null
        if (visitorData.isBlank()) return null
        return try {
            for (intento in 1..MAX_REINTENTOS_LONGITUD) {
                val reto = obtenerRetoBotGuard(visitorData, traza)
                traza?.paso("webview_re")
                val resGecko = if (BuildConfig.ENSAYO_FASTVEIL) {
                    BotGuardGecko.ejecutar(
                        context = ctx,
                        interpreterUrl = reto.interpreterUrl,
                        program = reto.program,
                        globalName = reto.globalName,
                        visitorData = visitorData,
                        videoId = videoId.ifBlank { null }
                    ) { snapshot ->
                        intercambiarGenerateIT(snapshot, traza).integrityToken
                    }?.also { traza?.paso("fastveil_re_ok") }
                } else null
                val resBg = resGecko ?: BotGuardWebView.ejecutar(
                    context = ctx,
                    interpreterUrl = reto.interpreterUrl,
                    program = reto.program,
                    globalName = reto.globalName,
                    visitorData = visitorData,
                    videoId = videoId.ifBlank { null },
                    userAgentOverride = userAgentUnificado()
                ) { snapshot ->
                    intercambiarGenerateIT(snapshot, traza).integrityToken
                }
                traza?.paso("reemision_len_${resBg.visitorPoToken.length}_${resBg.videoPoToken.length}")
                if (esLongitudEstandar(resBg.visitorPoToken) && esLongitudEstandar(resBg.videoPoToken)) {
                    val tok = if (usarVideoToken) resBg.videoPoToken else resBg.visitorPoToken
                    return android.util.Base64.decode(
                        tok,
                        android.util.Base64.URL_SAFE or android.util.Base64.NO_WRAP
                    )
                }
                traza?.paso("reemision_anomala")
            }
            null
        } catch (e: Exception) {
            traza?.fallo(e)
            null
        }
    }

    /** Notifica un rechazo HTTP 403 en reproducción o extracción para renovar el token. */
    fun alRecibir403(videoId: String?) {
        if (BuildConfig.ENSAYO_MWEB) {
            BotGuardWebView.AcunadorBotGuard.descartar()
            gestor.invalidarSesionCompleta()
            return
        }
        gestor.invalidarPor403(videoId)
    }

    /** Añade `&pot=` a una URL de `googlevideo.com` si falta y hay un token disponible. */
    fun agregarPotSiFalta(url: String, poToken: String?): String {
        if (poToken.isNullOrBlank()) return url
        if (!url.contains("googlevideo.com") || url.contains("pot=")) return url
        val sep = if (url.contains('?')) '&' else '?'
        return "$url${sep}pot=$poToken"
    }

    /** Inyecta `visitorData` y `serviceIntegrityDimensions.poToken` en un JSON de `/youtubei/v1/player`. */
    fun inyectarEnPlayerRequest(cuerpoJson: String, pot: PoTokenResult): String {
        return try {
            val obj = JSONObject(cuerpoJson)
            val vis = pot.visitorData.orEmpty()
            if (vis.isNotBlank()) {
                val ctx = obj.optJSONObject("context")
                val cli = ctx?.optJSONObject("client")
                if (cli != null && !cli.has("visitorData")) {
                    cli.put("visitorData", vis)
                }
            }
            val reqPot = pot.playerRequestPoToken.orEmpty()
            if (reqPot.isNotBlank() && !obj.has("serviceIntegrityDimensions")) {
                obj.put("serviceIntegrityDimensions", JSONObject().put("poToken", reqPot))
            }
            obj.toString()
        } catch (_: Throwable) {
            cuerpoJson
        }
    }

    /** Añade `pot=` a las URLs de `streamingData` cuando no lo traen todavía. */
    fun inyectarPotEnStreamingData(respJson: String, pot: PoTokenResult): String {
        val tok = pot.streamingDataPoToken.orEmpty()
        if (tok.isBlank() || !respJson.contains("\"streamingData\"")) return respJson
        return try {
            val obj = JSONObject(respJson)
            val sd = obj.optJSONObject("streamingData") ?: return respJson
            fun parcharLista(arr: JSONArray?) {
                if (arr == null) return
                for (i in 0 until arr.length()) {
                    val item = arr.optJSONObject(i) ?: continue
                    val u = item.optString("url", "")
                    if (u.isNotBlank() && u.contains("googlevideo.com") && !u.contains("pot=")) {
                        item.put("url", agregarPotSiFalta(u, tok))
                    }
                }
            }
            parcharLista(sd.optJSONArray("formats"))
            parcharLista(sd.optJSONArray("adaptiveFormats"))
            val hls = sd.optString("hlsManifestUrl", "")
            if (hls.isNotBlank() && !hls.contains("pot=")) {
                sd.put("hlsManifestUrl", agregarPotSiFalta(hls, tok))
            }
            obj.toString()
        } catch (_: Throwable) {
            respJson
        }
    }

    private data class RetoBotGuard(
        val interpreterUrl: String,
        val program: String,
        val globalName: String
    )

    private data class RespuestaIntegridad(
        val integrityToken: String,
        val ttlSeg: Long
    )

    // Una sesión anónima breve. Siempre se solicita una prueba nueva para cada video.
    private var versionActiva: String? = null
    private var visitanteActivo: String? = null
    private val principal by lazy { android.os.Handler(android.os.Looper.getMainLooper()) }
    private val liberarMovil = Runnable {
        Thread({
            synchronized(this) {
                if (android.os.SystemClock.elapsedRealtime() >= liberarDesde) cerrarMovil()
            }
        }, "sop-cierre-movil").start()
    }
    private var liberarDesde = 0L

    private fun cerrarMovil() {
        principal.removeCallbacks(liberarMovil)
        visitanteActivo = null
        versionActiva = null
        BotGuardWebView.AcunadorBotGuard.descartar()
    }

    @Synchronized
    internal fun parMovil(id: String, traza: TrazaSesion, renovar: Boolean = false): PoTokenResult {
        val acunador = BotGuardWebView.AcunadorBotGuard
        try {
            val visitante = acunador.visitorDataActual()
            if (!renovar && visitante != null && visitante == visitanteActivo &&
                android.os.SystemClock.elapsedRealtime() < liberarDesde) {
                val nueva = acunador.acunar(id)?.second
                if (nueva != null && nueva.length in 90..4096) {
                    traza.visitante = visitante
                    traza.versionMovil = versionActiva
                    traza.paso("sesion_vigente")
                    return PoTokenResult(visitante, nueva, nueva)
                }
            }
            cerrarMovil()
            val token = generarNuevoTokenDesdeCero(requireNotNull(appContext), id, traza)
            visitanteActivo = token.visitorData
            versionActiva = traza.versionMovil
            return PoTokenResult(token.visitorData, token.streamingDataPoToken, token.streamingDataPoToken)
        } catch (e: Exception) {
            cerrarMovil()
            throw e
        } finally {
            if (visitanteActivo != null) {
                liberarDesde = android.os.SystemClock.elapsedRealtime() + 300000
                principal.removeCallbacks(liberarMovil)
                principal.postDelayed(liberarMovil, 300000)
            }
        }
    }

    // Usar visitante y reto de una sola carga anónima, sin ejecutar el HTML.
    private fun inicioMovil(traza: TrazaSesion?): Pair<String, RetoBotGuard> {
        val req = Request.Builder().url("https://www.youtube.com/?app=desktop&persist_app=1")
            .header("User-Agent", userAgentUnificado()).build()
        val pagina = Http.cliente.newCall(req).execute().use {
            check(it.isSuccessful)
            it.peekBody(4L * 1024 * 1024).string()
        }
        fun campo(nombre: String) = Regex(""""$nombre"\s*:\s*"([^"]+)"""").find(pagina)?.groupValues?.get(1)
        traza?.versionMovil = campo("INNERTUBE_CLIENT_VERSION")?.takeIf { it.matches(Regex("[0-9.]+")) }
        traza?.evento = campo("EVENT_ID")?.takeIf { it.matches(Regex("[a-zA-Z0-9_=-]+")) }
        val visitante = requireNotNull(Regex(""""VISITOR_DATA"\s*:\s*"([^"]+)"""").find(pagina))
            .groupValues[1].replace("%3D", "=", true)
        val inicio = requireNotNull(Regex("""window\.ytAtN\(\s*\{\s*['"]R['"]\s*:\s*'""").find(pagina))
        val bruto = pagina.substring(inicio.range.last + 1).substringBefore("'")
        val json = Regex("""\\x([0-9a-fA-F]{2})""").replace(bruto) {
            it.groupValues[1].toInt(16).toChar().toString()
        }.replace("\\/", "/")
        val reto = JSONObject(json).getJSONObject("bgChallenge")
        val url = reto.getJSONObject("interpreterUrl").getString("privateDoNotAccessOrElseTrustedResourceUrlWrappedValue")
        return visitante to RetoBotGuard(url, reto.getString("program"), reto.getString("globalName"))
    }

    private fun generarNuevoTokenDesdeCero(
        context: Context,
        videoId: String,
        traza: TrazaSesion?
    ): PoTokenGestor.TokenMinteado {
        val ua = userAgentUnificado()
        val (visitorData, reto) = try {
            inicioMovil(traza).also { traza?.paso("inicio_ok") }
        } catch (e: Exception) {
            traza?.paso("inicio_" + e.javaClass.simpleName)
            val v = obtenerVisitorData(traza)
            v to obtenerRetoBotGuard(v, traza)
        }
        traza?.visitante = visitorData
        traza?.paso("webview_mweb")
        val ok = BotGuardWebView.AcunadorBotGuard.preparar(
            context = context,
            interpreterUrl = reto.interpreterUrl,
            program = reto.program,
            globalName = reto.globalName,
            visitorData = visitorData,
            evento = traza?.evento,
            userAgent = ua
        ) { snapshot ->
            val it = intercambiarGenerateIT(snapshot, traza)
            it.integrityToken to it.ttlSeg
        }
        if (!ok) {
            throw IllegalStateException("No se pudo preparar acuñador nuevo")
        }
        val par = BotGuardWebView.AcunadorBotGuard.acunar(videoId)
            ?: throw IllegalStateException("Acuñador nuevo devolvió vacío")
        traza?.paso("pot_len_${par.first.length}_${par.second.length}")
        if (par.second.length !in 90..4096) {
            traza?.paso("pot_anomalo")
            throw IllegalStateException("poToken de longitud anómala (${par.first.length}/${par.second.length})")
        }
        return PoTokenGestor.TokenMinteado(
            visitorData = visitorData,
            playerRequestPoToken = par.first,
            streamingDataPoToken = par.second,
            expiraEnMs = System.currentTimeMillis() + (PoTokenGestor.TTL_POR_DEFECTO_SEG * 1000L)
        )
    }

    private fun generarNuevoToken(context: Context, videoId: String, traza:TrazaSesion?=null): PoTokenGestor.TokenMinteado {
        val receta = RecetaSesion.actual.get()
        val visitorData = receta?.visitorDataVivo?.takeIf { it.isNotBlank() } ?: obtenerVisitorData(traza)
        traza?.visitante=visitorData
        traza?.paso("visitante_ok")
        var reto = obtenerRetoBotGuard(visitorData,traza)
        var ultimoRes: BotGuardWebView.Resultado? = null
        var ultimoTtl = PoTokenGestor.TTL_POR_DEFECTO_SEG

        for (intento in 1..MAX_REINTENTOS_LONGITUD) {
            if (intento > 1) {
                reto = obtenerRetoBotGuard(visitorData, traza)
            }
            traza?.paso("webview")
            var ttlSeg = PoTokenGestor.TTL_POR_DEFECTO_SEG
            val resGecko = if (BuildConfig.ENSAYO_FASTVEIL) {
                BotGuardGecko.ejecutar(
                    context = context,
                    interpreterUrl = reto.interpreterUrl,
                    program = reto.program,
                    globalName = reto.globalName,
                    visitorData = visitorData,
                    videoId = videoId.ifBlank { null }
                ) { snapshot ->
                    val it = intercambiarGenerateIT(snapshot, traza)
                    ttlSeg = it.ttlSeg
                    it.integrityToken
                }?.also { traza?.paso("fastveil_ok") }
            } else null
            val resBg = resGecko ?: BotGuardWebView.ejecutar(
                context = context,
                interpreterUrl = reto.interpreterUrl,
                program = reto.program,
                globalName = reto.globalName,
                visitorData = visitorData,
                videoId = videoId.ifBlank { null },
                userAgentOverride = userAgentUnificado()
            ) { snapshot ->
                val it = intercambiarGenerateIT(snapshot,traza)
                ttlSeg = it.ttlSeg
                it.integrityToken
            }
            traza?.paso("pot_len_${resBg.visitorPoToken.length}_${resBg.videoPoToken.length}")
            ultimoRes = resBg
            ultimoTtl = ttlSeg
            if (esLongitudEstandar(resBg.visitorPoToken) && esLongitudEstandar(resBg.videoPoToken)) {
                val expiraMs = System.currentTimeMillis() + (ttlSeg.coerceAtLeast(120L) * 1000L)
                return PoTokenGestor.TokenMinteado(
                    visitorData = visitorData,
                    playerRequestPoToken = resBg.visitorPoToken,
                    streamingDataPoToken = resBg.videoPoToken,
                    expiraEnMs = expiraMs
                )
            }
            traza?.paso("pot_anomalo")
        }

        traza?.paso("pot_anomalo_limite")
        throw IllegalStateException(
            "poToken de longitud anómala (${ultimoRes?.visitorPoToken?.length}/${ultimoRes?.videoPoToken?.length})"
        )
    }

    private fun obtenerVisitorData(traza:TrazaSesion?): String {
        val cuerpo = JSONObject().put(
            "context",
            JSONObject().put(
                "client",
                JSONObject()
                    .put("clientName", "WEB")
                    .put("clientVersion", WEB_CLIENT_VERSION)
                    .put("hl", "es")
                    .put("gl", "CO")
            )
        ).toString()

        val req = Request.Builder()
            .url("https://www.youtube.com/youtubei/v1/visitor_id?prettyPrint=false")
            .header("Content-Type", "application/json")
            .header("User-Agent", userAgentUnificado())
            .header("Origin", "https://www.youtube.com")
            .post(cuerpo.toRequestBody(JSON_MEDIA))
            .build()

        traza?.paso("visitor_id")
        RecetaSesion.clienteActual().newCall(req).execute().use { resp ->
            traza?.http(resp.code)
            if (!resp.isSuccessful) {
                throw IllegalStateException("Error obteniendo visitorData anónimo (HTTP ${resp.code})")
            }
            val json = JSONObject(resp.body?.string().orEmpty())
            val vd = json.optJSONObject("responseContext")?.optString("visitorData").orEmpty()
            if (vd.isBlank() || vd=="null") {
                throw IllegalStateException("YouTube no devolvió visitorData en respuesta anónima")
            }
            return vd
        }
    }

    private fun obtenerRetoBotGuard(visitorData: String,traza:TrazaSesion?): RetoBotGuard {
        // 1) Ruta principal: /youtubei/v1/att/get (no requiere clave WAA aparte)
        try {
            val receta = RecetaSesion.actual.get()
            val ver = receta?.clientVersionVivo?.takeIf { it.isNotBlank() } ?: WEB_CLIENT_VERSION
            val cuerpo = JSONObject()
                .put(
                    "context",
                    JSONObject().put(
                        "client",
                        JSONObject()
                            .put("clientName", "WEB")
                            .put("clientVersion", ver)
                            .put("visitorData", visitorData)
                            .put("hl", "es")
                            .put("gl", "CO")
                    )
                )
                .put("engagementType", "ENGAGEMENT_TYPE_UNBOUND")
                .toString()

            val req = Request.Builder()
                .url("https://www.youtube.com/youtubei/v1/att/get?prettyPrint=false")
                .header("Content-Type", "application/json")
                .header("User-Agent", userAgentUnificado())
                .header("Origin", "https://www.youtube.com")
                .apply {
                    receta?.refererWatch?.let { header("Referer", it) }
                    if (receta != null) header("X-Goog-Visitor-Id", visitorData)
                }
                .post(cuerpo.toRequestBody(JSON_MEDIA))
                .build()

            traza?.paso("att_get")
            RecetaSesion.clienteActual().newCall(req).execute().use { resp ->
                traza?.http(resp.code)
                if (resp.isSuccessful) {
                    val json = JSONObject(resp.body?.string().orEmpty())
                    val bg = json.optJSONObject("bgChallenge")
                    val url = bg?.optJSONObject("interpreterUrl")
                        ?.optString("privateDoNotAccessOrElseTrustedResourceUrlWrappedValue")
                        .orEmpty()
                    val program = bg?.optString("program").orEmpty()
                    val globalName = bg?.optString("globalName").orEmpty()
                    if (url.isNotBlank() && program.isNotBlank() && globalName.isNotBlank()) {
                        return RetoBotGuard(url, program, globalName)
                    }
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "att/get falló, intentando Waa/Create: ${t.message}")
        }

        traza?.paso("respaldo")
        return obtenerRetoWaaCreate(traza)
    }

    private fun obtenerRetoWaaCreate(traza:TrazaSesion?): RetoBotGuard {
        // 2) Respaldo: google.internal.waa.v1.Waa/Create
        val apiKey = obtenerApiKeyWaa()
        val claveSolicitud = checkNotNull(solicitudWeb) { "Solicitud no configurada" }
        val req = Request.Builder()
            .url("https://jnn-pa.googleapis.com/\$rpc/google.internal.waa.v1.Waa/Create")
            .header("Content-Type", "application/json+protobuf")
            .header("X-Goog-Api-Key", apiKey)
            .header("X-User-Agent", "grpc-web-javascript/0.1")
            .header("User-Agent", userAgentUnificado())
            .header("Origin", "https://www.youtube.com")
            .post(JSONArray().put(claveSolicitud).toString().toRequestBody(PROTO_JSON_MEDIA))
            .build()

        traza?.paso("create")
        RecetaSesion.clienteActual().newCall(req).execute().use { resp ->
            traza?.http(resp.code)
            if (!resp.isSuccessful) {
                throw IllegalStateException("BotGuard Create falló (HTTP ${resp.code})")
            }
            val arr = JSONArray(resp.body?.string().orEmpty())
            val reto = arr.optJSONArray(1)
                ?: throw IllegalStateException("BotGuard Create devolvió formato inesperado")
            var interpreterUrl = ""
            var program = ""
            var globalName = ""
            for (i in 0 until reto.length()) {
                val s = reto.optString(i, "")
                when {
                    s.startsWith("http") || s.startsWith("//") -> if (interpreterUrl.isEmpty()) interpreterUrl = s
                    s.length > 64 -> if (program.isEmpty()) program = s
                    s.isNotEmpty() && s.all { it.isLetterOrDigit() || it == '_' || it == '$' } ->
                        if (globalName.isEmpty()) globalName = s
                }
            }
            if (interpreterUrl.isBlank() || program.isBlank() || globalName.isBlank()) {
                throw IllegalStateException("BotGuard Create sin parámetros completos de VM")
            }
            return RetoBotGuard(interpreterUrl, program, globalName)
        }
    }

    private fun intercambiarGenerateIT(botguardResponse: String,traza:TrazaSesion?): RespuestaIntegridad {
        val apiKey = obtenerApiKeyWaa()
        val claveSolicitud = checkNotNull(solicitudWeb) { "Solicitud no configurada" }
        val body = JSONArray()
            .put(claveSolicitud)
            .put(botguardResponse)
            .toString()

        val req = Request.Builder()
            .url("https://jnn-pa.googleapis.com/\$rpc/google.internal.waa.v1.Waa/GenerateIT")
            .header("Content-Type", "application/json+protobuf")
            .header("X-Goog-Api-Key", apiKey)
            .header("X-User-Agent", "grpc-web-javascript/0.1")
            .header("User-Agent", userAgentUnificado())
            .header("Origin", "https://www.youtube.com")
            .header("Referer", "https://www.youtube.com/")
            .post(body.toRequestBody(PROTO_JSON_MEDIA))
            .build()

        traza?.paso("integridad")
        RecetaSesion.clienteActual().newCall(req).execute().use { resp ->
            traza?.http(resp.code)
            if (!resp.isSuccessful) {
                if(traza!=null && resp.code==403) {
                    traza.paso(runCatching {
                        resp.peekBody(MotivoIntegridad.LIMITE+1).use {
                            val truncado=it.contentLength()>MotivoIntegridad.LIMITE
                            MotivoIntegridad.resumir(it.string(),truncado)
                        }
                    }.getOrDefault("sin_lectura"))
                }
                throw IllegalStateException("BotGuard GenerateIT rechazado (HTTP ${resp.code})")
            }
            val arr = JSONArray(resp.body?.string().orEmpty())
            val integrityToken = arr.optString(0, "")
            val ttl = arr.optLong(1, PoTokenGestor.TTL_POR_DEFECTO_SEG)
            if (integrityToken.isBlank()) {
                throw IllegalStateException("BotGuard GenerateIT sin integrityToken")
            }
            return RespuestaIntegridad(integrityToken, ttl)
        }
    }

    internal fun obtenerContexto(): Context? = appContext

    /** Obtiene la URL de `base.js` pública del reproductor web (cacheada junto con la clave WAA). */
    internal fun obtenerBaseJsUrl(): String? {
        RecetaSesion.actual.get()?.baseJsUrlVivo?.let { return it }
        baseJsUrlCache?.let { return it }
        runCatching { obtenerApiKeyWaa() }
        return baseJsUrlCache
    }

    /** Obtiene el `signatureTimestamp` público del reproductor web (cacheado junto con la clave WAA). */
    internal fun obtenerSignatureTimestamp(): Int? {
        RecetaSesion.actual.get()?.stsVivo?.let { return it }
        signatureTimestampCache?.let { return it }
        runCatching { obtenerApiKeyWaa() }
        return signatureTimestampCache
    }

    private fun obtenerApiKeyWaa(): String {
        apiKeyWaaCache?.let { return it }
        val paginas = listOf(
            "https://www.youtube.com/embed/",
            "https://www.youtube.com/"
        )
        val regexBaseJs = Regex("""(/s/player/[^"']+base\.js)""")
        val regexWaaKey = Regex("""\[\s*["']X-Goog-Api-Key["']\s*\]\s*[:=]\s*["'](AIzaSy[A-Za-z0-9_-]{33})["']""")
        val regexSts = Regex("""signatureTimestamp:(\d+)""")
        for (u in paginas) {
            try {
                val r = Request.Builder().url(u).header("User-Agent", userAgentUnificado()).get().build()
                val basePath = Http.cliente.newCall(r).execute().use { resp ->
                    if (!resp.isSuccessful) null
                    else regexBaseJs.find(resp.body?.string().orEmpty())?.groupValues?.get(1)
                } ?: continue
                val fullJsUrl = "https://www.youtube.com$basePath"
                baseJsUrlCache = fullJsUrl
                val rJs = Request.Builder()
                    .url(fullJsUrl)
                    .header("User-Agent", userAgentUnificado())
                    .get()
                    .build()
                Http.cliente.newCall(rJs).execute().use { respJs ->
                    if (respJs.isSuccessful) {
                        val js = respJs.body?.string().orEmpty()
                        regexSts.find(js)?.groupValues?.get(1)?.toIntOrNull()?.let { signatureTimestampCache = it }
                        val key = regexWaaKey.find(js)?.groupValues?.get(1)
                        val solicitud = solicitudPublica(js)
                        if (!key.isNullOrBlank() && solicitud != null) {
                            solicitudWeb = solicitud
                            apiKeyWaaCache = key
                            return key
                        }
                    }
                }
            } catch (_: Throwable) {
            }
        }
        throw IllegalStateException("No se pudo obtener la clave pública de WAA para BotGuard")
    }
}
