package app.seaofproblems

import android.content.Context
import app.seaofproblems.data.Http
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.channel.ChannelInfo
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * TV nueva: «Suscribirse» con los Seguidos de SOP, desde el reproductor y desde la página de un canal (decisión de SOP del
 * 2026-12-07: «sí, lo del canal, a todo»). Es la misma lista del perfil activo que usa el teléfono (canales_seguidos, «lista»,
 * con url, nombre y foto), así que el canal sale en los Seguidos del teléfono y en el Inicio de SOP. Con la cuenta vinculada
 * se copia a la cuenta, como en el teléfono. El teléfono no se toca: aquí está solo lo que necesita la TV.
 */
object TvSeguidos {

    private val candado = Any()
    private val candadoHandles = Any()
    private const val PREFS_HANDLES = "tv_handles_canal"
    private const val MAX_HANDLES = 500
    private const val ESPERA_FALLO_MS = 10 * 60_000L
    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    private val REGEX_URL_HANDLE = Regex("^https?://(?:www\\.|m\\.)?youtube\\.com/@", RegexOption.IGNORE_CASE)
    private val REGEX_HANDLE = Regex("(?:^|/)@([^/?#\\s]+)")
    private val REGEX_UC = Regex("^UC[\\w-]{22}$")
    private val REGEX_UC_EN_URL = Regex("/channel/(UC[\\w-]{22})")
    private val REGEX_UC_EN_HTML = Regex("(?:\"(?:browseId|externalId|channelId)\"\\s*:\\s*\"|/channel/)(UC[\\w-]{22})")
    private val cargadoHandles = AtomicBoolean(false)
    private val cacheHandles = ConcurrentHashMap<String, String>()
    private val enVuelo = ConcurrentHashMap.newKeySet<String>()
    private val fallidos = ConcurrentHashMap<String, Long>()
    private val hiloHandles = Executors.newSingleThreadExecutor { r ->
        Thread({ android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND); r.run() }, "tv-handles")
    }

    fun urlDe(idCanal: String) = "https://www.youtube.com/channel/$idCanal"

    private fun prefs(ctx: Context) = TvFlujo.prefsPerfil(ctx, "canales_seguidos")

    private fun lista(ctx: Context): JSONArray =
        try { JSONArray(prefs(ctx).getString("lista", null) ?: "[]") } catch (_: Exception) { JSONArray() }

    private fun handleDe(url: String): String? {
        val u = url.trim()
        if (u.isBlank()) return null
        if (!(u.startsWith("@") || u.startsWith("/@") || REGEX_URL_HANDLE.containsMatchIn(u))) return null
        return REGEX_HANDLE.find(u)?.groupValues?.get(1)?.lowercase()?.takeIf { it.isNotBlank() }
    }

    private fun cargarHandles(ctx: Context) {
        if (!cargadoHandles.compareAndSet(false, true)) return
        val txt = ctx.applicationContext.getSharedPreferences(PREFS_HANDLES, Context.MODE_PRIVATE).getString("mapa", null) ?: return
        try {
            val o = JSONObject(txt)
            for (k in o.keys()) {
                val v = o.optString(k)
                if (k.isNotBlank() && REGEX_UC.matches(v)) cacheHandles[k] = v
            }
        } catch (_: Exception) { }
    }

    private fun guardarHandle(ctx: Context, handle: String, id: String) {
        if (!REGEX_UC.matches(id)) return
        val app = ctx.applicationContext
        cargarHandles(app)
        synchronized(candadoHandles) {
            if (cacheHandles.size >= MAX_HANDLES && !cacheHandles.containsKey(handle)) {
                cacheHandles.keys().asSequence().firstOrNull()?.let { cacheHandles.remove(it) }
            }
            cacheHandles[handle] = id
            val o = JSONObject()
            for ((k, v) in cacheHandles) o.put(k, v)
            app.getSharedPreferences(PREFS_HANDLES, Context.MODE_PRIVATE).edit().putString("mapa", o.toString()).apply()
        }
        prefs(app).edit().putLong("handles_ts", System.currentTimeMillis()).apply()
    }

    private fun idDe(ctx: Context, url: String, resolverEnFondo: Boolean = true): String? {
        REGEX_UC_EN_URL.find(url)?.groupValues?.get(1)?.let { return it }
        val h = handleDe(url) ?: return null
        cargarHandles(ctx)
        cacheHandles[h]?.let { return it }
        if (resolverEnFondo) resolverHandleEnFondo(ctx, h)
        return null
    }

    private fun resolverHandleEnFondo(ctx: Context, handle: String) {
        val falloEn = fallidos[handle]
        if (falloEn != null) {
            if (System.currentTimeMillis() - falloEn < ESPERA_FALLO_MS) return
            fallidos.remove(handle)
        }
        if (!enVuelo.add(handle)) return
        val app = ctx.applicationContext
        try {
            hiloHandles.execute {
                try {
                    val id = resolverIdPorRed(handle)
                    if (id != null) { fallidos.remove(handle); guardarHandle(app, handle, id) }
                    else fallidos[handle] = System.currentTimeMillis()
                } finally {
                    enVuelo.remove(handle)
                }
            }
        } catch (_: Throwable) {
            enVuelo.remove(handle)
        }
    }

    private fun resolverHandleSincrono(ctx: Context, handle: String): String? {
        cargarHandles(ctx)
        cacheHandles[handle]?.let { return it }
        val id = resolverIdPorRed(handle)
        if (id != null) { fallidos.remove(handle); guardarHandle(ctx, handle, id) }
        else fallidos[handle] = System.currentTimeMillis()
        return id
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private fun resolverIdPorRed(handle: String): String? {
        val url = "https://www.youtube.com/@$handle"
        val cli = try { Http.cliente.newBuilder().callTimeout(8, TimeUnit.SECONDS).build() } catch (_: Throwable) { return null }
        // 1) Consulta ligera (~1 KB JSON) sin descargar videos ni la página entera del canal
        try {
            val cuerpo = JSONObject()
                .put("context", JSONObject().put("client", JSONObject().put("clientName", "WEB").put("clientVersion", "2.20250101.00.00")))
                .put("url", url).toString()
            val req = Request.Builder().url("https://www.youtube.com/youtubei/v1/navigation/resolve_url?prettyPrint=false")
                .post(cuerpo.toRequestBody(JSON_MEDIA)).build()
            cli.newCall(req).execute().use { r ->
                if (r.isSuccessful) {
                    val id = JSONObject(r.body?.string() ?: "{}").optJSONObject("endpoint")
                        ?.optJSONObject("browseEndpoint")?.optString("browseId").orEmpty()
                    if (REGEX_UC.matches(id)) return id
                }
            }
        } catch (_: Throwable) { }
        // 2) Respaldo leyendo la cabecera del canal por líneas hasta encontrar el ID UC (sin cargar la página en memoria)
        try {
            val req = Request.Builder().url(url).header("User-Agent", "Mozilla/5.0").build()
            cli.newCall(req).execute().use { r ->
                if (!r.isSuccessful) return null
                val br = r.body?.charStream()?.buffered() ?: return null
                var leido = 0
                while (leido < 512 * 1024) {
                    val linea = br.readLine() ?: break
                    leido += linea.length
                    val id = REGEX_UC_EN_HTML.find(linea)?.groupValues?.get(1)
                    if (id != null && REGEX_UC.matches(id)) return id
                }
            }
        } catch (_: Throwable) { }
        return null
    }

    private fun mismoCanal(ctx: Context, a: String, b: String, idB: String? = idDe(ctx, b), hB: String? = handleDe(b)): Boolean {
        if (a.isBlank() || b.isBlank()) return false
        if (a == b) return true
        val idA = idDe(ctx, a)
        if (idA != null && idB != null) return idA == idB
        val hA = handleDe(a)
        if (hA != null && hB != null && hA == hB) return true
        return norm(a) == norm(b)
    }

    private fun norm(u: String): String =
        u.trim().removePrefix("https://").removePrefix("http://").removePrefix("www.").removePrefix("m.").trimEnd('/')

    fun sigue(ctx: Context, url: String): Boolean {
        if (url.isBlank()) return false
        val idB = idDe(ctx, url)
        val hB = handleDe(url)
        val a = lista(ctx)
        for (i in 0 until a.length()) {
            val u = a.optJSONObject(i)?.optString("url").orEmpty()
            if (mismoCanal(ctx, u, url, idB, hB)) return true
        }
        return false
    }

    /** Los canales seguidos, por id, para la página (que marca así sus botones «Suscribirse»): {"UC…": 1, …}. */
    fun idsJs(ctx: Context): String {
        val o = JSONObject()
        val a = lista(ctx)
        for (i in 0 until a.length()) idDe(ctx, a.optJSONObject(i)?.optString("url") ?: "")?.let { o.put(it, 1) }
        return o.toString()
    }

    /**
     * Sigue o deja de seguir el canal [url]. Sin [nombre] o sin [avatar] (desde la página, que solo trae el id), los completa
     * en segundo plano con los datos del canal.
     */
    fun poner(ctx: Context, url: String, on: Boolean, nombre: String = "", avatar: String = "") {
        val app = ctx.applicationContext
        val idInicial = idDe(app, url)
        val hUrl = handleDe(url)
        val canon = idInicial?.let { urlDe(it) } ?: url
        synchronized(candado) {
            val antes = lista(app)
            val nueva = JSONArray()
            for (i in 0 until antes.length()) {
                val o = antes.optJSONObject(i) ?: continue
                if (!mismoCanal(app, o.optString("url"), url, idInicial, hUrl)) nueva.put(o)
            }
            if (on) nueva.put(JSONObject().put("url", canon).put("nombre", nombre).put("avatar", avatar))
            prefs(app).edit().putString("lista", nueva.toString()).apply()
        }
        if (!on && idInicial != null) return
        Thread {
            val idResuelto = idInicial ?: hUrl?.let { resolverHandleSincrono(app, it) }
            if (idInicial == null && idResuelto != null) {
                val urlCanon = urlDe(idResuelto)
                synchronized(candado) {
                    val a = lista(app)
                    val nueva = JSONArray()
                    var puesto = false
                    for (i in 0 until a.length()) {
                        val o = a.optJSONObject(i) ?: continue
                        if (mismoCanal(app, o.optString("url"), url, idResuelto, hUrl)) {
                            if (on && !puesto) {
                                nueva.put(JSONObject().put("url", urlCanon).put("nombre", o.optString("nombre")).put("avatar", o.optString("avatar")))
                                puesto = true
                            }
                        } else nueva.put(o)
                    }
                    prefs(app).edit().putString("lista", nueva.toString()).apply()
                }
            }
            if (!on) return@Thread
            val urlFinal = idResuelto?.let { urlDe(it) } ?: canon
            if (nombre.isBlank() || avatar.isBlank()) completar(app, urlFinal)
            // Al suscribirse, como en el teléfono: se sincroniza ya (la marca de lo último del canal)
            try { Novedades.pasada(app) } catch (_: Throwable) { }
        }.start()
    }

    /** Pone el nombre y la foto del canal en su entrada (red: va en un hilo aparte). */
    private fun completar(ctx: Context, url: String) {
        val info = try { ChannelInfo.getInfo(ServiceList.YouTube, url) } catch (_: Throwable) { return }
        val nombre = info.name ?: ""
        val avatar = try { info.avatars.minByOrNull { kotlin.math.abs(it.height - 88) }?.url } catch (_: Exception) { null } ?: ""
        synchronized(candado) {
            val a = lista(ctx)
            val idU = idDe(ctx, url, resolverEnFondo = false)
            val hU = handleDe(url)
            var cambio = false
            for (i in 0 until a.length()) {
                val o = a.optJSONObject(i) ?: continue
                if (!mismoCanal(ctx, o.optString("url"), url, idU, hU)) continue
                if (o.optString("nombre").isBlank() && nombre.isNotBlank()) { o.put("nombre", nombre); cambio = true }
                if (o.optString("avatar").isBlank() && avatar.isNotBlank()) { o.put("avatar", avatar); cambio = true }
            }
            if (cambio) prefs(ctx).edit().putString("lista", a.toString()).apply()
        }
    }
}
