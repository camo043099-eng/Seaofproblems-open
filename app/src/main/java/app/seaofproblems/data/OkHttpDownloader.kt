package app.seaofproblems.data

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request as OkHttpRequest
import okhttp3.RequestBody.Companion.toRequestBody
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response as ExtractorResponse
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException

class OkHttpDownloader(
    private val client: OkHttpClient = Http.cliente
) : Downloader() {
    override fun execute(request: Request): ExtractorResponse {
        val method = request.httpMethod()
        // El servicio de YouTube del extractor solo conoce en-GB y pide TODO en inglés (YouTube devuelve entonces los títulos autotraducidos).
        // Se pide en español latino (es-419, región CO) en cada petición a YouTube: el título que llega es el original.
        val esYoutube = request.url().let { it.contains("youtube.com") || it.contains("youtubei.googleapis.com") }
        val esPlayer = esYoutube && request.url().contains("/youtubei/v1/player")
        val bytes = request.dataToSend()?.let { if (esYoutube) it.toString(Charsets.UTF_8).replace("\"hl\":\"en-GB\"", "\"hl\":\"$IDIOMA\"").toByteArray(Charsets.UTF_8) else it }
        val videoIdPlayer: String? = if (esPlayer && bytes != null) {
            Regex(""""videoId"\s*:\s*"([a-zA-Z0-9_-]{11})"""").find(bytes.toString(Charsets.UTF_8))?.groupValues?.get(1)
        } else null
        val body = bytes?.toRequestBody()
            ?: if (method in METHODS_REQUIRING_BODY) byteArrayOf().toRequestBody() else null
        val url = if (esYoutube) request.url().replace("hl=en-GB", "hl=$IDIOMA") else request.url()
        val okHttpRequest = OkHttpRequest.Builder()
            .url(url)
            .apply {
                request.headers().forEach { (name, values) ->
                    if (esYoutube && name.equals("Accept-Language", true)) return@forEach
                    values.forEach { value -> addHeader(name, value) }
                }
                if (esYoutube) header("Accept-Language", "$IDIOMA,es;q=0.9")
                else if (request.headers().keys.none { it.equals("Accept-Language", true) }) header("Accept-Language", "es-CO,es;q=0.9")
            }
            .method(method, body)
            .build()

        val resp = client.newCall(okHttpRequest).execute()
        return resp.use { response ->
            if (response.code == HTTP_TOO_MANY_REQUESTS) {
                throw ReCaptchaException("ReCaptcha challenge requested", request.url())
            }

            var respString = response.body?.string()
            if (esPlayer && response.code == 403) {
                app.seaofproblems.PoTokenPropio.alRecibir403(videoIdPlayer)
            }
            if (esPlayer && respString != null && (respString.contains("\"LOGIN_REQUIRED\"") || respString.contains("LOGIN_REQUIRED"))) {
                // P2: Reintentar con clientes alternativos y con sesión vinculada si falla
                val cuerpoReq = bytes?.toString(Charsets.UTF_8) ?: ""
                val videoId = Regex(""""videoId"\s*:\s*"([a-zA-Z0-9_-]{11})"""").find(cuerpoReq)?.groupValues?.get(1)
                if (videoId != null) {
                    val alternativo = reintentarPlayer(videoId)
                    if (alternativo != null) {
                        respString = alternativo
                    }
                }
            }
            // E-039: los videos hechos para niños vuelven UNPLAYABLE («Este video no está disponible») con el único cliente que usa el
            // extractor (visionOS), en el teléfono y en la TV. El cliente del estudio para iOS (IOS_PRODUCER) sí los da, sin sesión, con
            // flujos directos sin cifrar: H.264 hasta 1080p, AAC y la lista HLS. Solo se pide cuando visionOS no deja reproducir, así que
            // los demás videos siguen igual (con sus 4K y VP9).
            if (esPlayer && respString != null && estadoDe(respString) == "UNPLAYABLE") {
                val cuerpoReq = bytes?.toString(Charsets.UTF_8) ?: ""
                val videoId = Regex(""""videoId"\s*:\s*"([a-zA-Z0-9_-]{11})"""").find(cuerpoReq)?.groupValues?.get(1)
                if (videoId != null) reintentarProductor(videoId)?.let { respString = it }
            }

            ExtractorResponse(
                response.code,
                response.message,
                response.headers.toMultimap(),
                respString?.let { if (esYoutube) expandirAbreviados(it) else it },
                response.request.url.toString()
            )
        }
    }

    private fun reintentarPlayer(videoId: String): String? {
        val playerUrl = "https://www.youtube.com/youtubei/v1/player?prettyPrint=false"
        val mediaJson = "application/json; charset=utf-8".toMediaType()

        // 1. Reintentar con ANDROID_VR (cliente anónimo que no exige sesión y devuelve streamings)
        try {
            val vrPayload = """{"context":{"client":{"clientName":"ANDROID_VR","clientVersion":"1.60.19","deviceMake":"Oculus","deviceModel":"Quest 3","osName":"Android","osVersion":"12","hl":"$IDIOMA","gl":"CO"}},"videoId":"$videoId","playbackContext":{"contentPlaybackContext":{"html5Preference":"HTML5_PREF_WANTS"}},"contentCheckOk":true,"racyCheckOk":true}"""
            val reqVr = OkHttpRequest.Builder()
                .url(playerUrl)
                .header("Content-Type", "application/json")
                .header("User-Agent", "Mozilla/5.0 (Linux; Android 12; Quest 3) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36")
                .header("X-Youtube-Client-Name", "28")
                .header("X-Youtube-Client-Version", "1.60.19")
                .header("Accept-Language", "$IDIOMA,es;q=0.9")
                .post(vrPayload.toRequestBody(mediaJson))
                .build()
            client.newCall(reqVr).execute().use { r ->
                if (r.isSuccessful) {
                    val s = r.body?.string()
                    if (s != null && !s.contains("\"LOGIN_REQUIRED\"") && s.contains("\"streamingData\"")) {
                        return s
                    }
                }
            }
        } catch (_: Throwable) {}

        // 2. Reintentar con WEB_EMBEDDED_PLAYER (cliente web que sí acepta poToken BotGuard)
        try {
            val pot = try { app.seaofproblems.PoTokenPropio.getWebClientPoToken(videoId) } catch (_: Throwable) { null }
            val embBase = """{"context":{"client":{"clientName":"WEB_EMBEDDED_PLAYER","clientVersion":"1.20240401.01.00","hl":"$IDIOMA","gl":"CO"},"thirdParty":{"embedUrl":"https://www.youtube.com"}},"videoId":"$videoId","contentCheckOk":true,"racyCheckOk":true}"""
            val embPayload = if (pot != null) app.seaofproblems.PoTokenPropio.inyectarEnPlayerRequest(embBase, pot) else embBase
            val reqEmb = OkHttpRequest.Builder()
                .url(playerUrl)
                .header("Content-Type", "application/json")
                .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36")
                .header("X-Youtube-Client-Name", "56")
                .header("X-Youtube-Client-Version", "1.20240401.01.00")
                .header("Accept-Language", "$IDIOMA,es;q=0.9")
                .post(embPayload.toRequestBody(mediaJson))
                .build()
            client.newCall(reqEmb).execute().use { r ->
                if (r.isSuccessful) {
                    val s = r.body?.string()
                    if (s != null && !s.contains("\"LOGIN_REQUIRED\"") && s.contains("\"streamingData\"")) {
                        return if (pot != null) app.seaofproblems.PoTokenPropio.inyectarPotEnStreamingData(s, pot) else s
                    }
                }
            }
        } catch (_: Throwable) {}

        // 3. Último recurso: si el perfil tiene la cuenta vinculada, usar la sesión vinculada del perfil (cookies + SAPISIDHASH)
        try {
            val ctx = try { app.seaofproblems.SeaofproblemsApp.instancia } catch (_: Throwable) { null }
            val sesion = ctx?.let { app.seaofproblems.CuentaGoogle.sesionParaReproducir(it) }
            if (sesion != null) {
                val webPayload = """{"context":{"client":{"clientName":"WEB","clientVersion":"2.20250310.01.00","hl":"$IDIOMA","gl":"CO"}},"videoId":"$videoId","contentCheckOk":true,"racyCheckOk":true}"""
                val reqWeb = OkHttpRequest.Builder()
                    .url(playerUrl)
                    .header("Cookie", sesion.first)
                    .header("Authorization", sesion.second)
                    .header("Origin", "https://www.youtube.com")
                    .header("X-Origin", "https://www.youtube.com")
                    .header("X-Goog-AuthUser", "0")
                    .header("X-Youtube-Client-Name", "1")
                    .header("X-Youtube-Client-Version", "2.20250310.01.00")
                    .header("User-Agent", "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36")
                    .header("Content-Type", "application/json")
                    .header("Accept-Language", "$IDIOMA,es;q=0.9")
                    .post(webPayload.toRequestBody(mediaJson))
                    .build()
                client.newCall(reqWeb).execute().use { r ->
                    if (r.isSuccessful) {
                        val s = r.body?.string()
                        if (s != null && !s.contains("\"LOGIN_REQUIRED\"") && s.contains("\"streamingData\"")) {
                            return s
                        }
                    }
                }
            }
        } catch (_: Throwable) {}

        return null
    }

    /** El reproductor del cliente del estudio para iOS; null si no deja reproducir o falla la red. */
    internal fun reintentarProductor(videoId: String): String? = try {
        require(videoId.matches(Regex("[a-zA-Z0-9_-]{11}")))
        val cuerpo = """{"context":{"client":{"clientName":"IOS_PRODUCER","clientVersion":"$PRODUCTOR_VERSION","deviceMake":"Apple","deviceModel":"iPhone16,2","osName":"iOS","osVersion":"18.6.0.22G86","hl":"$IDIOMA","gl":"CO"}},"videoId":"$videoId","contentCheckOk":true,"racyCheckOk":true}"""
        val req = OkHttpRequest.Builder()
            .url("https://youtubei.googleapis.com/youtubei/v1/player?prettyPrint=false")
            .header("Content-Type", "application/json")
            .header("User-Agent", UA_PRODUCTOR)
            .header("X-Youtube-Client-Name", "92")
            .header("X-Youtube-Client-Version", PRODUCTOR_VERSION)
            .header("Accept-Language", "$IDIOMA,es;q=0.9")
            .post(cuerpo.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()
        client.newCall(req).execute().use { r ->
            r.body?.string()?.takeIf { r.isSuccessful && estadoDe(it) == "OK" && it.contains("\"streamingData\"") }
        }
    } catch (_: Throwable) { null }

    companion object {
        private const val PRODUCTOR_VERSION = "0.111.1"
        internal const val UA_PRODUCTOR = "com.google.ios.ytcreator/$PRODUCTOR_VERSION (iPhone16,2; U; CPU iOS 18_6 like Mac OS X)"
        private val ESTADO = Regex(""""playabilityStatus"\s*:\s*\{\s*"status"\s*:\s*"([A-Z_]+)"""")

        /** El estado de reproducción de una respuesta del reproductor («OK», «UNPLAYABLE», «LOGIN_REQUIRED»…), o null si no lo trae. */
        internal fun estadoDe(respuesta: String): String? = ESTADO.find(respuesta)?.groupValues?.get(1)

        // En es-419 YouTube abrevia los conteos de las tarjetas (canal, relacionados): «5.6 M de vistas», «421 k vistas». El extractor solo sabe leer
        // las abreviaturas inglesas y se queda con «5» o «421». Se expanden a su valor entero («5600000 vistas») antes de entregárselas.
        private val ABREVIADO = Regex("""(\d{1,3}(?:[.,]\d{1,2})?)[\s\u00a0]?(mil millones|millones|mill\.|mil|MM|[kKmMB])([\s\u00a0]+de)?([\s\u00a0]+(?:vistas|visualizaciones|reproducciones|suscriptores|suscriptor))""")

        // Las tarjetas nuevas (relacionados y pestañas de canal) traen el conteo como una cadena suelta «986 M» / «116 k» con espacio duro (U+00A0)
        // y SIN la palabra «vistas»; el extractor la lee como 986 / 116. Solo se tocan cadenas JSON que sean EXACTAMENTE «número + abreviatura».
        private val ABREVIADO_SUELTO = Regex(""""(\d{1,3}(?:[.,]\d{1,2})?)[  ](mil millones|millones|mil|MM|[kKMB])"""")

        private fun factorDe(unidad: String): Double? = when (unidad) {
            "k", "K", "mil" -> 1_000.0
            "m", "M", "mill.", "millones" -> 1_000_000.0
            "MM", "mil millones", "B" -> 1_000_000_000.0
            else -> null
        }

        /**
         * Reemplazo con UN solo Matcher para todo el cuerpo (fallo grave de la TV, 2026-12-06). El `Regex.replace(texto) { }` de Kotlin
         * crea un Matcher nuevo en cada coincidencia, y en Android cada Matcher copia el texto ENTERO a memoria nativa (ICU) hasta que el
         * recolector lo suelta. Con una respuesta de búsqueda de ~1 MB y decenas de conteos eso eran cientos de MB a la vez: medido con el
         * perfilador de memoria nativa en el emulador de TV al cargar el Inicio, 197 de los 222 MB del pico salían de aquí. En un TV box con
         * poca RAM eso pega el aparato entero y el sistema acaba cerrando la app. Así queda una sola copia por respuesta.
         * `cambio` devuelve el texto nuevo, o null para dejar la coincidencia como estaba.
         */
        internal fun reemplazar(re: Regex, texto: String, cambio: (java.util.regex.Matcher) -> String?): String {
            val m = re.toPattern().matcher(texto)
            if (!m.find()) return texto
            val sb = StringBuilder(texto.length)
            var ultimo = 0
            do {
                val nuevo = cambio(m) ?: continue
                sb.append(texto, ultimo, m.start()).append(nuevo)
                ultimo = m.end()
            } while (m.find())
            if (ultimo == 0) return texto
            sb.append(texto, ultimo, texto.length)
            return sb.toString()
        }

        fun expandirAbreviados(cuerpo: String): String {
            var t = cuerpo
            if (t.contains(' ') || t.contains(" k\"") || t.contains(" M\"")) {
                t = reemplazar(ABREVIADO_SUELTO, t) { m ->
                    val n = m.group(1)?.replace(',', '.')?.toDoubleOrNull() ?: return@reemplazar null
                    val f = factorDe(m.group(2) ?: "") ?: return@reemplazar null
                    "\"" + Math.round(n * f).toString() + "\""
                }
            }
            if (!t.contains("vistas") && !t.contains("visualizaciones") && !t.contains("reproducciones") && !t.contains("suscriptor")) return t
            return reemplazar(ABREVIADO, t) { m ->
                val n = m.group(1)?.replace(',', '.')?.toDoubleOrNull() ?: return@reemplazar null
                val factor = factorDe(m.group(2) ?: "") ?: return@reemplazar null
                Math.round(n * factor).toString() + (m.group(4) ?: "")
            }
        }

        const val HTTP_TOO_MANY_REQUESTS = 429
        const val IDIOMA = "es-419"
        val METHODS_REQUIRING_BODY = setOf("POST", "PUT", "PATCH", "PROPPATCH", "REPORT")
    }
}
