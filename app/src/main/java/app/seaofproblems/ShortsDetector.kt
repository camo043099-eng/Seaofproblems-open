package app.seaofproblems

import android.content.Context
import android.content.SharedPreferences
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Detección canónica de Shorts de YouTube basada en la señal directa de la fuente (HTTP HEAD a /shorts/{id}).
 * Cuando YouTube recibe una petición a /shorts/{id}:
 *  - Si es un Short real: responde HTTP 200.
 *  - Si es un video normal: responde HTTP 303 redirigiendo a /watch?v={id}.
 * Sin filtros caseros por duración o título (Regla 4 de la casa).
 * Los resultados se guardan en una caché persistente ("shorts_cache") para no repetir llamadas de red.
 */
object ShortsDetector {
    private val pool = Executors.newFixedThreadPool(4) { r ->
        Thread({ try { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND) } catch (_: Throwable) {}; r.run() }, "shorts-detector")
    }
    private val poolFondo = Executors.newFixedThreadPool(2) { r ->
        Thread({ try { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND) } catch (_: Throwable) {}; r.run() }, "shorts-fondo")
    }
    private val clienteBase: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(4, TimeUnit.SECONDS)
            .callTimeout(5, TimeUnit.SECONDS)
            .build()
    }
    private val perfilesActivos = ConcurrentHashMap.newKeySet<String>()
    private val reintentarPerfil = ConcurrentHashMap<String, Boolean>()
    private val cancelarPerfil = ConcurrentHashMap<String, AtomicBoolean>()

    internal data class ResultadoHead(
        val esShort: Boolean?,
        val codigoHttp: Int = 0,
        val retryAfterMs: Long = 0L
    )

    fun idVideo(url: String?): String? {
        if (url.isNullOrBlank()) return null
        return Regex("""(?:[?&]v=|youtu\.be/|/shorts/)([A-Za-z0-9_-]{11})""").find(url)?.groupValues?.get(1)
    }

    private fun prefs(ctx: Context): SharedPreferences =
        ctx.getSharedPreferences("shorts_cache", Context.MODE_PRIVATE)

    /** Consulta la caché local. null si el video nunca ha sido verificado contra la fuente. */
    fun esShortCacheado(ctx: Context, vid: String): Boolean? {
        val p = prefs(ctx)
        return if (p.contains(vid)) p.getBoolean(vid, false) else null
    }

    /** Guarda el resultado canónico en caché. */
    fun recordar(ctx: Context, vid: String, esShort: Boolean) {
        prefs(ctx).edit().putBoolean(vid, esShort).apply()
    }

    private fun clienteHead(cliente: OkHttpClient?): OkHttpClient {
        if (cliente == null) return clienteBase
        return cliente.newBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(4, TimeUnit.SECONDS)
            .callTimeout(5, TimeUnit.SECONDS)
            .build()
    }

    internal fun verificarConEstado(vid: String, cliente: OkHttpClient? = null): ResultadoHead {
        val client = clienteHead(cliente)
        val req = Request.Builder()
            .url("https://www.youtube.com/shorts/$vid")
            .head()
            .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64)")
            .build()

        return try {
            client.newCall(req).execute().use { resp ->
                val retryMs = resp.header("Retry-After")?.trim()?.toLongOrNull()
                    ?.let { (it * 1000L).coerceIn(1_000L, 60_000L) } ?: 0L
                val esShort = when (resp.code) {
                    200 -> true
                    302, 303, 307, 308 -> false
                    404 -> false
                    else -> null
                }
                ResultadoHead(esShort, resp.code, retryMs)
            }
        } catch (_: Exception) {
            ResultadoHead(null, 0, 0L)
        }
    }

    /**
     * Comprueba de forma síncrona contra YouTube si [vid] es un Short o un video normal.
     * Si ya está en caché y no se [forzar], devuelve el resultado sin tocar la red.
     * Devuelve null si no se puede determinar (red caída, timeout, etc.).
     */
    fun verificarSync(ctx: Context, vid: String, cliente: OkHttpClient? = null, forzar: Boolean = false): Boolean? {
        if (!forzar) {
            val cacheado = esShortCacheado(ctx, vid)
            if (cacheado != null) return cacheado
        }

        val res = verificarConEstado(vid, cliente)
        if (res.esShort != null) {
            recordar(ctx, vid, res.esShort)
        }
        return res.esShort
    }

    /** Detiene la clasificación en segundo plano para [perfil] si está corriendo. */
    fun cancelarClasificacion(perfil: String) {
        reintentarPerfil.remove(perfil)
        cancelarPerfil[perfil]?.set(true)
    }

    /**
     * Clasifica en segundo plano (máximo 2 hilos, retroceso ante límite del servidor, de lo más reciente a lo más antiguo)
     * todos los videos aún desconocidos en historial, Me gusta, Ver más tarde y listas propias,
     * aplicando las marcas con una sola escritura por lista al final.
     */
    fun clasificarPendientesAsync(ctx: Context, perfil: String, cliente: OkHttpClient? = null) {
        val appCtx = ctx.applicationContext
        val token = cancelarPerfil.computeIfAbsent(perfil) { AtomicBoolean(false) }
        token.set(false)
        if (!perfilesActivos.add(perfil)) {
            reintentarPerfil[perfil] = true
            return
        }
        Thread({
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
            try {
                do {
                    reintentarPerfil.remove(perfil)
                    if (token.get()) break
                    ejecutarPasadaPerfil(appCtx, perfil, cliente, token)
                } while (reintentarPerfil.remove(perfil) == true && !token.get())
            } catch (_: Throwable) {
            } finally {
                perfilesActivos.remove(perfil)
            }
        }, "shorts-pendientes-$perfil").start()
    }

    private fun ejecutarPasadaPerfil(ctx: Context, perfil: String, cliente: OkHttpClient?, cancelado: AtomicBoolean) {
        val ordenados = ArrayList<String>()
        val vistos = HashSet<String>()
        val cache = prefs(ctx)

        fun registrarSiPendiente(url: String, esMusica: Boolean) {
            if (esMusica) return
            val vid = idVideo(url) ?: return
            if (url.contains("/shorts/")) {
                if (!cache.contains(vid)) recordar(ctx, vid, true)
                return
            }
            if (cache.contains(vid)) return
            if (vistos.add(vid)) ordenados.add(vid)
        }

        // 1. Historial (más reciente primero)
        try {
            val histArr = JSONArray(Almacen.prefs(ctx, perfil, "historial").getString("lista", "[]"))
            for (i in 0 until histArr.length()) {
                val o = histArr.optJSONObject(i) ?: continue
                registrarSiPendiente(o.optString("url", ""), o.optBoolean("esMusica", false))
            }
        } catch (_: Exception) {}

        // 2. Me gusta (más reciente primero)
        for (it in Almacen.leer(ctx, perfil, Almacen.ME_GUSTA)) registrarSiPendiente(it.url, it.esMusica)

        // 3. Ver más tarde (más reciente primero)
        for (it in Almacen.leer(ctx, perfil, Almacen.VER_DESPUES)) registrarSiPendiente(it.url, it.esMusica)

        // 4. Listas propias
        for (ls in Almacen.listas(ctx, perfil)) {
            for (it in ls.items) registrarSiPendiente(it.url, it.esMusica)
        }

        if (ordenados.isNotEmpty() && !cancelado.get()) {
            val clientHead = clienteHead(cliente)
            ejecutarClasificacionEnCola(
                pendientes = ordenados,
                maxHilos = 2,
                consultar = { vid -> verificarConEstado(vid, clientHead) },
                guardarCache = { vid, esShort -> recordar(ctx, vid, esShort) },
                dormir = { ms ->
                    var restante = ms
                    while (restante > 0L && !cancelado.get()) {
                        val paso = minOf(restante, 250L)
                        try { Thread.sleep(paso) } catch (_: InterruptedException) { break }
                        restante -= paso
                    }
                },
                cancelar = { cancelado.get() }
            )
        }

        // Una sola escritura por lista al final usando los resultados cacheados
        try { Almacen.actualizarShortsEnHistorial(ctx, perfil) { esShortCacheado(ctx, it) } } catch (_: Throwable) {}
        try { Almacen.actualizarShortsEnListaPlana(ctx, perfil, Almacen.ME_GUSTA) { esShortCacheado(ctx, it) } } catch (_: Throwable) {}
        try { Almacen.actualizarShortsEnListaPlana(ctx, perfil, Almacen.VER_DESPUES) { esShortCacheado(ctx, it) } } catch (_: Throwable) {}
        try { Almacen.actualizarShortsEnListasPropias(ctx, perfil) { esShortCacheado(ctx, it) } } catch (_: Throwable) {}
    }

    /**
     * Ejecuta clasificación acotada (hasta [maxHilos], por defecto 2) en orden [pendientes],
     * con retroceso exponencial / Retry-After ante límite del servidor (429/503) o fallos consecutivos.
     */
    internal fun ejecutarClasificacionEnCola(
        pendientes: List<String>,
        maxHilos: Int = 2,
        consultar: (String) -> ResultadoHead,
        guardarCache: (String, Boolean) -> Unit,
        dormir: (Long) -> Unit,
        cancelar: () -> Boolean,
        ahoraMs: () -> Long = System::currentTimeMillis
    ): Int {
        if (pendientes.isEmpty()) return 0
        val hilos = maxHilos.coerceIn(1, 2)
        val cursor = AtomicInteger(0)
        val fallosSeguidos = AtomicInteger(0)
        val resueltos = AtomicInteger(0)
        val pausaHasta = AtomicLong(0L)
        val detenido = AtomicBoolean(false)
        val throttled = AtomicBoolean(false)
        val candadoSerie = Any()
        val latch = CountDownLatch(hilos)

        for (w in 0 until hilos) {
            val tarea = Runnable {
                try {
                    while (!detenido.get() && !cancelar()) {
                        if (throttled.get() && w > 0) break   // ante límite del servidor, baja a 1 hilo
                        val idx = cursor.getAndIncrement()
                        if (idx >= pendientes.size) break

                        val esperar = pausaHasta.get() - ahoraMs()
                        if (esperar > 0L) dormir(esperar.coerceAtMost(60_000L))
                        if (detenido.get() || cancelar()) break

                        val vid = pendientes[idx]
                        val res = if (throttled.get()) synchronized(candadoSerie) { consultar(vid) } else consultar(vid)
                        if (res.esShort != null) {
                            fallosSeguidos.set(0)
                            guardarCache(vid, res.esShort)
                            resueltos.incrementAndGet()
                        } else {
                            val n = fallosSeguidos.incrementAndGet()
                            val esLimite = res.codigoHttp == 429 || res.codigoHttp == 503 || res.codigoHttp == 403
                            if (esLimite) throttled.set(true)
                            if (n >= 6) {
                                detenido.set(true)
                                break
                            }
                            val espera = if (res.retryAfterMs > 0L) res.retryAfterMs
                            else if (esLimite) (1500L shl minOf(3, n - 1)).coerceAtMost(15_000L)
                            else 400L
                            pausaHasta.updateAndGet { prev -> maxOf(prev, ahoraMs() + espera) }
                        }
                    }
                } finally {
                    latch.countDown()
                }
            }
            if (hilos == 1) tarea.run() else poolFondo.execute(tarea)
        }
        if (hilos > 1) {
            try { latch.await() } catch (_: InterruptedException) {}
        }
        return resueltos.get()
    }

    /**
     * Enriquece una lista de elementos con la marca canónica de Short.
     * Los elementos con URL canónica /shorts/ se marcan como Short.
     * Para el resto se consulta la caché y la red (HEAD), reemplazando marcas erróneas.
     * Si falla la red, se preserva el estado sin marcar por descarte.
     */
    fun enriquecerListaSync(ctx: Context, items: List<ItemLista>, cliente: OkHttpClient? = null): List<ItemLista> {
        if (items.isEmpty()) return emptyList()

        val desconocidos = ArrayList<String>()
        val resultado = items.map { item ->
            if (item.esMusica) return@map if (item.esShortMarca) item.copy(esShortMarca = false) else item
            val vid = idVideo(item.url) ?: return@map item

            if (item.url.contains("/shorts/")) {
                recordar(ctx, vid, true)
                return@map if (!item.esShortMarca) item.copy(esShortMarca = true) else item
            }

            val c = esShortCacheado(ctx, vid)
            if (c != null) {
                if (item.esShortMarca != c) item.copy(esShortMarca = c) else item
            } else {
                desconocidos.add(vid)
                item
            }
        }.toMutableList()

        if (desconocidos.isEmpty()) return resultado

        // Resolver desconocidos en paralelo con el pool
        val futuros = desconocidos.distinct().map { vid ->
            pool.submit<Pair<String, Boolean?>> {
                vid to verificarSync(ctx, vid, cliente)
            }
        }

        val mapa = HashMap<String, Boolean?>()
        for (f in futuros) {
            try {
                val (vid, esShort) = f.get(6, TimeUnit.SECONDS)
                mapa[vid] = esShort
            } catch (_: Exception) {}
        }

        return resultado.map { item ->
            val vid = idVideo(item.url) ?: return@map item
            val esShort = mapa[vid]
            if (esShort != null) {
                if (item.esShortMarca != esShort) item.copy(esShortMarca = esShort) else item
            } else {
                item
            }
        }
    }
}
