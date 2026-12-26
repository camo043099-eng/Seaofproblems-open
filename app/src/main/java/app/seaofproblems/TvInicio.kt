package app.seaofproblems

import android.content.Context
import android.content.SharedPreferences
import app.seaofproblems.data.Http
import org.json.JSONArray
import org.json.JSONObject
import org.schabi.newpipe.extractor.InfoItem
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.channel.ChannelInfo
import org.schabi.newpipe.extractor.channel.tabs.ChannelTabInfo
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.extractor.stream.StreamType
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit

/**
 * El Inicio de SOP en la TV nueva (T6a). Como invitado, el Inicio de la interfaz sale vacío: SOP lo llena con sus estantes,
 * con las mismas fuentes que el Inicio del teléfono, y el script los pinta con las piezas de la interfaz.
 *  · con o sin cuenta vinculada: un estante por cada semilla del Inicio local del teléfono (lo visto, los canales seguidos,
 *    un favorito, un tema de lo visto y lo buscado), con lo que trae cada una; si falta contenido o no hay semillas,
 *    se completa con lo general (Populares, Música, Videojuegos, Noticias, Deportes).
 * Sin «Continuar viendo»: esa fila es del teléfono (SOP, 2026-12-06).
 * Solo lee lo del perfil (historial, favoritos, canales seguidos, búsquedas, ajustes); la lógica de MainActivity no se toca.
 * Lo armado se guarda por perfil: al abrir se pinta al instante y se rehace en segundo plano cuando caduca.
 */
object TvInicio {
    private const val TTL_LOCAL_MS = 30 * 60_000L     // como el Inicio local del teléfono
    private const val POR_ESTANTE = 14
    private const val MINIMO = 4
    private const val MIN_ESTANTES_CUENTA = 4
    private const val ESPERA_TOTAL_S = 20L
    /** Más viejo que esto, lo guardado no se pinta al abrir: se espera a lo nuevo (unos segundos) para no enseñar lo de ayer. */
    private const val PINTABLE_MS = 6 * 60 * 60_000L

    class Mosaico(
        val id: String, val titulo: String, val canal: String, val dur: Long, val vistas: Long, val fecha: String,
        val short: Boolean, val vivo: Boolean, val canalId: String
    )
    class Estante(val titulo: String, val items: List<Mosaico>, val shorts: Boolean = false, val clave: String = "")
    class Armado(val fuente: String, val estantes: List<Estante>, val hora: Long, val ms: Long, val nota: String = "", val conCuenta: Boolean = false)


    data class FilaInicioConfig(
        val id: String,
        val titulo: String,
        val descripcion: String,
        val visible: Boolean = true
    )

    private const val PREFS_APARATO = "tv_aparato"
    private const val CLAVE_ORDEN = "inicio_filas_orden"
    private const val CLAVE_OCULTAS = "inicio_filas_ocultas"

    val FILAS_POR_DEFECTO: List<FilaInicioConfig> = listOf(
        FilaInicioConfig("vistos", "Porque viste…", "Recomendaciones basadas en videos que viste"),
        FilaInicioConfig("canales", "Lo nuevo de tus canales", "Videos recientes de canales que sigues"),
        FilaInicioConfig("shorts", "Shorts", "Fila de videos cortos verticales en Inicio"),
        FilaInicioConfig("favorito", "Porque te gustó…", "Sugerencias basadas en tus favoritos"),
        FilaInicioConfig("tema", "Más sobre tus temas", "Temas relacionados con lo que ves"),
        FilaInicioConfig("busquedas", "Porque buscaste…", "Sugerencias según tus búsquedas"),
        FilaInicioConfig("populares", "Populares", "Videos destacados del momento"),
        FilaInicioConfig("musica", "Música", "Canciones, álbumes y mezclas"),
        FilaInicioConfig("videojuegos", "Videojuegos", "Partidas, reseñas y lanzamientos"),
        FilaInicioConfig("noticias", "Noticias", "Actualidad e informativos"),
        FilaInicioConfig("deportes", "Deportes", "Resúmenes, jugadas y eventos")
    )

    fun personalizacionDisponible(ctx: Context): Boolean =
        Tv.esTv(ctx)

    private fun prefsAparato(ctx: Context): SharedPreferences =
        ctx.getSharedPreferences(PREFS_APARATO, Context.MODE_PRIVATE)

    fun invalidarCache(ctx: Context) {
        prefsInicio(ctx).edit().remove("json").apply()
    }

    fun configFilas(ctx: Context): List<FilaInicioConfig> {
        if (!personalizacionDisponible(ctx)) return FILAS_POR_DEFECTO
        val p = prefsAparato(ctx)
        return resolverConfig(p.getString(CLAVE_ORDEN, null), p.getString(CLAVE_OCULTAS, null))
    }

    fun alternarFila(ctx: Context, id: String): List<FilaInicioConfig> {
        if (!personalizacionDisponible(ctx)) return FILAS_POR_DEFECTO
        val actual = configFilas(ctx)
        val ocultas = actual.filter { !it.visible }.map { it.id }.toSet()
        val nuevasOcultas = alternarEnOcultas(ocultas, id)
        guardarConfig(ctx, actual.map { it.id }, nuevasOcultas)
        return configFilas(ctx)
    }

    fun moverFila(ctx: Context, id: String, delta: Int): List<FilaInicioConfig> {
        if (!personalizacionDisponible(ctx)) return FILAS_POR_DEFECTO
        val actual = configFilas(ctx)
        val nuevoOrden = moverEnLista(actual.map { it.id }, id, delta)
        val ocultas = actual.filter { !it.visible }.map { it.id }.toSet()
        guardarConfig(ctx, nuevoOrden, ocultas)
        return configFilas(ctx)
    }

    fun restablecerConfigFilas(ctx: Context): List<FilaInicioConfig> {
        if (!personalizacionDisponible(ctx)) return FILAS_POR_DEFECTO
        prefsAparato(ctx).edit().remove(CLAVE_ORDEN).remove(CLAVE_OCULTAS).apply()
        invalidarCache(ctx)
        return FILAS_POR_DEFECTO
    }

    private fun guardarConfig(ctx: Context, orden: List<String>, ocultas: Set<String>) {
        val arrOrden = JSONArray().apply { orden.forEach { put(it) } }
        val arrOcultas = JSONArray().apply { ocultas.forEach { put(it) } }
        prefsAparato(ctx).edit()
            .putString(CLAVE_ORDEN, arrOrden.toString())
            .putString(CLAVE_OCULTAS, arrOcultas.toString())
            .apply()
        invalidarCache(ctx)
    }

    fun configJs(ctx: Context): String {
        if (!personalizacionDisponible(ctx)) return JSONObject().put("activo", false).toString()
        val cfg = configFilas(ctx)
        val orden = JSONArray().apply { cfg.forEach { put(it.id) } }
        val ocultos = JSONObject().apply { cfg.filter { !it.visible }.forEach { put(it.id, true) } }
        return JSONObject().put("activo", true).put("orden", orden).put("ocultos", ocultos).toString()
    }

    internal fun resolverConfig(ordenJson: String?, ocultasJson: String?): List<FilaInicioConfig> {
        val porId = FILAS_POR_DEFECTO.associateBy { it.id }
        val orden = ArrayList<String>()
        if (!ordenJson.isNullOrBlank()) {
            try {
                val a = JSONArray(ordenJson)
                for (i in 0 until a.length()) {
                    val id = a.optString(i)
                    if (id in porId && id !in orden) orden += id
                }
            } catch (_: Exception) { }
        }
        for (f in FILAS_POR_DEFECTO) if (f.id !in orden) orden += f.id

        val ocultas = HashSet<String>()
        if (!ocultasJson.isNullOrBlank()) {
            try {
                val a = JSONArray(ocultasJson)
                for (i in 0 until a.length()) a.optString(i).takeIf { it in porId }?.let { ocultas += it }
            } catch (_: Exception) { }
        }
        return orden.map { id -> porId.getValue(id).copy(visible = id !in ocultas) }
    }

    internal fun moverEnLista(ordenActual: List<String>, id: String, delta: Int): List<String> {
        val lista = ordenActual.toMutableList()
        val idx = lista.indexOf(id)
        if (idx < 0 || delta == 0) return lista
        val destino = (idx + delta).coerceIn(0, lista.lastIndex)
        if (destino == idx) return lista
        lista.removeAt(idx)
        lista.add(destino, id)
        return lista
    }

    internal fun alternarEnOcultas(ocultasActuales: Set<String>, id: String): Set<String> {
        val res = ocultasActuales.toMutableSet()
        if (!res.add(id)) res.remove(id)
        return res
    }

    internal fun claveDeEstante(titulo: String, shorts: Boolean, clave: String = ""): String {
        if (clave.isNotBlank()) return clave
        if (shorts) return "shorts"
        val t = titulo.lowercase()
        return when {
            t == "shorts" -> "shorts"
            t.startsWith("porque viste") -> "vistos"
            t.startsWith("lo nuevo de") -> "canales"
            t.startsWith("porque te gustó") -> "favorito"
            t.startsWith("más sobre") -> "tema"
            t.startsWith("porque buscaste") -> "busquedas"
            t == "populares" -> "populares"
            t == "música" -> "musica"
            t == "videojuegos" -> "videojuegos"
            t == "noticias" -> "noticias"
            t == "deportes" -> "deportes"
            else -> ""
        }
    }

    internal fun aplicarPersonalizacionAEstantes(estantes: List<Estante>, config: List<FilaInicioConfig>): List<Estante> {
        val ocultas = config.filter { !it.visible }.map { it.id }.toSet()
        val rango = config.withIndex().associate { (i, f) -> f.id to i }
        return estantes
            .filter { e -> claveDeEstante(e.titulo, e.shorts, e.clave) !in ocultas }
            .withIndex()
            .sortedWith(compareBy({ (i, e) -> rango[claveDeEstante(e.titulo, e.shorts, e.clave)] ?: Int.MAX_VALUE }, { it.index }))
            .map { it.value }
    }

    internal fun aplicarPersonalizacionJson(json: JSONObject, config: List<FilaInicioConfig>): JSONObject {
        val arr = json.optJSONArray("e") ?: return json
        val ocultas = config.filter { !it.visible }.map { it.id }.toSet()
        val rango = config.withIndex().associate { (i, f) -> f.id to i }
        val filtrados = ArrayList<Pair<Int, JSONObject>>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val k = claveDeEstante(obj.optString("t"), obj.optBoolean("s", false), obj.optString("k"))
            if (k in ocultas) continue
            filtrados += (rango[k] ?: Int.MAX_VALUE) to obj
        }
        val ordenados = filtrados.withIndex()
            .sortedWith(compareBy({ it.value.first }, { it.index }))
            .map { it.value.second }
        val out = JSONObject(json.toString())
        out.put("e", JSONArray().apply { ordenados.forEach { put(it) } })
        return out
    }

    fun perfilActivo(ctx: Context): String =
        ctx.getSharedPreferences("perfiles", Context.MODE_PRIVATE).getString("activo", "principal") ?: "principal"

    private fun prefsDe(ctx: Context, base: String, perfil: String): SharedPreferences =
        ctx.getSharedPreferences(if (perfil == "principal") base else "${base}_$perfil", Context.MODE_PRIVATE)

    private fun conCuenta(ctx: Context, perfil: String) = TvActivity.haySesionWeb(ctx)

    // ---------------------------------------------------------------- lo guardado

    // Se guarda uno solo, con la persona a la que pertenece (un perfil por TV): si se cambia de persona, se rehace; y al
    // borrar una persona no queda un archivo suyo suelto (el teléfono borra los archivos de cada persona con su propia lista).
    private fun prefsInicio(ctx: Context): SharedPreferences = ctx.getSharedPreferences("tv_inicio", Context.MODE_PRIVATE)

    /** Lo último armado para el perfil activo, ya en el formato del script, o null (con cuenta no se usan estantes de SOP). */
    fun guardado(ctx: Context): JSONObject? {
        if (conCuenta(ctx, perfilActivo(ctx))) return null
        val p = prefsInicio(ctx)
        if (p.getString("perfil", null) != perfilActivo(ctx)) return null
        val j = try { p.getString("json", null)?.let { JSONObject(it) } } catch (_: Exception) { null } ?: return null
        if (j.optString("f") == "cuenta") return null
        return j
    }

    /** Lo guardado si es reciente (se pinta al abrir), o null. */
    fun paraPintar(ctx: Context): JSONObject? {
        val g = guardado(ctx) ?: return null
        val edad = System.currentTimeMillis() - g.optLong("h")
        if (edad < 0 || edad > PINTABLE_MS) return null
        if (g.optBoolean("c", false)) return null
        return if (personalizacionDisponible(ctx)) aplicarPersonalizacionJson(g, configFilas(ctx)) else g
    }

    /** Toca rehacerlo: solo sin cuenta vinculada, cuando no hay nada o caducó. */
    fun tocaArmar(ctx: Context): Boolean {
        if (conCuenta(ctx, perfilActivo(ctx))) return false
        val g = guardado(ctx) ?: return true
        if (g.optBoolean("c", false)) return true
        val edad = System.currentTimeMillis() - g.optLong("h")
        return edad < 0 || edad > TTL_LOCAL_MS
    }

    fun guardar(ctx: Context, perfil: String, json: JSONObject) {
        prefsInicio(ctx).edit().putString("perfil", perfil).putString("json", json.toString()).apply()
    }

    // ---------------------------------------------------------------- armar (en segundo plano)

    fun armar(ctx: Context): Armado {
        val t0 = System.currentTimeMillis()
        val perfil = perfilActivo(ctx)
        val cuenta = conCuenta(ctx, perfil)
        val personal = personalizacionDisponible(ctx)
        val config = if (personal) configFilas(ctx) else FILAS_POR_DEFECTO
        val ocultas = if (personal) config.filter { !it.visible }.map { it.id }.toSet() else emptySet()
        val sinShorts = prefsDe(ctx, "ajustes", perfil).getBoolean("ocultar_shorts", false) || ("shorts" in ocultas)
        var nota = ""
        val semillas = semillas(ctx, perfil).filter { it.clave !in ocultas }
        val usados = HashSet<String>()
        val cortos = ArrayList<Mosaico>()
        val estantes = ArrayList<Estante>()
        if (semillas.isNotEmpty()) estantes += local(ctx, perfil, semillas, sinShorts, usados, cortos)
        if (semillas.isEmpty() || (cuenta && estantes.size < MIN_ESTANTES_CUENTA)) {
            val yaShorts = estantes.any { it.shorts }
            val extra = general(ctx, sinShorts, usados, if (yaShorts) null else cortos, ocultas)
            if (estantes.isEmpty()) estantes += extra
            else {
                val nuevos = extra.filter { !it.shorts }
                val falta = maxOf(0, 5 - estantes.size)
                estantes += nuevos.take(falta)
                if (!yaShorts && !sinShorts && cortos.size >= MINIMO) estantes.add(minOf(2, estantes.size), Estante("Shorts", cortos.take(20), shorts = true, clave = "shorts"))
            }
        }
        val finales = if (personal) aplicarPersonalizacionAEstantes(estantes, config) else estantes
        val fuente = if (semillas.isEmpty()) "general" else "local"
        if (finales.isEmpty()) nota = "no llegó nada (¿sin red?)"
        return Armado(fuente, finales, System.currentTimeMillis(), System.currentTimeMillis() - t0, nota, cuenta)
    }

    /** Las semillas del Inicio local del teléfono (`semillasInicio`), cada una con el título de su estante. */
    private class Semilla(val titulo: String, val tipo: String, val valor: String, val clave: String = "")

    private fun semillas(ctx: Context, perfil: String): List<Semilla> {
        val hist = leerLista(prefsDe(ctx, "historial", perfil))
            .filter {
                val u = it.optString("url")
                !it.optBoolean("esMusica") && !it.optBoolean("esShort") && !it.optBoolean("esShortMarca") &&
                    !u.contains("/shorts/") && (ShortsDetector.idVideo(u)?.let { id -> ShortsDetector.esShortCacheado(ctx, id) } != true)
            }
        val vistos = hist.take(12).shuffled().take(3).map { Semilla("Porque viste «${corto(it.optString("titulo"))}»", "video", it.optString("url"), "vistos") }
        val canales = leerLista(prefsDe(ctx, "canales_seguidos", perfil)).filter { it.optString("url").isNotBlank() }
            .shuffled().take(3).map { Semilla("Lo nuevo de ${it.optString("nombre").ifBlank { "un canal que sigues" }}", "canal", it.optString("url"), "canales") }
        val urlsVistos = vistos.map { it.valor }.toSet()
        val fav = leerLista(prefsDe(ctx, "favoritos", perfil))
            .filter { !it.optBoolean("esMusica") && it.optString("url") !in urlsVistos && ShortsDetector.idVideo(it.optString("url")) != null }
            .randomOrNull()?.let { Semilla("Porque te gustó «${corto(it.optString("titulo"))}»", "video", it.optString("url"), "favorito") }
        val tema = hist.randomOrNull()?.let { palabrasClave(it.optString("titulo")) }?.takeIf { it.isNotBlank() }
            ?.let { Semilla("Más sobre «${corto(it)}»", "busqueda", it, "tema") }
        val busq = try {
            val a = JSONArray(prefsDe(ctx, "busquedas", perfil).getString("lista", "[]"))
            (0 until a.length()).map { a.getString(it) }
        } catch (_: Exception) { emptyList() }
            .take(10).shuffled().take(2).map { Semilla("Porque buscaste «${corto(it)}»", "busqueda", it, "busquedas") }
        if (vistos.isEmpty() && canales.isEmpty() && busq.isEmpty()) return emptyList()
        return (vistos + listOfNotNull(fav, tema) + busq + canales).shuffled()
    }

    private fun local(
        ctx: Context,
        perfil: String,
        semillas: List<Semilla>,
        sinShorts: Boolean,
        usados: HashSet<String> = HashSet(),
        cortos: ArrayList<Mosaico> = ArrayList()
    ): List<Estante> {
        // Lo ya visto no se recomienda (como en el teléfono)
        val vistos = HashSet<String>()
        for (o in leerLista(prefsDe(ctx, "historial", perfil))) ShortsDetector.idVideo(o.optString("url"))?.let { vistos.add(it); usados.add(it) }
        val traidos = traer(semillas.map { s -> Callable { listaDe(s) } })
        val out = ArrayList<Estante>()
        for ((i, s) in semillas.withIndex()) {
            val crudos = traidos[i] ?: continue
            val porCanal = HashMap<String, Int>()
            val items = ArrayList<Mosaico>()
            for (m in filtrar(ctx, crudos)) {
                if (m.vivo) continue
                if (m.short) { if (!sinShorts && m.id !in vistos && cortos.none { it.id == m.id }) cortos += m; continue }
                if (!usados.add(m.id)) continue
                if (s.tipo != "canal") {   // ningún canal domina un estante
                    val n = porCanal[m.canal] ?: 0
                    if (n >= 2) { usados.remove(m.id); continue }
                    porCanal[m.canal] = n + 1
                }
                items += m
                if (items.size >= POR_ESTANTE) break
            }
            if (items.size >= MINIMO) out += Estante(s.titulo, items, clave = s.clave) else items.forEach { usados.remove(it.id) }
        }
        // El estante de Shorts va tercero, como en el teléfono (tras unas cuantas tarjetas)
        if (!sinShorts && cortos.size >= MINIMO) out.add(minOf(2, out.size), Estante("Shorts", cortos.shuffled().take(20), shorts = true, clave = "shorts"))
        return out
    }

    /** Sin historial, sin canales y sin búsquedas: lo general, por secciones. */
    private fun general(
        ctx: Context,
        sinShorts: Boolean,
        usados: HashSet<String> = HashSet(),
        cortosOut: ArrayList<Mosaico>? = ArrayList(),
        ocultas: Set<String> = emptySet()
    ): List<Estante> {
        val secciones = listOf(
            Triple("populares", "Populares", "videos populares"),
            Triple("musica", "Música", "música"),
            Triple("videojuegos", "Videojuegos", "videojuegos"),
            Triple("noticias", "Noticias", "noticias"),
            Triple("deportes", "Deportes", "deportes")
        ).filter { it.first !in ocultas }
        val traidos = traer(secciones.map { (_, _, q) -> Callable { listaDe(Semilla("", "busqueda", q)) } })
        val out = ArrayList<Estante>()
        for ((i, s) in secciones.withIndex()) {
            val items = filtrar(ctx, traidos[i] ?: continue).filter { !it.vivo }
                .filter { m ->
                    if (m.short) {
                        if (cortosOut != null && !sinShorts && m.id !in usados && cortosOut.none { it.id == m.id }) cortosOut += m
                        false
                    } else usados.add(m.id)
                }
                .take(POR_ESTANTE)
            if (items.size >= MINIMO) out += Estante(s.second, items, clave = s.first)
        }
        if (cortosOut != null && !sinShorts && cortosOut.size >= MINIMO) out.add(minOf(2, out.size), Estante("Shorts", cortosOut.take(20), shorts = true, clave = "shorts"))
        return out
    }

    /** Trae cada lista en paralelo, de a tres (el box tiene poca memoria), con un tope total. */
    private fun traer(tareas: List<Callable<List<Crudo>>>): List<List<Crudo>?> {
        if (tareas.isEmpty()) return emptyList()
        val pool = Executors.newFixedThreadPool(3)
        try {
            val futuros: List<Future<List<Crudo>>> = tareas.map { pool.submit(it) }
            val limite = System.currentTimeMillis() + ESPERA_TOTAL_S * 1000
            return futuros.map { f ->
                try { f.get(maxOf(1L, limite - System.currentTimeMillis()), TimeUnit.MILLISECONDS) } catch (_: Throwable) { f.cancel(true); null }
            }
        } finally { pool.shutdownNow() }
    }

    /** Lo que trae una semilla, sin filtrar. */
    private class Crudo(val m: Mosaico, val canalUrl: String)

    private fun listaDe(s: Semilla): List<Crudo> {
        val srv = ServiceList.YouTube
        val items: List<InfoItem> = when (s.tipo) {
            "video" -> StreamInfo.getInfo(srv, s.valor).relatedItems
            "canal" -> {
                val rss = Regex("/channel/(UC[\\w-]{22})").find(s.valor)?.groupValues?.get(1)?.let { canalRss(it) }
                if (!rss.isNullOrEmpty()) return rss
                val info = ChannelInfo.getInfo(srv, s.valor)
                val tab = info.tabs?.firstOrNull { it.contentFilters?.contains("videos") == true } ?: return emptyList()
                ChannelTabInfo.getInfo(srv, tab).relatedItems
            }
            else -> srv.getSearchExtractor(s.valor).let { it.fetchPage(); it.initialPage.items }
        }
        return items.filterIsInstance<StreamInfoItem>().mapNotNull { desdeItem(it) }
    }

    private fun desdeItem(s: StreamInfoItem): Crudo? {
        val id = ShortsDetector.idVideo(s.url) ?: return null
        val corto = (try { s.isShortFormContent } catch (_: Throwable) { false }) || s.url.contains("/shorts/")
        val vivo = s.streamType == StreamType.LIVE_STREAM || s.streamType == StreamType.AUDIO_LIVE_STREAM
        val fecha = try { s.uploadDate?.instant?.let { relativa(it.toEpochMilli()) } } catch (_: Throwable) { null }
            ?: fechaEs(try { s.textualUploadDate } catch (_: Throwable) { null }) ?: ""
        val canalUrl = try { s.uploaderUrl ?: "" } catch (_: Throwable) { "" }
        return Crudo(Mosaico(id, s.name ?: "", s.uploaderName ?: "", maxOf(0L, s.duration), s.viewCount, fecha, corto, vivo, canalId(canalUrl)), canalUrl)
    }

    /** Ocultos («No me interesa», canales ocultos) y patrocinados fuera, como en el teléfono. */
    private fun filtrar(ctx: Context, l: List<Crudo>): List<Mosaico> {
        val comoItems = l.map { c -> ItemLista(c.m.titulo, c.m.canal, c.m.dur, null, "https://www.youtube.com/watch?v=${c.m.id}", canalUrl = c.canalUrl.ifBlank { null }) to c.m }
        val quedan = Ocultos.filtrar(ctx, comoItems.map { it.first }).map { it.url }.toHashSet()
        return comoItems.filter { (it, _) -> it.url in quedan && !esPatrocinado(it) }.map { it.second }
    }

    private fun canalId(u: String) = Regex("/channel/(UC[\\w-]{22})").find(u)?.groupValues?.get(1) ?: ""

    /** Lo último de un canal por su RSS (rápido y ligero), como el Inicio local del teléfono. */
    private fun canalRss(cid: String): List<Crudo> = try {
        val req = okhttp3.Request.Builder().url("https://www.youtube.com/feeds/videos.xml?channel_id=$cid")
            .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64)").build()
        val xml = Http.cliente.newBuilder().callTimeout(java.time.Duration.ofSeconds(5)).build()
            .newCall(req).execute().use { r -> if (r.isSuccessful) r.body?.string() else null } ?: ""
        val p = android.util.Xml.newPullParser().apply { setInput(java.io.StringReader(xml)) }
        val out = ArrayList<Crudo>()
        var enEntrada = false; var id = ""; var titulo = ""; var autor = ""; var fecha = ""; var vistas = -1L
        var ev = p.eventType
        while (ev != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
            val tag = p.name
            if (ev == org.xmlpull.v1.XmlPullParser.START_TAG) {
                if (tag == "entry") { enEntrada = true; id = ""; titulo = ""; autor = ""; fecha = ""; vistas = -1L }
                else if (enEntrada) when (tag) {
                    "yt:videoId", "videoId" -> id = p.nextText()
                    "title" -> titulo = p.nextText()
                    "name" -> if (autor.isEmpty()) autor = p.nextText()
                    "published" -> fecha = p.nextText()
                    "media:statistics", "statistics" -> vistas = p.getAttributeValue(null, "views")?.toLongOrNull() ?: -1L
                }
            } else if (ev == org.xmlpull.v1.XmlPullParser.END_TAG && tag == "entry") {
                enEntrada = false
                if (id.length == 11 && titulo.isNotBlank()) {
                    val ms = try { java.time.Instant.parse(fecha).toEpochMilli() } catch (_: Exception) { 0L }
                    out += Crudo(Mosaico(id, titulo, autor, 0L, vistas, if (ms > 0) relativa(ms) else "", false, false, cid),
                        "https://www.youtube.com/channel/$cid")
                }
            }
            ev = p.next()
        }
        out
    } catch (_: Throwable) { emptyList() }

    // ---------------------------------------------------------------- al formato del script

    fun aJson(a: Armado): JSONObject = JSONObject().apply {
        put("f", a.fuente); put("c", a.conCuenta); put("h", a.hora); put("ms", a.ms)
        if (a.nota.isNotBlank()) put("nota", a.nota)
        put("e", JSONArray().apply {
            for (e in a.estantes) put(JSONObject().apply {
                put("t", e.titulo)
                if (e.shorts) put("s", true)
                if (e.clave.isNotBlank()) put("k", e.clave)
                put("i", JSONArray().apply {
                    for (m in e.items) put(JSONObject().apply {
                        put("id", m.id); put("t", m.titulo); put("c", m.canal)
                        if (m.short) put("s", true) else if (m.vivo) put("vivo", true) else if (m.dur > 0) put("d", duracion(m.dur))
                        val linea = listOf(if (m.vistas >= 0) vistas(m.vistas) else "", m.fecha).filter { it.isNotBlank() }.joinToString(" • ")
                        if (linea.isNotBlank()) put("l", linea)
                        if (m.canalId.isNotBlank()) put("cid", m.canalId)
                    })
                })
            })
        })
    }

    fun mosaicos(j: JSONObject): Int {
        val e = j.optJSONArray("e") ?: return 0
        return (0 until e.length()).sumOf { e.optJSONObject(it)?.optJSONArray("i")?.length() ?: 0 }
    }

    // ---------------------------------------------------------------- textos

    private fun leerLista(p: SharedPreferences): List<JSONObject> = try {
        val a = JSONArray(p.getString("lista", "[]"))
        (0 until a.length()).mapNotNull { a.optJSONObject(it) }
    } catch (_: Exception) { emptyList() }

    private fun corto(s: String): String { val t = s.trim(); return if (t.length <= 42) t else t.take(40).trimEnd() + "…" }

    /** Las palabras que dicen de qué va un título (las de `palabrasClave` del teléfono). */
    private fun palabrasClave(titulo: String): String {
        val vacias = setOf("para", "como", "esto", "esta", "este", "con", "que", "los", "las", "del", "una", "unos",
            "the", "and", "with", "from", "official", "video", "oficial", "letra", "lyrics", "audio", "feat", "full", "clip")
        val palabras = titulo.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.length >= 4 && it !in vacias }.distinct().take(4)
        return if (palabras.isEmpty()) titulo else palabras.joinToString(" ")
    }

    private fun duracion(s: Long): String {
        val h = s / 3600; val m = (s % 3600) / 60; val ss = s % 60
        return if (h > 0) String.format(java.util.Locale.US, "%d:%02d:%02d", h, m, ss) else String.format(java.util.Locale.US, "%d:%02d", m, ss)
    }

    private fun vistas(n: Long): String = compacto(n) + if (n == 1L) " vista" else " vistas"

    /** «1,2 M», «35 mil», «1,5 mil», «980» (también los comentarios y los Me gusta del reproductor de TV). */
    internal fun compacto(n: Long): String {
        fun dec(v: Double): String { val t = String.format(java.util.Locale.US, "%.1f", v); return (if (t.endsWith(".0")) t.dropLast(2) else t).replace('.', ',') }
        return when {
            n >= 1_000_000 -> dec(n / 1_000_000.0) + " M"
            n >= 10_000 -> (n / 1000).toString() + " mil"
            n >= 1_000 -> dec(n / 1000.0) + " mil"
            else -> n.toString()
        }
    }

    internal fun relativa(ms: Long): String {
        val seg = ((System.currentTimeMillis() - ms) / 1000).coerceAtLeast(0)
        fun plural(n: Long, uno: String, varios: String) = "hace $n " + if (n == 1L) uno else varios
        return when {
            seg < 60 -> "hace un momento"
            seg < 3600 -> plural(seg / 60, "minuto", "minutos")
            seg < 86_400 -> plural(seg / 3600, "hora", "horas")
            seg < 7 * 86_400L -> plural(seg / 86_400, "día", "días")
            seg < 30 * 86_400L -> plural(seg / (7 * 86_400L), "semana", "semanas")
            seg < 365 * 86_400L -> plural(seg / (30 * 86_400L), "mes", "meses")
            else -> plural(seg / (365 * 86_400L), "año", "años")
        }
    }

    /** «9 days ago» → «hace 9 días» (el extractor puede traer la fecha en inglés). Las tarjetas nuevas de la fuente (relacionados y
     *  pestañas de canal) la abrevian: «hace 9 a» (años), «hace 4 m» (meses); se escribe entera, como las demás. */
    internal fun fechaEs(t: String?): String? {
        if (t.isNullOrBlank()) return null
        val corta = Regex("""(^|\s)hace (\d+) (a|m|sem|d|h|min)\.?$""", RegexOption.IGNORE_CASE).find(t.trim())
        if (corta != null) {
            val n = corta.groupValues[2].toLong()
            val (uno, varios) = when (corta.groupValues[3].lowercase()) {
                "a" -> "año" to "años"; "m" -> "mes" to "meses"; "sem" -> "semana" to "semanas"
                "d" -> "día" to "días"; "h" -> "hora" to "horas"; else -> "minuto" to "minutos"
            }
            return t.trim().substring(0, corta.range.first) + corta.groupValues[1] + "hace $n " + if (n == 1L) uno else varios
        }
        if (t.startsWith("hace", ignoreCase = true)) return t
        val m = Regex("""(\d+)\s*(seconds?|minutes?|hours?|days?|weeks?|months?|years?)\s+ago""", RegexOption.IGNORE_CASE).find(t) ?: return null
        val n = m.groupValues[1].toLong()
        val (uno, varios) = when (m.groupValues[2].lowercase().removeSuffix("s")) {
            "second" -> "segundo" to "segundos"; "minute" -> "minuto" to "minutos"; "hour" -> "hora" to "horas"
            "day" -> "día" to "días"; "week" -> "semana" to "semanas"; "month" -> "mes" to "meses"; else -> "año" to "años"
        }
        return "hace $n " + if (n == 1L) uno else varios
    }
}
