package app.seaofproblems

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Listas locales de la cuenta Sea (por perfil): Me gusta, Ver más tarde y Listas propias.
 * Es la fuente de verdad: lo que se importa de fuera se vuelve dato de Sea y de ahí en adelante vive y cambia solo aquí.
 */
object Almacen {
    const val ME_GUSTA = "megusta"
    const val VER_DESPUES = "ver_mas_tarde"
    const val LISTAS = "listas_sea"

    val CANDADO_PLANAS = Any()
    val CANDADO_LISTAS = Any()

    // Solo el hilo que aplica datos remotos suprime el eco. La UI sigue emitiendo cambios.
    private val aplicandoRemoto = ThreadLocal<Boolean>()
    internal fun desdeRemoto() = aplicandoRemoto.get() == true
    internal fun aplicarLoteRemoto(operacion: () -> Boolean): Boolean {
        val anidada = desdeRemoto()
        aplicandoRemoto.set(true)
        return try { operacion() } catch (_: Exception) { false }
        finally { if (!anidada) aplicandoRemoto.remove() }
    }

    private fun emitirSync(ctx: Context, perfil: String, categoria: String, elemId: String, datos: JSONObject, borrado: Boolean = false) {
        if (desdeRemoto()) return
        try { Edicion.registrarCambioSync(ctx, perfil, categoria, elemId, datos.toString(), borrado) } catch (_: Throwable) {}
    }

    fun prefs(ctx: Context, perfil: String, base: String) =
        ctx.getSharedPreferences(if (perfil == "principal") base else "${base}_$perfil", Context.MODE_PRIVATE)

    private fun idClaveLista(url: String) = ShortsDetector.idVideo(url) ?: url

    internal fun actualizarExistente(ex: ItemLista, item: ItemLista): Pair<ItemLista, Boolean> {
        val seMarcoMusica = !ex.esMusica && item.esMusica
        val esMus = ex.esMusica || item.esMusica
        val actualizado = ex.copy(
            titulo = if (item.titulo.isNotBlank()) item.titulo else ex.titulo,
            canal = item.canal ?: ex.canal,
            duracionSeg = if (item.duracionSeg > 0) item.duracionSeg else ex.duracionSeg,
            miniaturaUrl = item.miniaturaUrl ?: ex.miniaturaUrl,
            avatarUrl = item.avatarUrl ?: ex.avatarUrl,
            esMusica = esMus,
            esShortMarca = if (esMus) false else (ex.esShortMarca || item.esShortMarca || item.url.contains("/shorts/")),
            fechaMs = if (item.fechaMs > 0) item.fechaMs else ex.fechaMs,
            fechaTexto = item.fechaTexto ?: ex.fechaTexto
        )
        return actualizado to seMarcoMusica
    }

    // ---- Listas planas de videos/canciones (Me gusta, Ver más tarde) ----
    fun leer(ctx: Context, perfil: String, base: String): List<ItemLista> = try {
        val a = JSONArray(prefs(ctx, perfil, base).getString("lista", "[]"))
        (0 until a.length()).mapNotNull { aItem(a.optJSONObject(it)) }
    } catch (_: Exception) { emptyList() }

    fun contiene(ctx: Context, perfil: String, base: String, url: String): Boolean {
        val targetId = idClaveLista(url)
        return leer(ctx, perfil, base).any { idClaveLista(it.url) == targetId }
    }

    /** Añade al principio si no estaba (sin duplicar por URL/id). Si ya estaba, actualiza sus datos en su posición actual. Devuelve true si fue añadido de nuevo o si un elemento existente se promovió a canción (esMusica cambió a true). */
    fun agregar(ctx: Context, perfil: String, base: String, item: ItemLista): Boolean = synchronized(CANDADO_PLANAS) {
        val l = leer(ctx, perfil, base)
        val (salida, nuevos, cambio) = aplicarLoteEnMemoria(l, listOf(item))
        if (cambio) guardar(ctx, perfil, base, salida)
        nuevos > 0
    }

    /**
     * Aplica un lote de elementos en orden de la fuente (el primero arriba, o justo después de [despuesDeIds] si se pagina).
     * Una lectura, una mezcla en memoria y una escritura. Devuelve cuántos elementos nuevos entraron (o pasaron a música).
     */
    fun agregarLote(ctx: Context, perfil: String, base: String, items: List<ItemLista>, despuesDeIds: List<String> = emptyList()): Int {
        if (items.isEmpty()) return 0
        synchronized(CANDADO_PLANAS) {
            val l = leer(ctx, perfil, base)
            val (salida, nuevos, cambio) = aplicarLoteEnMemoria(l, items, despuesDeIds)
            if (cambio) guardar(ctx, perfil, base, salida)
            return nuevos
        }
    }

    internal data class ResultadoLote(val items: List<ItemLista>, val nuevos: Int, val cambio: Boolean)

    /**
     * Mezcla en memoria equivalente a llamar [agregar] uno por uno sobre [nuevos].reversed() cuando [despuesDeIds] está vacío,
     * o insertando los elementos nuevos justo después del primer ancla presente en [despuesDeIds] para páginas siguientes.
     */
    internal fun aplicarLoteEnMemoria(
        previos: List<ItemLista>,
        nuevos: List<ItemLista>,
        despuesDeIds: List<String> = emptyList()
    ): ResultadoLote {
        if (nuevos.isEmpty()) return ResultadoLote(previos, 0, false)
        val existentes = previos.toMutableList()
        val extIdx = HashMap<String, Int>(existentes.size * 2)
        for (i in existentes.indices) {
            val tid = idClaveLista(existentes[i].url)
            if (!extIdx.containsKey(tid)) extIdx[tid] = i
        }
        var nuevosCount = 0
        var cambio = false

        if (despuesDeIds.isEmpty()) {
            val prepended = ArrayList<ItemLista>()
            val prepIdx = HashMap<String, Int>()
            for (i in nuevos.indices.reversed()) {
                val item = nuevos[i]
                val tid = idClaveLista(item.url)
                val pPos = prepIdx[tid]
                if (pPos != null) {
                    val (act, promo) = actualizarExistente(prepended[pPos], item)
                    if (act != prepended[pPos]) { prepended[pPos] = act; cambio = true }
                    if (promo) nuevosCount++
                } else {
                    val ePos = extIdx[tid]
                    if (ePos != null) {
                        val (act, promo) = actualizarExistente(existentes[ePos], item)
                        if (act != existentes[ePos]) { existentes[ePos] = act; cambio = true }
                        if (promo) nuevosCount++
                    } else {
                        prepIdx[tid] = prepended.size
                        prepended.add(item)
                        nuevosCount++
                        cambio = true
                    }
                }
            }
            if (prepended.isEmpty()) return ResultadoLote(existentes, nuevosCount, cambio)
            val salida = ArrayList<ItemLista>(prepended.size + existentes.size)
            for (i in prepended.indices.reversed()) salida.add(prepended[i])
            salida.addAll(existentes)
            return ResultadoLote(salida, nuevosCount, true)
        }

        val insertados = ArrayList<ItemLista>()
        val insIdx = HashMap<String, Int>()
        for (item in nuevos) {
            val tid = idClaveLista(item.url)
            val ePos = extIdx[tid]
            if (ePos != null) {
                val (act, promo) = actualizarExistente(existentes[ePos], item)
                if (act != existentes[ePos]) { existentes[ePos] = act; cambio = true }
                if (promo) nuevosCount++
            } else {
                val iPos = insIdx[tid]
                if (iPos != null) {
                    val (act, promo) = actualizarExistente(insertados[iPos], item)
                    if (act != insertados[iPos]) { insertados[iPos] = act; cambio = true }
                    if (promo) nuevosCount++
                } else {
                    insIdx[tid] = insertados.size
                    insertados.add(item)
                    nuevosCount++
                    cambio = true
                }
            }
        }
        if (insertados.isEmpty()) return ResultadoLote(existentes, nuevosCount, cambio)
        val anchorPos = despuesDeIds.firstNotNullOfOrNull { extIdx[it] }
        val salida = ArrayList<ItemLista>(existentes.size + insertados.size)
        if (anchorPos != null) {
            for (i in 0..anchorPos) salida.add(existentes[i])
            salida.addAll(insertados)
            for (i in (anchorPos + 1) until existentes.size) salida.add(existentes[i])
        } else {
            salida.addAll(existentes)
            salida.addAll(insertados)
        }
        return ResultadoLote(salida, nuevosCount, true)
    }

    fun quitar(ctx: Context, perfil: String, base: String, url: String) = synchronized(CANDADO_PLANAS) {
        val targetId = idClaveLista(url)
        guardar(ctx, perfil, base, leer(ctx, perfil, base).filter { idClaveLista(it.url) != targetId })
    }

    /** Alterna; devuelve true si queda dentro. */
    fun alternar(ctx: Context, perfil: String, base: String, item: ItemLista): Boolean =
        if (contiene(ctx, perfil, base, item.url)) { quitar(ctx, perfil, base, item.url); false } else { agregar(ctx, perfil, base, item); true }

    fun guardar(ctx: Context, perfil: String, base: String, l: List<ItemLista>) {
        val categoria = when (base) {
            ME_GUSTA -> "megusta"
            VER_DESPUES -> "listas"
            "historial" -> "historial"
            else -> null
        }
        val previos = if (categoria != null && !desdeRemoto()) leer(ctx, perfil, base) else emptyList()
        val a = JSONArray(); l.forEach { a.put(deItem(it)) }
        prefs(ctx, perfil, base).edit().putString("lista", a.toString()).apply()
        if (categoria != null && !desdeRemoto()) {
            fun elemDe(item: ItemLista): String {
                val id = idClaveLista(item.url)
                return if (base == VER_DESPUES) "vermas:$id" else id
            }
            val nuevosIds = l.map { elemDe(it) }.toSet()
            for (item in l) emitirSync(ctx, perfil, categoria, elemDe(item), deItem(item))
            for (item in previos) if (elemDe(item) !in nuevosIds)
                emitirSync(ctx, perfil, categoria, elemDe(item), deItem(item), borrado = true)
        }
    }

    /** Tope del historial: el mismo que usa la app al apuntar lo que suena (MainActivity.registrarHistorial). */
    const val MAX_HISTORIAL = 5000

    /** Señal de [mezclarHistorial]: no se mezcló nada por heap crítico. Distinta de 0 («nada nuevo»); nunca se suma a un conteo. */
    const val DIFERIDO = -1

    /** Heap crítico: casi lleno de verdad (usado > 88 % del tope) y ya crecido (reservado ≥ 95 % del tope). */
    internal fun heapCritico(usado: Long, reservado: Long, tope: Long): Boolean =
        usado > tope * 0.88 && reservado >= tope * 0.95

    /** Punto de inyección para pruebas; por defecto mide el heap real. */
    @Volatile internal var sondaHeapCritico: () -> Boolean = {
        val rt = Runtime.getRuntime()
        heapCritico(rt.totalMemory() - rt.freeMemory(), rt.totalMemory(), rt.maxMemory())
    }

    /** La misma clave que usa la app para el historial: un mismo video con otro enlace (tiempo, lista…) es la misma entrada. */
    private val reIdV = Regex("[?&]v=([\\w-]{11})")
    private val reIdCorto = Regex("youtu\\.be/([\\w-]{11})")
    // (el id sale igual que en CuentaGoogle.idVideo; no se llama a CuentaGoogle para no crear su Handler fuera de la app)
    internal fun claveHistorial(url: String, musica: Boolean): String =
        (reIdV.find(url) ?: reIdCorto.find(url))?.groupValues?.get(1)?.let { (if (musica) "m:" else "v:") + it } ?: url

    /**
     * Mezcla en el historial local (esquema plano que lee la app) lo que trae la cuenta. Corre cada minuto con la app abierta.
     * Reglas (2026-12-05, L3 (b): las canciones locales y las descargas desaparecían del historial):
     *  - Nunca se pone una hora en el futuro. Antes, cada pasada sellaba lo de la cuenta por encima de la hora más alta que ya
     *    hubiera, así que esas horas se iban adelantando sin parar y lo que sonaba en SOP quedaba siempre debajo; luego se
     *    cortaba a 300 y lo que la cuenta no conoce (Tu música local, descargas, sin conexión) se perdía. Las horas que ya
     *    quedaron en el futuro se traen a justo antes de ahora, en su mismo orden.
     *  - Lo que ya estaba conserva su hora, su sitio y sus datos; solo se ponen al día título, canal y miniatura, y la duración
     *    si faltaba. La hora en que sonó en SOP manda: la cuenta recibe lo de SOP con retraso y suele mostrarlo por debajo de
     *    cosas más viejas, así que reordenar según la cuenta bajaba justo lo recién escuchado.
     *  - Lo nuevo de la cuenta entra en el orden de la cuenta y con su DÍA REAL de visto (sección Hoy/Ayer/fecha
     *    de la cuenta, en vistoMs): importarlo hoy no lo convierte en visto hoy. Sin día conocido, justo debajo
     *    de lo que tiene encima en la cuenta y por encima de lo que tiene debajo.
     *  - El tope es el mismo que el del historial normal (5000), no 300.
     *
     * Devuelve cuántas entradas nuevas entraron, o [DIFERIDO] (negativo) si con el heap crítico no se mezcló nada.
     */
    fun mezclarHistorial(ctx: Context, perfil: String, vids: List<ItemLista>, antesDeClaves: List<String> = emptyList()): Int {
        if (vids.isEmpty()) return 0
        // reproductor. La mezcla no es lo que llena la memoria, pero es la gota: con el heap crítico no se
        // mezcla y se devuelve DIFERIDO (no 0: 0 significa «nada nuevo»). Quien llama NO debe darlo por hecho:
        // ni avanzar anclas, vistos o contadores ni cerrar la sección; debe dejarla pendiente (parcial) para
        // la siguiente pasada. No se emite sync de una mezcla que no se hizo.
        if (sondaHeapCritico()) return DIFERIDO
        val prefs = prefs(ctx, perfil, "historial")
        val f = "mezclando el historial con la cuenta (${vids.size} de la cuenta)"
        VigiaMemoria.entrar(f)
        try {
            val nuevos = mezclarEn({ prefs.getString("lista", "[]") ?: "[]" }, { prefs.edit().putString("lista", it).apply() }, vids, antesDeClaves = antesDeClaves)
            if (nuevos == DIFERIDO) return DIFERIDO
            if (!desdeRemoto()) for (v in vids) {
                val id = idClaveLista(v.url)
                if (id.isNotBlank()) emitirSync(ctx, perfil, "historial", id, deItem(v))
            }
            return nuevos
        } finally { VigiaMemoria.salir(f) }
    }

    /**
     * Candado del historial guardado. Todo lo que lo lee y lo reescribe lo toma: la mezcla con la cuenta (en segundo plano)
     * y la app al apuntar lo que suena, guardar la posición o la duración, el directo, quitar una entrada o borrarlo todo
     * (en el hilo principal). Sin él, algo apuntado justo entre la comprobación de la mezcla y su escritura se perdía.
     */
    val CANDADO_HISTORIAL = Any()

    /**
     * La mezcla corre fuera del candado (son milisegundos con miles de entradas); solo la comprobación y la escritura van
     * dentro. Si el historial cambió entre la lectura y la escritura, se vuelve a mezclar sobre lo nuevo en vez de pisarlo.
     */
    internal fun mezclarEn(
        leer: () -> String,
        escribir: (String) -> Unit,
        vids: List<ItemLista>,
        ahora: () -> Long = System::currentTimeMillis,
        antesDeClaves: List<String> = emptyList()
    ): Int {
        repeat(3) {
            val texto = leer()
            val (salida, nuevos) = mezclar(texto, vids, ahora(), antesDeClaves)
            synchronized(CANDADO_HISTORIAL) {
                if (leer() == texto) {
                    if (salida != texto) escribir(salida)
                    return nuevos
                }
            }
        }
        // El historial cambió en los tres intentos. No se confirmó ninguna escritura.
        return DIFERIDO
    }

    /** La mezcla en sí, sin Android (texto del historial guardado → texto nuevo y cuántas entradas nuevas). */
    internal fun mezclar(texto: String, vids: List<ItemLista>, ahora: Long, antesDeClaves: List<String> = emptyList()): Pair<String, Int> {
        val previo = try { JSONArray(texto) } catch (_: Exception) { JSONArray() }
        // Capacidad de una vez: crecer el mapa por duplicados era justo la asignación que falló en el OOM.
        val existentes = LinkedHashMap<String, JSONObject>(maxOf(16, previo.length() * 2))
        val sueltas = ArrayList<JSONObject>()   // sin url: se conservan tal cual
        for (i in 0 until previo.length()) {
            val o = previo.optJSONObject(i) ?: continue
            val u = o.optString("url")
            if (u.isBlank()) { sueltas.add(o); continue }
            val clave = claveHistorial(u, o.optBoolean("esMusica", false))
            if (!existentes.containsKey(clave)) existentes[clave] = o
        }
        // Reparación: las horas que quedaron en el futuro vuelven a justo antes de ahora, en el mismo orden
        existentes.values.filter { it.optLong("hora", 0L) > ahora }.sortedByDescending { it.optLong("hora", 0L) }
            .forEachIndexed { i, o -> o.put("hora", ahora - (i + 1) * 1000L) }

        val horaAncla = antesDeClaves.firstNotNullOfOrNull { existentes[it]?.optLong("hora", 0L)?.takeIf { h -> h > 0L } }

        // Lo de la cuenta, en su orden (lo más reciente primero), sin repetidos
        class Paso(val o: JSONObject, val nuevo: Boolean, val v: ItemLista)
        val pasos = ArrayList<Paso>(vids.size)
        val vistos = HashSet<String>(maxOf(16, vids.size * 2))
        var nuevos = 0
        for (v in vids) {
            if (v.url.isBlank()) continue
            val clave = claveHistorial(v.url, v.esMusica)
            if (!vistos.add(clave)) continue
            val ant = existentes[clave]
            if (ant != null) {
                if (v.titulo.isNotBlank()) ant.put("titulo", v.titulo)
                if (!v.canal.isNullOrBlank()) ant.put("canal", v.canal)
                if (!v.miniaturaUrl.isNullOrBlank()) ant.put("miniatura", v.miniaturaUrl)
                if (ant.optLong("duracionSeg", 0L) <= 0L && v.duracionSeg > 0L) ant.put("duracionSeg", v.duracionSeg)
                if (v.esShortMarca && !ant.optBoolean("esMusica", false)) ant.put("esShort", true).put("esShortMarca", true)
                pasos.add(Paso(ant, false, v))
            } else {
                nuevos++
                val o = JSONObject().put("posMs", 0L).put("titulo", v.titulo).put("canal", v.canal ?: "").put("url", v.url)
                    .put("miniatura", v.miniaturaUrl ?: "").put("esMusica", v.esMusica).put("duracionSeg", v.duracionSeg)
                    .put("origenCuenta", true)
                if (v.vistoMs > 0L) o.put("vistoMs", v.vistoMs)
                if (v.esShortMarca) o.put("esShort", true).put("esShortMarca", true)
                existentes[clave] = o
                pasos.add(Paso(o, true, v))
            }
        }
        // Hora más alta de lo que la cuenta tiene DEBAJO de cada posición (solo lo que ya estaba: lo nuevo aún no tiene hora)
        val debajo = LongArray(pasos.size + 1); debajo[pasos.size] = Long.MIN_VALUE
        for (i in pasos.indices.reversed()) debajo[i] = maxOf(debajo[i + 1], if (pasos[i].nuevo) Long.MIN_VALUE else pasos[i].o.optLong("hora", 0L))
        var techo = if (horaAncla != null) minOf(ahora + 1, horaAncla) else ahora + 1   // hora de lo que tiene encima en la cuenta (cota exclusiva)
        fun inicioDia(t: Long): Long = java.util.Calendar.getInstance().apply {
            timeInMillis = t
            set(java.util.Calendar.HOUR_OF_DAY, 0); set(java.util.Calendar.MINUTE, 0)
            set(java.util.Calendar.SECOND, 0); set(java.util.Calendar.MILLISECOND, 0)
        }.timeInMillis
        for (i in pasos.indices) {
            val p = pasos[i]
            val visto = p.v.vistoMs
            if (!p.nuevo) {
                // Reparación: lo importado antes se sellaba con la hora de importación y salía «Hoy»
                // aunque se hubiera visto otro día. Si la cuenta dice el día real y la entrada nació
                // de la cuenta (sin fechaMs local o marcada origenCuenta), su hora pasa a ese día.
                // Lo reproducido en SOP (fechaMs local, sin marca) no se mueve: su hora es la real.
                val importada = p.o.optBoolean("origenCuenta", false) || p.o.optLong("fechaMs", 0L) <= 0L
                if (visto > 0L && importada && inicioDia(p.o.optLong("hora", 0L)) != inicioDia(visto)) {
                    val hora = minOf(techo - 1000L, inicioDia(visto) + 12L * 3600_000L)
                    p.o.put("hora", hora).put("vistoMs", visto).put("origenCuenta", true)
                    techo = minOf(techo, hora)
                } else {
                    if (visto > 0L && p.o.optLong("vistoMs", 0L) <= 0L) p.o.put("vistoMs", visto)
                    techo = minOf(techo, p.o.optLong("hora", 0L).takeIf { it > 0L } ?: techo)
                }
                continue
            }
            val bajo = debajo[i + 1]
            // Con día real de la cuenta, la hora cae dentro de ese día (mediodía hacia atrás según
            // el orden), nunca en «hoy» por el hecho de importarlo hoy. Sin día conocido, como antes:
            // justo debajo de lo que tiene encima en la cuenta y por encima de lo que tiene debajo.
            val hora = if (visto > 0L) {
                minOf(techo - 1000L, inicioDia(visto) + 12L * 3600_000L)
            } else if (bajo == Long.MIN_VALUE || bajo >= techo || techo - 1000L > bajo) techo - 1000L
            else bajo + maxOf(1L, (techo - bajo) / 2)
            p.o.put("hora", hora)
            techo = hora
        }
        val out = ArrayList<JSONObject>(existentes.size + sueltas.size)
        out.addAll(existentes.values); out.addAll(sueltas)
        out.sortByDescending { it.optLong("hora", 0L) }
        val arr = JSONArray(); out.take(MAX_HISTORIAL).forEach { arr.put(it) }
        return arr.toString() to nuevos
    }

    /** Repara entradas escritas por la sincronización de fondo de 1.6.x con el esquema equivocado ({"item":{...},"horaMs"}): pasan al plano. */
    fun repararHistorial(ctx: Context, perfil: String): Int = synchronized(CANDADO_HISTORIAL) { repararHistorialSinCandado(ctx, perfil) }

    private fun repararHistorialSinCandado(ctx: Context, perfil: String): Int {
        val prefs = prefs(ctx, perfil, "historial")
        val previo = try { org.json.JSONArray(prefs.getString("lista", "[]")) } catch (_: Exception) { return 0 }
        var arregladas = 0
        val vistos = HashSet<String>()
        val out = ArrayList<JSONObject>()
        for (i in 0 until previo.length()) {
            var o = previo.optJSONObject(i) ?: continue
            val dentro = o.optJSONObject("item")
            if (o.optString("url").isBlank() && dentro != null) {
                o = JSONObject().put("posMs", o.optLong("posMs", 0L)).put("titulo", dentro.optString("titulo")).put("canal", dentro.optString("canal"))
                    .put("url", dentro.optString("url")).put("miniatura", dentro.optString("miniatura")).put("esMusica", dentro.optBoolean("esMusica", false))
                    .put("duracionSeg", dentro.optLong("duracionSeg", 0L)).put("hora", o.optLong("horaMs", 0L))
                arregladas++
            }
            val u = o.optString("url")
            if (u.isNotBlank() && vistos.add(u)) out.add(o) else if (u.isNotBlank()) arregladas++
        }
        if (arregladas > 0) {
            out.sortByDescending { it.optLong("hora", 0L) }
            val arr = org.json.JSONArray(); out.forEach { arr.put(it) }
            prefs.edit().putString("lista", arr.toString()).apply()
        }
        return arregladas
    }

    fun deItem(i: ItemLista) = JSONObject().apply {
        put("titulo", i.titulo); put("canal", i.canal ?: ""); put("duracionSeg", i.duracionSeg)
        put("miniatura", i.miniaturaUrl ?: ""); put("url", i.url); put("esMusica", i.esMusica); put("avatar", i.avatarUrl ?: "")
        put("esShortMarca", i.esShortMarca); put("fechaMs", i.fechaMs); put("fechaTexto", i.fechaTexto ?: ""); put("vistoMs", i.vistoMs)
    }

    /** Lo importado de fuera a veces llega sin miniatura: para videos de YouTube se deduce del id (siempre existe). */
    private fun miniaturaDeUrl(url: String): String? {
        val id = Regex("""(?:[?&]v=|youtu\.be/|/shorts/)([A-Za-z0-9_-]{11})""").find(url)?.groupValues?.get(1) ?: return null
        return "https://i.ytimg.com/vi/$id/hqdefault.jpg"
    }

    fun aItem(o: JSONObject?): ItemLista? {
        o ?: return null
        val url = o.optString("url", "")
        if (url.isBlank()) return null
        return ItemLista(
            titulo = o.optString("titulo", ""), canal = o.optString("canal", "").takeIf { it.isNotBlank() },
            duracionSeg = o.optLong("duracionSeg", 0L), miniaturaUrl = o.optString("miniatura", "").takeIf { it.isNotBlank() } ?: miniaturaDeUrl(url),
            url = url, esMusica = o.optBoolean("esMusica", false), avatarUrl = o.optString("avatar", "").takeIf { it.isNotBlank() },
            fechaMs = o.optLong("fechaMs", 0L),
            fechaTexto = o.optString("fechaTexto", "").takeIf { it.isNotBlank() },
            esShortMarca = o.optBoolean("esShortMarca", false) || o.optBoolean("esShort", false) || url.contains("/shorts/"),
            vistoMs = o.optLong("vistoMs", 0L)
        )
    }

    // ---- Listas propias: {id, nombre, items[]} ----
    /** [tipo]: «musica», «video» o vacío (lista sin tipo guardado: se deduce de lo que contiene). */
    data class ListaSea(val id: String, val nombre: String, val items: List<ItemLista>, val tipo: String = "")

    const val TIPO_MUSICA = "musica"
    const val TIPO_VIDEO = "video"

    /** Tipo efectivo: el guardado o, en las listas viejas, el que sale de su contenido («» = vacía, «mixta» = de ambos). */
    fun tipoDe(l: ListaSea): String = when {
        l.tipo.isNotBlank() -> l.tipo
        l.items.isEmpty() -> ""
        l.items.all { it.esMusica } -> TIPO_MUSICA
        l.items.none { it.esMusica } -> TIPO_VIDEO
        else -> "mixta"
    }

    /** ¿Encaja esta lista con un elemento de música (true) o de video (false)? Las vacías y las mixtas encajan con todo. */
    fun cabe(l: ListaSea, esMusica: Boolean): Boolean {
        val t = tipoDe(l)
        return t == "" || t == "mixta" || t == (if (esMusica) TIPO_MUSICA else TIPO_VIDEO)
    }

    fun tipoDeItem(i: ItemLista) = if (i.esMusica) TIPO_MUSICA else TIPO_VIDEO

    fun listas(ctx: Context, perfil: String): List<ListaSea> = try {
        val a = JSONArray(prefs(ctx, perfil, LISTAS).getString("lista", "[]"))
        (0 until a.length()).mapNotNull { a.optJSONObject(it) }.map { o ->
            val its = o.optJSONArray("items") ?: JSONArray()
            ListaSea(o.optString("id"), o.optString("nombre"), (0 until its.length()).mapNotNull { aItem(its.optJSONObject(it)) }, o.optString("tipo", ""))
        }
    } catch (_: Exception) { emptyList() }

    fun guardarListas(ctx: Context, perfil: String, l: List<ListaSea>) {
        val previas = if (!desdeRemoto()) listas(ctx, perfil) else emptyList()
        val a = JSONArray()
        l.forEach { ls -> a.put(JSONObject().apply { put("id", ls.id); put("nombre", ls.nombre); put("tipo", ls.tipo); put("items", JSONArray().also { ja -> ls.items.forEach { ja.put(deItem(it)) } }) }) }
        prefs(ctx, perfil, LISTAS).edit().putString("lista", a.toString()).apply()
        if (!desdeRemoto()) {
            fun datosDe(ls: ListaSea) = JSONObject().apply {
                put("id", ls.id); put("nombre", ls.nombre); put("tipo", ls.tipo)
                put("items", JSONArray().also { ja -> ls.items.forEach { ja.put(deItem(it)) } })
            }
            val nuevosIds = l.map { it.id }.toSet()
            for (ls in l) if (ls.id.isNotBlank()) emitirSync(ctx, perfil, "listas", ls.id, datosDe(ls))
            for (ls in previas) if (ls.id.isNotBlank() && ls.id !in nuevosIds)
                emitirSync(ctx, perfil, "listas", ls.id, datosDe(ls), borrado = true)
        }
    }

    // ---- Listas propias: crear, renombrar, eliminar, añadir sin duplicar, uso reciente ----
    private fun usadas(ctx: Context, perfil: String): JSONObject =
        try { JSONObject(prefs(ctx, perfil, LISTAS).getString("usadas", "{}")) } catch (_: Exception) { JSONObject() }

    /** Marca una lista como la usada ahora (la hoja «Añadir a una lista» abre con la más reciente de primeras). */
    fun marcarUsada(ctx: Context, perfil: String, id: String) {
        prefs(ctx, perfil, LISTAS).edit().putString("usadas", usadas(ctx, perfil).put(id, System.currentTimeMillis()).toString()).apply()
    }

    fun usadaMs(ctx: Context, perfil: String, id: String): Long = usadas(ctx, perfil).optLong(id, 0L)

    /** Las listas del perfil, la usada hace menos tiempo primero (las nunca usadas, en su orden). */
    fun listasPorUso(ctx: Context, perfil: String): List<ListaSea> {
        val u = usadas(ctx, perfil)
        return listas(ctx, perfil).sortedByDescending { u.optLong(it.id, 0L) }
    }

    fun tiene(l: ListaSea, url: String): Boolean {
        val id = ShortsDetector.idVideo(url) ?: url
        return l.items.any { (ShortsDetector.idVideo(it.url) ?: it.url) == id }
    }

    fun crearLista(ctx: Context, perfil: String, nombre: String, primero: ItemLista? = null, tipo: String = ""): ListaSea = synchronized(CANDADO_LISTAS) {
        val nueva = ListaSea("lista_" + System.currentTimeMillis(), nombre.trim(), listOfNotNull(primero), tipo.ifBlank { primero?.let { tipoDeItem(it) } ?: "" })
        guardarListas(ctx, perfil, listas(ctx, perfil) + nueva)
        marcarUsada(ctx, perfil, nueva.id)
        nueva
    }

    fun renombrarLista(ctx: Context, perfil: String, id: String, nombre: String) = synchronized(CANDADO_LISTAS) {
        guardarListas(ctx, perfil, listas(ctx, perfil).map { if (it.id == id) it.copy(nombre = nombre.trim()) else it })
    }

    fun eliminarLista(ctx: Context, perfil: String, id: String) = synchronized(CANDADO_LISTAS) {
        guardarListas(ctx, perfil, listas(ctx, perfil).filter { it.id != id })
        prefs(ctx, perfil, LISTAS).edit().putString("usadas", usadas(ctx, perfil).apply { remove(id) }.toString()).apply()
    }

    /** Aviso de que una canción entró en una lista (perfil, lista, canción): lo usa «lista descargada que se mantiene sola». */
    @Volatile var alAgregarALista: ((String, String, ItemLista) -> Unit)? = null

    /** Añade al final sin duplicar. false = ya estaba (no se toca nada). */
    fun agregarALista(ctx: Context, perfil: String, id: String, item: ItemLista): Boolean {
        val agregado = synchronized(CANDADO_LISTAS) {
            val todas = listas(ctx, perfil)
            val l = todas.firstOrNull { it.id == id } ?: return false
            if (tiene(l, item.url)) return false
            // Una lista sin tipo y vacía toma el de su primer elemento; el tipo guardado se respeta
            val tipoNuevo = if (l.tipo.isBlank() && l.items.isEmpty()) tipoDeItem(item) else l.tipo
            guardarListas(ctx, perfil, todas.map { if (it.id == id) it.copy(items = it.items + item, tipo = tipoNuevo) else it })
            marcarUsada(ctx, perfil, id)
            true
        }
        if (agregado) {
            try { alAgregarALista?.invoke(perfil, id, item) } catch (_: Throwable) {}
        }
        return agregado
    }

    /** Añade o completa una lista por id (deduplica videos por URL/id y refresca los existentes). Devuelve cuántos videos nuevos entraron. */
    fun fusionarLista(ctx: Context, perfil: String, id: String, nombre: String, nuevos: List<ItemLista>): Int = synchronized(CANDADO_LISTAS) {
        val todas = listas(ctx, perfil).toMutableList()
        val i = todas.indexOfFirst { it.id == id }
        val previos = if (i >= 0) todas[i].items.toMutableList() else mutableListOf()
        val indicesPorId = HashMap<String, Int>(previos.size * 2)
        previos.forEachIndexed { idx, it ->
            val tid = idClaveLista(it.url)
            if (!indicesPorId.containsKey(tid)) indicesPorId[tid] = idx
        }

        var nuevosAgregados = 0
        var cambio = i < 0
        val nombreFinal = nombre.ifBlank { if (i >= 0) todas[i].nombre else "Lista" }
        if (i >= 0 && todas[i].nombre != nombreFinal) cambio = true
        nuevos.forEach { nuevo ->
            val tid = idClaveLista(nuevo.url)
            val idx = indicesPorId[tid]
            if (idx != null) {
                val (act, _) = actualizarExistente(previos[idx], nuevo)
                if (act != previos[idx]) { previos[idx] = act; cambio = true }
            } else {
                previos.add(nuevo)
                indicesPorId[tid] = previos.size - 1
                nuevosAgregados++
                cambio = true
            }
        }
        if (cambio) {
            val fusion = ListaSea(id, nombreFinal, previos, if (i >= 0) todas[i].tipo else "")
            if (i >= 0) todas[i] = fusion else todas.add(fusion)
            guardarListas(ctx, perfil, todas)
        }
        nuevosAgregados
    }

    /** Actualiza las marcas de Shorts en el historial con una sola lectura y una sola escritura al final. */
    fun actualizarShortsEnHistorial(ctx: Context, perfil: String, esShortPorId: (String) -> Boolean?): Boolean = synchronized(CANDADO_HISTORIAL) {
        val prefs = prefs(ctx, perfil, "historial")
        val arr = try { JSONArray(prefs.getString("lista", "[]")) } catch (_: Exception) { return false }
        var cambio = false
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            if (o.optBoolean("esMusica", false)) continue
            val u = o.optString("url", "")
            val vid = ShortsDetector.idVideo(u) ?: continue
            val esShort = esShortPorId(vid) ?: continue
            val previo = o.optBoolean("esShort", false) || o.optBoolean("esShortMarca", false)
            if (previo != esShort) {
                o.put("esShort", esShort)
                o.put("esShortMarca", esShort)
                cambio = true
            }
        }
        if (cambio) prefs.edit().putString("lista", arr.toString()).apply()
        cambio
    }

    /** Actualiza las marcas de Shorts en una lista plana (Me gusta / Ver más tarde) con una lectura y una escritura al final. */
    fun actualizarShortsEnListaPlana(ctx: Context, perfil: String, base: String, esShortPorId: (String) -> Boolean?): Boolean = synchronized(CANDADO_PLANAS) {
        val actual = leer(ctx, perfil, base)
        if (actual.isEmpty()) return false
        var cambio = false
        val nueva = actual.map { item ->
            if (item.esMusica) item
            else {
                val vid = ShortsDetector.idVideo(item.url)
                val esShort = vid?.let(esShortPorId)
                if (esShort != null && item.esShortMarca != esShort) {
                    cambio = true
                    item.copy(esShortMarca = esShort)
                } else item
            }
        }
        if (cambio) guardar(ctx, perfil, base, nueva)
        cambio
    }

    /** Actualiza las marcas de Shorts en todas las listas propias con una lectura y una escritura al final. */
    fun actualizarShortsEnListasPropias(ctx: Context, perfil: String, esShortPorId: (String) -> Boolean?): Boolean = synchronized(CANDADO_LISTAS) {
        val actual = listas(ctx, perfil)
        if (actual.isEmpty()) return false
        var cambio = false
        val nueva = actual.map { ls ->
            var cambioLista = false
            val items = ls.items.map { item ->
                if (item.esMusica) item
                else {
                    val vid = ShortsDetector.idVideo(item.url)
                    val esShort = vid?.let(esShortPorId)
                    if (esShort != null && item.esShortMarca != esShort) {
                        cambioLista = true
                        cambio = true
                        item.copy(esShortMarca = esShort)
                    } else item
                }
            }
            if (cambioLista) ls.copy(items = items) else ls
        }
        if (cambio) guardarListas(ctx, perfil, nueva)
        cambio
    }
}
