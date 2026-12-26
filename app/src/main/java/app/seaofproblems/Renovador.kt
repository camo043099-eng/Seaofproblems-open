package app.seaofproblems

import java.util.concurrent.ConcurrentHashMap

/**
 * E-038: una dirección de la fuente que deja de valer a mitad de un video (HTTP 403 o 410: caducó, o la fuente ya no la
 * acepta) se cambia por una fresca sin parar lo que suena.
 *
 * La TV apunta aquí cada dirección que resuelve: las pistas del DASH propio y del progresivo (con su video e itag) y las listas
 * de cada variante HLS (con su video y su variante; los segmentos se apuntan al leer la lista, por su posición). Cuando un
 * pedido de datos falla con 403/410, [app.seaofproblems.data.FuenteRenovable] pide aquí la misma pista o el mismo segmento
 * recién resueltos y repite el pedido en el mismo punto, en el hilo de carga, mientras el búfer sigue sonando: sin pausa si la
 * fresca llega antes de que el búfer se acabe. Lo que ya se pidió con la dirección vieja sigue llegando a la nueva.
 *
 * Una renovación por video (y por variante HLS) cada [ENTRE_MS] como mucho: si la fresca también falla, el error sigue su
 * camino (la TV pide todo de nuevo una vez y, si no, cambia de ruta). Sin clases de Android, para poder probarlo.
 *
 * Renovación anticipada (SOP, 2026-12-24, pegue en la caja al segundo 59): la dirección caduca hacia el minuto y el
 * 403 llega con el búfer ya corto. En vez de esperar el corte, a los [ANTICIPADA_MS] del primer pedido del video (y cada
 * [ANTICIPADA_MS] después) se piden las direcciones frescas y quedan como reemplazo: el siguiente pedido ya sale con la
 * fresca, sin corte audible. Si aun así llega un 403, la renovación de siempre sigue disponible.
 */
object Renovador {
    const val ENTRE_MS = 60_000L
    /** A cuántos ms del primer pedido (y de cada renovación anticipada) se renueva antes de que caduque. */
    const val ANTICIPADA_MS = 50_000L
    /** La prueba del vigía: a cuántos ms del primer pedido del video se da su dirección por caducada. */
    const val PRUEBA_A_LOS_MS = 20_000L
    private const val TOPE = 6000

    private class Origen(val video: String, val itag: Int)
    /** Una lista de variante HLS ([indice] -1), su segmento de inicio (-2) o un segmento (su posición en la lista). */
    private class OrigenHls(val video: String, val variante: String, val indice: Int)

    private val origenes = ConcurrentHashMap<String, Origen>()      // clave de la dirección → su video e itag
    private val origenesHls = ConcurrentHashMap<String, OrigenHls>()
    private val reemplazos = ConcurrentHashMap<String, String>()    // clave de la dirección vieja → la dirección fresca
    private val ultima = ConcurrentHashMap<String, Long>()          // video (o video|variante) → cuándo se renovó
    private val primerPedido = ConcurrentHashMap<String, Long>()    // video → su primer pedido (para la prueba)
    private val ultimaAnticipada = ConcurrentHashMap<String, Long>() // video → su última renovación anticipada
    private val cerrojos = ConcurrentHashMap<String, Any>()

    /** Quién trae las direcciones frescas de un video: itag → dirección. Lo pone la TV ([TvFlujo]). */
    @Volatile var proveedor: ((String) -> Map<Int, String>)? = null
    /** Quién trae las listas HLS frescas de un video: variante → dirección de su lista. Lo pone la TV. */
    @Volatile var proveedorHls: ((String) -> Map<String, String>?)? = null
    /** Quién baja el texto de una lista HLS. Lo pone la TV. */
    @Volatile var leer: ((String) -> String?)? = null

    /** Aviso de cada renovación (video, si salió bien, si fue la prueba del vigía), para el vigía. Llega en el hilo de carga. */
    @Volatile var alRenovar: ((String, Boolean, Boolean) -> Unit)? = null

    /** La prueba del vigía («Probar el cambio de dirección»): el próximo video da su dirección por caducada una vez. */
    @Volatile var pruebaArmada = false
    @Volatile private var pruebaEnCurso = false

    /** Reloj (para las pruebas). */
    @Volatile var ahora: () -> Long = { System.currentTimeMillis() }

    /** La misma dirección con cualquier orden de parámetros y sin los que cambian en cada pedido. */
    fun clave(url: String): String {
        val q = url.indexOf('?')
        if (q < 0) return url
        val params = url.substring(q + 1).split('&')
            .filter { it.isNotEmpty() && it.substringBefore('=') !in VARIABLES }
            .sorted()
        return url.substring(0, q) + "?" + params.joinToString("&")
    }
    private val VARIABLES = setOf("range", "rn", "rbuf")

    private fun recortar() { if (origenes.size + origenesHls.size > TOPE) { origenes.clear(); origenesHls.clear(); reemplazos.clear() } }

    fun apuntar(video: String, pistas: Iterable<Pair<String, Int>>) {
        if (video.isBlank()) return
        recortar()
        for ((url, itag) in pistas) if (url.startsWith("http") && itag > 0) origenes[clave(url)] = Origen(video, itag)
    }

    /** Las listas de las variantes HLS de un video: (dirección de la lista, variante). */
    fun apuntarHls(video: String, listas: Iterable<Pair<String, String>>) {
        if (video.isBlank()) return
        recortar()
        for ((url, variante) in listas) if (url.startsWith("http")) origenesHls[clave(url)] = OrigenHls(video, variante, -1)
    }

    fun conoce(url: String): Boolean = clave(url).let { origenes.containsKey(it) || origenesHls.containsKey(it) }

    /** Si [url] es la lista de una variante HLS apuntada: hay que leerla para apuntar sus segmentos. */
    fun esListaHls(url: String): Boolean = origenesHls[clave(url)]?.indice == -1

    /** El texto de una lista de variante recién leída: sus segmentos quedan apuntados por posición. */
    fun alLeerListaHls(url: String, texto: String) {
        val o = origenesHls[clave(url)] ?: return
        val (inicio, segs) = segmentos(texto, url)
        inicio?.let { origenesHls[clave(it)] = OrigenHls(o.video, o.variante, -2) }
        segs.forEachIndexed { i, s -> origenesHls[clave(s)] = OrigenHls(o.video, o.variante, i) }
    }

    /** El segmento de inicio (EXT-X-MAP) y los segmentos de una lista, con su dirección completa. */
    fun segmentos(texto: String, base: String): Pair<String?, List<String>> {
        var inicio: String? = null
        val segs = ArrayList<String>()
        for (l0 in texto.lineSequence()) {
            val l = l0.trim()
            if (l.isEmpty()) continue
            if (l.startsWith("#EXT-X-MAP:")) Regex("URI=\"([^\"]+)\"").find(l)?.let { inicio = completa(base, it.groupValues[1]) }
            else if (!l.startsWith("#")) segs += completa(base, l)
        }
        return inicio to segs
    }

    private fun completa(base: String, u: String): String =
        if (u.startsWith("http")) u else try { java.net.URI(base).resolve(u).toString() } catch (_: Exception) { u }

    /** La dirección que hay que pedir: la fresca si esta ya se renovó, o la misma. */
    fun actual(url: String): String = reemplazos[clave(url)] ?: url

    /**
     * Renovación anticipada: si [url] es de un video apuntado y ya pasaron [ANTICIPADA_MS] desde su primer pedido (o desde
     * la última renovación anticipada), trae las direcciones frescas y las deja como reemplazo, sin esperar el 403. Devuelve
     * la dirección que hay que pedir. Hace red: solo desde el hilo de carga, como [renovar]. Si algo falla, devuelve la de
     * siempre y el 403, si llega, sigue su camino de siempre.
     */
    fun anticipada(url: String): String {
        val k = clave(url)
        val video = origenes[k]?.video ?: origenesHls[k]?.video ?: return actual(url)
        val t = ahora()
        val primero = primerPedido.getOrPut(video) { t }
        val desde = maxOf(primero, ultimaAnticipada[video] ?: primero)
        if (t - desde < ANTICIPADA_MS) return actual(url)
        // En segundo plano: el pedido de ahora sale ya con la dirección vigente y la fresca queda para el siguiente.
        // Hacerlo en el hilo de carga frenaba la reproducción (visto en la caja y en el POCO, 2026-12-24).
        val antes = ultimaAnticipada[video]
        if (antes == null || t - antes >= ANTICIPADA_MS) {
            if (antes != null && !ultimaAnticipada.replace(video, antes, t)) return actual(url)
            if (antes == null && ultimaAnticipada.putIfAbsent(video, t) != null) return actual(url)
            Thread {
                synchronized(cerrojos.getOrPut(video) { Any() }) {
                    val frescas = try { proveedor?.invoke(video) } catch (_: Throwable) { null }
                    if (!frescas.isNullOrEmpty()) {
                        for ((kk, oo) in origenes) if (oo.video == video) frescas[oo.itag]?.let { reemplazos[kk] = it }
                        apuntar(video, frescas.map { it.value to it.key })
                        alRenovar?.invoke(video, true, false)
                    }
                    val listas = try { proveedorHls?.invoke(video) } catch (_: Throwable) { null }
                    if (!listas.isNullOrEmpty()) {
                        for ((kk, oo) in origenesHls) if (oo.video == video && oo.indice == -1) listas[oo.variante]?.let { reemplazos[kk] = it }
                        apuntarHls(video, listas.map { it.value to it.key })
                    }
                }
            }.apply { isDaemon = true; name = "renovacion-anticipada" }.start()
        }
        return actual(url)
    }

    /**
     * La prueba del vigía: si está armada y [url] es de un video apuntado que lleva [PRUEBA_A_LOS_MS] pidiendo, devuelve true
     * una sola vez (ese pedido se da por rechazado con 403 sin salir a la red) y se desarma.
     */
    fun tocaPrueba(url: String): Boolean {
        val k = clave(url)
        val video = origenes[k]?.video ?: origenesHls[k]?.video ?: return false
        val t = ahora()
        val primero = primerPedido.getOrPut(video) { t }
        if (!pruebaArmada || t - primero < PRUEBA_A_LOS_MS) return false
        synchronized(this) { if (!pruebaArmada) return false; pruebaArmada = false; pruebaEnCurso = true }
        return true
    }

    /**
     * La dirección [url] dio 403/410: devuelve una fresca, o null si no es de un video apuntado, si ya se renovó hace poco o
     * si la fuente no la trae. Hace red: solo desde el hilo de carga.
     */
    fun renovar(url: String): String? {
        val k = clave(url)
        val prueba = pruebaEnCurso.also { pruebaEnCurso = false }
        origenes[k]?.let { return renovarPista(k, url, it, prueba) }
        origenesHls[k]?.let { return renovarHls(k, url, it, prueba) }
        return null
    }

    private fun puede(clave: String): Boolean {
        val t = ahora()
        val antes = ultima[clave]
        if (antes != null && t - antes < ENTRE_MS) return false
        ultima[clave] = t
        return true
    }

    private fun renovarPista(k: String, url: String, o: Origen, prueba: Boolean): String? {
        return synchronized(cerrojos.getOrPut(o.video) { Any() }) {
            // Otro hilo (el audio y el video cargan a la vez) puede haberla renovado mientras se esperaba
            reemplazos[k]?.let { if (it != url) return it }
            if (!puede(o.video)) return null
            val frescas = try { proveedor?.invoke(o.video) } catch (_: Throwable) { null }
            val nueva = frescas?.get(o.itag)
            if (frescas == null || nueva == null) { alRenovar?.invoke(o.video, false, prueba); return null }
            // Todas las pistas de ese video pasan a su dirección fresca (la vieja y las que ya se habían renovado)
            for ((kk, oo) in origenes) if (oo.video == o.video) frescas[oo.itag]?.let { reemplazos[kk] = it }
            apuntar(o.video, frescas.map { it.value to it.key })
            alRenovar?.invoke(o.video, true, prueba)
            nueva
        }
    }

    private fun renovarHls(k: String, url: String, o: OrigenHls, prueba: Boolean): String? {
        return synchronized(cerrojos.getOrPut(o.video) { Any() }) {
            reemplazos[k]?.let { if (it != url) return it }
            if (!puede(o.video + "|" + o.variante)) return null
            val listas = try { proveedorHls?.invoke(o.video) } catch (_: Throwable) { null }
            val lista = listas?.get(o.variante)
            val texto = lista?.let { try { leer?.invoke(it) } catch (_: Throwable) { null } }
            if (listas == null || lista == null || texto == null) { alRenovar?.invoke(o.video, false, prueba); return null }
            val (inicio, segs) = segmentos(texto, lista)
            fun fresca(indice: Int): String? = when (indice) { -1 -> lista; -2 -> inicio; else -> segs.getOrNull(indice) }
            // La lista y los segmentos de esa variante pasan a los frescos; las listas de las otras variantes, también
            for ((kk, oo) in origenesHls) if (oo.video == o.video) {
                val n = if (oo.variante == o.variante) fresca(oo.indice) else if (oo.indice == -1) listas[oo.variante] else null
                if (n != null) reemplazos[kk] = n
            }
            apuntarHls(o.video, listas.map { it.value to it.key })
            alLeerListaHls(lista, texto)
            val nueva = fresca(o.indice)
            alRenovar?.invoke(o.video, nueva != null, prueba)
            nueva
        }
    }

    /**
     * Abre [url] con [abre]; si falla con 403/410 ([codigo] lee el código HTTP del error) y hay una dirección fresca de la
     * misma pista, cierra lo abierto a medias y abre la fresca, una vez. Cualquier otro fallo sigue su camino.
     */
    fun <T> abrir(url: String, abre: (String) -> T, cierra: () -> Unit, codigo: (Throwable) -> Int?): T =
        try { abre(url) } catch (e: Throwable) {
            val c = codigo(e)
            if (c != 403 && c != 410) throw e
            val nueva = renovar(url) ?: throw e
            cierra()
            abre(nueva)
        }

    /** Para las pruebas. */
    fun olvidarTodo() {
        origenes.clear(); origenesHls.clear(); reemplazos.clear(); ultima.clear(); primerPedido.clear(); ultimaAnticipada.clear(); cerrojos.clear()
        pruebaArmada = false; pruebaEnCurso = false
    }
}
