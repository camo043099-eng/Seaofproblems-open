package app.seaofproblems

import app.seaofproblems.data.Http
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Pieza de ensayo (-PensayoReceta=true, apagada por defecto):
 * Sesión HTTP anónima efímera en memoria con CookieJar de primera parte
 * (solo youtube.com / googlevideo.com, sin persistencia ni cuentas) y precarga
 * de la página watch?v= para obtener ytcfg y cookies de sesión del mismo par de carga.
 */
internal class RecetaSesion {
    private val almacen = ConcurrentHashMap<String, MutableList<Cookie>>()

    @Volatile var clientVersionVivo: String? = null
    @Volatile var visitorDataVivo: String? = null
    @Volatile var stsVivo: Int? = null
    @Volatile var baseJsUrlVivo: String? = null
    @Volatile var refererWatch: String? = null

    val jar = object : CookieJar {
        override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
            val host = url.host
            if (!host.endsWith("youtube.com") && !host.endsWith("googlevideo.com")) return
            val lista = almacen.getOrPut(host) { mutableListOf() }
            synchronized(lista) {
                for (c in cookies) {
                    lista.removeAll { it.name == c.name && it.domain == c.domain && it.path == c.path }
                    if (c.expiresAt > System.currentTimeMillis()) lista.add(c)
                }
            }
        }

        override fun loadForRequest(url: HttpUrl): List<Cookie> {
            val ahora = System.currentTimeMillis()
            val out = mutableListOf<Cookie>()
            for ((_, lista) in almacen) {
                synchronized(lista) {
                    lista.removeAll { it.expiresAt <= ahora }
                    for (c in lista) {
                        if (c.matches(url)) out.add(c)
                    }
                }
            }
            return out
        }
    }

    val http: OkHttpClient = Http.cliente.newBuilder()
        .cookieJar(jar)
        .followRedirects(false)
        .followSslRedirects(false)
        .callTimeout(20, TimeUnit.SECONDS)
        .build()

    fun cargarPaginaWatch(videoId: String, traza: TrazaSesion) {
        var url = "https://www.youtube.com/watch?v=$videoId&hl=es"
        refererWatch = url
        runCatching {
            for (salto in 0..2) {
                val req = Request.Builder()
                    .url(url)
                    .header("User-Agent", PoTokenPropio.userAgentUnificado())
                    .header("Accept-Language", "es,en;q=0.8")
                    .get()
                    .build()
                http.newCall(req).execute().use { resp ->
                    if (resp.code in 300..399) {
                        val loc = resp.header("Location").orEmpty()
                        if (loc.startsWith("https://") && (loc.contains("youtube.com/"))) {
                            url = loc
                            refererWatch = loc
                            return@use
                        }
                    }
                    traza.paso("watch_${resp.code}")
                    if (!resp.isSuccessful) return
                    val html = resp.body?.string().orEmpty()
                    clientVersionVivo = Regex(""""INNERTUBE_CLIENT_VERSION"\s*:\s*"([^"]+)"""").find(html)?.groupValues?.get(1)
                    visitorDataVivo = Regex(""""VISITOR_DATA"\s*:\s*"([^"]+)"""").find(html)?.groupValues?.get(1)
                    stsVivo = Regex(""""STS"\s*:\s*(\d+)""").find(html)?.groupValues?.get(1)?.toIntOrNull()
                    // Mantener base.js de /embed/ para ResolvedorN (el móvil provoca 403 en RedSabr)
                    baseJsUrlVivo = null
                    val cfgOk = !clientVersionVivo.isNullOrBlank() && !visitorDataVivo.isNullOrBlank()
                    traza.paso(if (cfgOk) "watch_cfg_ok" else "watch_cfg_parcial")
                    traza.paso("watch_cookies_${cantidadCookies()}")
                    return
                }
            }
        }.onFailure { traza.paso("watch_err") }
    }

    fun cantidadCookies(): Int = almacen.values.sumOf { synchronized(it) { it.size } }

    companion object {
        val actual = ThreadLocal<RecetaSesion?>()
        fun clienteActual(): OkHttpClient = actual.get()?.http ?: Http.cliente
    }
}
