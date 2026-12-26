package app.seaofproblems

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.LinearLayout
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Vigía de la TV nueva (T1): lo que pasa dentro de la página de la interfaz web, que los vigías de siempre no ven
 * (corre en otro proceso, el del WebView). Lo alimenta [TvActivity] con lo que manda el script de SOP y con lo que
 * ve la propia actividad (dominios cortados, caídas de la página, memoria del aparato).
 *
 *  · Cuadros de la página: el script cuenta cada refresco de pantalla del segundo que sigue a una tecla (no solo los que
 *    dibujan algo, como el medidor de la TV vieja), así que sus porcentajes no se comparan con los de la P1; el peor
 *    cuadro sí. Los de más de 300 ms se guardan con la pantalla y la tecla, para saber dónde caen.
 *  · Se ve con la tecla Menú o Info del control dentro de la TV nueva, y en Ajustes → Acerca de → «Cuadros lentos al
 *    navegar» de la TV de siempre. Solo guarda nombres de pantalla internos, hosts y títulos de lo atrapado.
 */
object VigiaTvNueva {
    private const val MAX_LARGOS = 30
    private const val MAX_ATRAPADOS = 10
    private const val MAX_ARRANQUES = 8
    private const val MAX_CAIDAS = 10
    private const val MAX_HOSTS = 40
    private const val MAX_REPRODUCCIONES = 12
    private const val MAX_INICIOS = 8
    private const val MAX_ESCALAS = 16
    private val es = Locale("es")
    private val lock = Any()
    private val principal by lazy { Handler(Looper.getMainLooper()) }
    @Volatile private var guardadoPendiente = false
    private var cargado = false
    private var ctxApp: Context? = null

    private var desde = 0L
    private var n = 0L; private var lentos = 0L; private var tirones = 0L; private var congelados = 0L
    private var suma = 0.0; private var peor = 0
    // E-020: el vigía del cuerpo de la página (llamadas, nodos revisados, ms en total y su peor llamada)
    private var vigLlamadas = 0L; private var vigNodos = 0L; private var vigMs = 0.0; private var vigPeor = 0.0
    private var largos = JSONArray()
    private var atrapados = 0L; private var escapados = 0L; private var sonido = 0L
    private var cortosBloqueados = 0L
    private var ultimosCortosBloqueados = JSONArray()
    private var ultimosAtrapados = JSONArray()
    private var arranques = JSONArray()
    private var caidas = JSONArray()
    private val cortados = LinkedHashMap<String, Int>()
    private var memMinMb = 0L; private var memBajaSeg = 0L; private var presion = 0L
    private var reproducciones = JSONArray()
    private var inicios = JSONArray()
    private var pintados = JSONObject()
    private var techo = ""   // T4: hasta dónde llega el aparato con cada códec
    private var escalas = JSONArray()
    private var velosCuenta = JSONArray()

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences("vigia_tv_nueva", Context.MODE_PRIVATE)

    fun cargar(ctx: Context) = synchronized(lock) {
        if (cargado) return@synchronized
        cargado = true
        ctxApp = ctx.applicationContext
        val j = try { prefs(ctx).getString("registro", null)?.let { JSONObject(it) } } catch (_: Throwable) { null }
        if (j == null) { desde = System.currentTimeMillis(); return@synchronized }
        desde = j.optLong("desde", System.currentTimeMillis())
        n = j.optLong("n"); lentos = j.optLong("l"); tirones = j.optLong("ti"); congelados = j.optLong("c")
        suma = j.optDouble("s", 0.0); peor = j.optInt("p")
        vigLlamadas = j.optLong("vl"); vigNodos = j.optLong("vn"); vigMs = j.optDouble("vm", 0.0); vigPeor = j.optDouble("vp", 0.0)
        largos = j.optJSONArray("largos") ?: JSONArray()
        atrapados = j.optLong("at"); escapados = j.optLong("es"); sonido = j.optLong("so")
        cortosBloqueados = j.optLong("cb"); ultimosCortosBloqueados = j.optJSONArray("ucb") ?: JSONArray()
        ultimosAtrapados = j.optJSONArray("ua") ?: JSONArray()
        arranques = j.optJSONArray("arr") ?: JSONArray()
        caidas = j.optJSONArray("caidas") ?: JSONArray()
        j.optJSONObject("cortados")?.let { o -> for (k in o.keys()) cortados[k] = o.optInt(k) }
        memMinMb = j.optLong("memMin"); memBajaSeg = j.optLong("memBaja"); presion = j.optLong("presion")
        reproducciones = j.optJSONArray("repro") ?: JSONArray()
        inicios = j.optJSONArray("inicios") ?: JSONArray()
        pintados = j.optJSONObject("pintados") ?: JSONObject()
        techo = j.optString("techo")
        escalas = j.optJSONArray("escalas") ?: JSONArray()
        velosCuenta = j.optJSONArray("velosCuenta") ?: JSONArray()
    }

    private fun guardarLuego() {
        if (guardadoPendiente) return
        guardadoPendiente = true
        principal.postDelayed({ guardadoPendiente = false; guardar() }, 3000)
    }

    private fun guardar() {
        val ctx = ctxApp ?: return
        val texto = synchronized(lock) {
            JSONObject().apply {
                put("desde", desde)
                put("n", n); put("l", lentos); put("ti", tirones); put("c", congelados); put("s", suma); put("p", peor)
                put("vl", vigLlamadas); put("vn", vigNodos); put("vm", vigMs); put("vp", vigPeor)
                put("largos", largos)
                put("at", atrapados); put("es", escapados); put("so", sonido); put("ua", ultimosAtrapados)
                put("cb", cortosBloqueados); put("ucb", ultimosCortosBloqueados)
                put("arr", arranques); put("caidas", caidas)
                put("cortados", JSONObject().apply { for ((k, v) in cortados) put(k, v) })
                put("memMin", memMinMb); put("memBaja", memBajaSeg); put("presion", presion)
                put("repro", reproducciones)
                put("inicios", inicios); put("pintados", pintados)
                put("techo", techo)
                put("escalas", escalas)
                put("velosCuenta", velosCuenta)
            }.toString()
        }
        prefs(ctx).edit().putString("registro", texto).apply()
    }

    /** Guarda ya (al salir de la actividad). */
    fun guardarYa() { principal.removeCallbacksAndMessages(null); guardadoPendiente = false; guardar() }

    private fun recortar(a: JSONArray, max: Int): JSONArray {
        if (a.length() <= max) return a
        val b = JSONArray()
        for (i in a.length() - max until a.length()) b.put(a.get(i))
        return b
    }

    // ---------- lo que llega del script ----------

    fun alCuadros(o: JSONObject) {
        synchronized(lock) {
            n += o.optLong("n"); lentos += o.optLong("lentos"); tirones += o.optLong("tirones"); congelados += o.optLong("congelados")
            suma += o.optDouble("suma", 0.0)
            peor = maxOf(peor, o.optInt("peor"))
            vigLlamadas += o.optLong("vigLlamadas"); vigNodos += o.optLong("vigNodos"); vigMs += o.optDouble("vigMs", 0.0)
            vigPeor = maxOf(vigPeor, o.optDouble("vigPeor", 0.0))
            o.optJSONArray("largos")?.let { l ->
                for (i in 0 until l.length()) l.optJSONObject(i)?.let { e -> largos.put(e.put("h", System.currentTimeMillis())) }
                largos = recortar(largos, MAX_LARGOS)
            }
        }
        guardarLuego()
    }

    /** [desde]: «tarjeta» si se abrió desde una tarjeta; «fuera» si la orden llegó sin tarjeta enfocada (p. ej. la entrada Shorts del riel). */
    fun alAtrapado(tipo: String, titulo: String, id: String, desde: String = "", origen: String = "") {
        synchronized(lock) {
            atrapados++
            ultimosAtrapados.put(JSONObject().put("h", System.currentTimeMillis()).put("tipo", tipo).put("titulo", titulo).put("id", id).put("desde", desde)
                .apply { if (origen.isNotBlank()) put("origen", origen) })
            ultimosAtrapados = recortar(ultimosAtrapados, MAX_ATRAPADOS)
        }
        guardarLuego()
    }

    /** Completa el título del último atrapado con ese id si llegó sin él. Devuelve si cambió algo. */
    fun retitular(id: String, titulo: String): Boolean {
        val cambio = synchronized(lock) {
            val e = (ultimosAtrapados.length() - 1 downTo 0).mapNotNull { ultimosAtrapados.optJSONObject(it) }.firstOrNull { it.optString("id") == id }
            if (e != null && e.optString("titulo").isBlank()) { e.put("titulo", titulo); true } else false
        }
        if (cambio) guardarLuego()
        return cambio
    }

    /** Pieza C: orden de abrir Short sin OK reciente (por foco/vista previa), bloqueada y anotada con su camino. */
    fun alCortoBloqueado(camino: String, id: String, desde: String, donde: String) {
        synchronized(lock) {
            cortosBloqueados++
            ultimosCortosBloqueados.put(JSONObject().put("h", System.currentTimeMillis()).put("camino", camino)
                .put("id", id).put("desde", desde).put("donde", donde))
            ultimosCortosBloqueados = recortar(ultimosCortosBloqueados, MAX_ATRAPADOS)
        }
        guardarLuego()
    }

    fun alSonido(escapado: Boolean) {
        synchronized(lock) { if (escapado) escapados++ else sonido++ }
        guardarLuego()
    }

    /** Un arranque de la interfaz: cuándo estuvo lista y, a los 20 s, qué enganches encontró. */
    fun alArranque(o: JSONObject) {
        synchronized(lock) {
            arranques.put(o.put("h", System.currentTimeMillis()))
            arranques = recortar(arranques, MAX_ARRANQUES)
        }
        guardarLuego()
    }

    /** E-020: cómo venían los interruptores de animación de la interfaz en el último arranque. No se borra con «Borrar registro». */
    @Volatile private var animTraidas = "?"

    fun completarArranque(enganches: JSONObject) {
        enganches.optString("animTraidas").takeIf { it.isNotBlank() }?.let { animTraidas = it }
        synchronized(lock) {
            val ult = arranques.optJSONObject(arranques.length() - 1) ?: return@synchronized
            ult.put("enganches", enganches)
        }
        guardarLuego()
    }

    /** Pieza Z: escala medida en cada «interfaz lista» y aviso de sesión activa / cambio de cuenta. */
    fun alEscala(evento: String, webScale: Float, iw: Int, cw: Int, vvs: Double, dpr: Double, fisico: Int, fisicoWeb: Int, fs: String, nota: String = "") {
        synchronized(lock) {
            escalas.put(JSONObject().apply {
                put("h", System.currentTimeMillis())
                put("ev", evento)
                put("ws", String.format(Locale.US, "%.2f", webScale))
                put("iw", iw)
                put("cw", cw)
                put("vvs", if (vvs >= 0) String.format(Locale.US, "%.2f", vvs) else "?")
                put("dpr", String.format(Locale.US, "%.2f", dpr))
                put("fp", fisicoWeb)
                put("fw", fisico)
                if (fs.isNotBlank()) put("fs", fs)
                if (nota.isNotBlank()) put("nota", nota)
            })
            escalas = recortar(escalas, MAX_ESCALAS)
        }
        guardarLuego()
    }

    /** Pieza I: velo animado de SOP al abrir o cambiar cuenta; anota duración o si salió por tiempo límite. */
    fun alVeloCuenta(motivo: String, ms: Long, porTiempo: Boolean) {
        synchronized(lock) {
            velosCuenta.put(JSONObject().put("h", System.currentTimeMillis()).put("m", motivo).put("ms", ms).put("t", porTiempo))
            velosCuenta = recortar(velosCuenta, MAX_ESCALAS)
        }
        guardarLuego()
    }

    // ---------- lo que ve la actividad ----------

    /**
     * Los servidores de video y de sondeo cambian de nombre en cada petición (rr3---sn-….googlevideo.com,
     * <uuid>-panelresearch.googlevideo.com): sin agruparlos llenaban la lista y lo nuevo caía en «otros» (2026-12-07).
     */
    private fun agrupar(host: String): String = when {
        host.endsWith("-panelresearch.googlevideo.com") -> "*-panelresearch.googlevideo.com"
        host.startsWith("rr") && host.contains("---sn-") && host.endsWith(".googlevideo.com") -> "rr*---sn-*.googlevideo.com"
        else -> host
    }

    /** Una petición cortada por la lista cerrada (llega desde los hilos del WebView). */
    fun alCortado(hostCortado: String) {
        val host = agrupar(hostCortado)
        synchronized(lock) {
            val actual = cortados[host]
            if (actual != null) cortados[host] = actual + 1
            else if (cortados.size < MAX_HOSTS) cortados[host] = 1
            else cortados["otros"] = (cortados["otros"] ?: 0) + 1
        }
        principal.post { guardarLuego() }
    }

    fun alCaida(motivo: String) {
        synchronized(lock) {
            caidas.put(JSONObject().put("h", System.currentTimeMillis()).put("m", motivo))
            caidas = recortar(caidas, MAX_CAIDAS)
        }
        guardarYa()
    }

    fun alMemoria(libreMb: Long, baja: Boolean, segundos: Long) {
        synchronized(lock) {
            if (memMinMb == 0L || libreMb < memMinMb) memMinMb = libreMb
            if (baja) memBajaSeg += segundos
        }
        guardarLuego()
    }

    fun alPresion() { synchronized(lock) { presion++ }; guardarLuego() }

    // ---------- el reproductor de TV (T3) ----------

    /** Una reproducción que empieza. [k] la identifica para ir completándola con [alReproductor]. */
    fun alReproduccion(k: Long, tipo: String, titulo: String, id: String) {
        synchronized(lock) {
            reproducciones.put(JSONObject().put("k", k).put("h", System.currentTimeMillis()).put("tipo", tipo).put("titulo", titulo).put("id", id))
            reproducciones = recortar(reproducciones, MAX_REPRODUCCIONES)
        }
        guardarLuego()
    }

    /** Completa la reproducción [k]: ruta, ms hasta sonar, altura, cambios de ruta, esperas largas, cortes, error. */
    fun alReproductor(k: Long, campos: Map<String, Any>) {
        synchronized(lock) {
            val e = (reproducciones.length() - 1 downTo 0).mapNotNull { reproducciones.optJSONObject(it) }.firstOrNull { it.optLong("k") == k }
                ?: return@synchronized
            for ((c, v) in campos) e.put(c, v)
        }
        guardarLuego()
    }

    /** T4: hasta dónde llega el aparato con cada códec (TvTecho.resumen), para comparar con lo que sale en el menú de calidad. */
    fun alTecho(resumen: String) {
        synchronized(lock) { if (techo == resumen) return; techo = resumen }
        guardarLuego()
    }

    // ---------- el Inicio de SOP (T6a) ----------

    /** Una vez armado el Inicio: de dónde salió, cuántos estantes y mosaicos, cuánto tardó y si había algo guardado. */
    fun alInicioArmado(fuente: String, estantes: Int, mosaicos: Int, ms: Long, habia: Boolean, nota: String) {
        synchronized(lock) {
            inicios.put(JSONObject().put("h", System.currentTimeMillis()).put("f", fuente).put("e", estantes).put("m", mosaicos)
                .put("ms", ms).put("habia", habia).put("nota", nota))
            inicios = recortar(inicios, MAX_INICIOS)
        }
        guardarLuego()
    }

    /** Lo que pintó la página al pedir el Inicio: estantes de SOP (y de cuándo eran), la espera o el fallo. */
    fun alInicioPintado(como: String, estantes: Int, fuente: String, hora: Long) {
        synchronized(lock) {
            pintados.put(como, pintados.optInt(como) + 1)
            if (como != "quieto") pintados.put("ultimo", JSONObject().put("h", System.currentTimeMillis()).put("como", como).put("e", estantes).put("f", fuente).put("de", hora))
        }
        guardarLuego()
    }

    /** E-040: doble OK en la casita del riel (con cuenta en la interfaz, el refresco lo hace ella). */
    fun alRefrescoInicio(cuenta: Boolean) {
        synchronized(lock) { val k = if (cuenta) "refrescoCuenta" else "refresco"; pintados.put(k, pintados.optInt(k) + 1) }
        guardarLuego()
    }

    // ---------- pantalla ----------

    private fun pct(a: Long, b: Long) = if (b == 0L) "0 %" else String.format(es, "%.1f %%", a * 100.0 / b)

    fun valor(): String = synchronized(lock) {
        if (n == 0L && atrapados == 0L) "Sin datos aún" else "Peor cuadro $peor ms · ${atrapados} atrapados"
    }

    // ---------- E-020: «Enviar medición» (por el canal del reportero, sin fotos) ----------
    /** Compilación del A/B: «A» = línea base (claude/fluidez-tv-medicion), «B» = vigía agrupado (claude/fluidez-tv-vigia), «C» = sin `:has` (claude/fluidez-tv-has), «D» = C sin animaciones (claude/fluidez-tv-anim), «E» = C con los movimientos de la interfaz cortos y suaves (0,3 s → 0,12 s, sin rebote; claude/fluidez-tv-suave). */
    const val MARCA_AB = "F"
    @Volatile var fondosQuitados = 0
    private const val RUTA_AB = "3 pasadas: Derecha x15, Izquierda x15, Abajo x3, Derecha x15, Izquierda x15, Arriba x3 (registro borrado antes de la 1.ª)"

    /** E-038: con qué altura empezó el video, la del anterior y hasta dónde llega lo que ofrece («empezó en 1080p, venía de 2160p, ofrece hasta 1080p»). */
    private fun e38(e: JSONObject): String? = listOfNotNull(
        e.optString("empezo").takeIf { it.isNotBlank() }?.let { "empezó en $it" },
        e.optString("antes").takeIf { it.isNotBlank() }?.let { "venía de $it" },
        e.optString("ofrece").takeIf { it.isNotBlank() }?.let { "ofrece hasta $it" }
    ).joinToString(", ").ifBlank { null }

    fun mostrar(ctx: Context) {
        cargar(ctx)
        val fecha = SimpleDateFormat("d 'de' MMMM, HH:mm", es)
        val hora = SimpleDateFormat("d MMM HH:mm:ss", es)
        val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        synchronized(lock) {
            // E-020: de qué compilación es esta medición, a la vista antes de medir (la misma marca que lleva «Enviar medición»)
            col.addView(UiCasa.titulo(ctx, "Compilación de la medición: ${MARCA_AB} · ${BuildConfig.RAMA_GIT}@${BuildConfig.COMMIT_GIT}"))
            // E-038: la prueba de la dirección rechazada a mitad (no sale a la red: el pedido se da por rechazado con 403)
            val avisoPrueba = UiCasa.texto(ctx, if (Renovador.pruebaArmada) "Prueba lista: el próximo video o canción la hará a los 20 s." else "", false)
            col.addView(UiCasa.accion(ctx, "Probar el cambio de dirección (E-038)",
                descripcion = "El próximo video o canción da su dirección por rechazada a los 20 s, una vez: debe seguir sin pausa. Después, mira aquí «direcciones cambiadas sin parar».") {
                Renovador.pruebaArmada = true
                avisoPrueba.text = "Prueba lista: el próximo video o canción la hará a los 20 s."
            })
            col.addView(avisoPrueba)
            col.addView(UiCasa.texto(ctx, "Lo que pasa dentro de la página de la interfaz nueva. Los cuadros se cuentan en el segundo que sigue a cada tecla, " +
                "contando cada refresco de la pantalla (también los que no dibujan nada): por eso los porcentajes no se comparan con los de la interfaz de siempre; " +
                "el peor cuadro sí. Desde el ${fecha.format(Date(desde))}."))

            col.addView(UiCasa.titulo(ctx, "Cuadros de la página"))
            col.addView(UiCasa.texto(ctx, if (n == 0L) "Aún no hay cuadros: navega un rato con el control." else
                "$n cuadros · lentos ${pct(lentos, n)} · tirones ${pct(tirones, n)} · congelados $congelados\n" +
                    "Promedio ${String.format(es, "%.1f", suma / n)} ms · peor $peor ms", false))
            if (vigLlamadas > 0) {
                col.addView(UiCasa.titulo(ctx, "Vigía del cuerpo de la página"))
                col.addView(UiCasa.texto(ctx, "$vigLlamadas llamadas · $vigNodos nodos · " +
                    "${String.format(es, "%.1f", vigMs)} ms en total · peor llamada ${String.format(es, "%.1f", vigPeor)} ms", false))
            }
            if (largos.length() > 0) {
                col.addView(UiCasa.titulo(ctx, "Cuadros de más de 300 ms (dónde y tras qué tecla)"))
                col.addView(UiCasa.texto(ctx, (largos.length() - 1 downTo 0).mapNotNull { i ->
                    val e = largos.optJSONObject(i) ?: return@mapNotNull null
                    "${hora.format(Date(e.optLong("h")))} · ${e.optInt("ms")} ms · ${pantallaDe(e.optString("hash"))} · tecla ${e.optString("tecla").ifBlank { "?" }} (a los ${e.optInt("tras")} ms)"
                }.joinToString("\n"), false))
            }

            col.addView(UiCasa.titulo(ctx, "Abrir"))
            col.addView(UiCasa.texto(ctx, "Atrapados $atrapados · se escaparon a la página $escapados · la página intentó sonar sola $sonido (se paró) · Shorts sin OK frenados $cortosBloqueados" +
                (if (ultimosCortosBloqueados.length() == 0) "" else "\nFrenados sin OK:\n" + (ultimosCortosBloqueados.length() - 1 downTo 0).mapNotNull { i ->
                    val e = ultimosCortosBloqueados.optJSONObject(i) ?: return@mapNotNull null
                    "${hora.format(Date(e.optLong("h")))} · ${e.optString("camino")} · ${e.optString("desde").ifBlank { "?" }}" +
                        e.optString("donde").takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty() +
                        e.optString("id").takeIf { it.isNotBlank() }?.let { " ($it)" }.orEmpty()
                }.joinToString("\n")) +
                (if (ultimosAtrapados.length() == 0) "" else "\n" + (ultimosAtrapados.length() - 1 downTo 0).mapNotNull { i ->
                    val e = ultimosAtrapados.optJSONObject(i) ?: return@mapNotNull null
                    "${hora.format(Date(e.optLong("h")))} · ${e.optString("tipo")} · ${e.optString("titulo").ifBlank { e.optString("id") }}" +
                        (if (e.optString("desde") == "fuera") " · sin tarjeta" else "") +
                        e.optString("origen").takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty()
                }.joinToString("\n")), false))

            col.addView(UiCasa.titulo(ctx, "Inicio de SOP"))
            col.addView(UiCasa.texto(ctx, run {
                val u = pintados.optJSONObject("ultimo")
                val linea = "Pintado con estantes ${pintados.optInt("datos")} · esperando ${pintados.optInt("espera")} · sin poder armarlo ${pintados.optInt("fallo")} · quieto al volver del reproductor ${pintados.optInt("quieto")}" +
                    " · refrescado a mano ${pintados.optInt("refresco") + pintados.optInt("refrescoCuenta")}" +
                    (if (u == null) "" else "\nÚltimo: ${hora.format(Date(u.optLong("h")))} · " + when (u.optString("como")) {
                        "datos" -> "${u.optInt("e")} estantes (${fuenteDe(u.optString("f"))}, armados ${hora.format(Date(u.optLong("de")))})"
                        "espera" -> "esperando lo que SOP arma"
                        else -> "no se pudo armar"
                    })
                val armados = (inicios.length() - 1 downTo 0).mapNotNull { i ->
                    val e = inicios.optJSONObject(i) ?: return@mapNotNull null
                    "${hora.format(Date(e.optLong("h")))} · ${fuenteDe(e.optString("f"))} · ${e.optInt("e")} estantes · ${e.optInt("m")} mosaicos" +
                        (if (e.optLong("ms") >= 0) " · ${String.format(es, "%.1f", e.optLong("ms") / 1000.0)} s" else "") +
                        (if (e.optBoolean("habia")) " · había uno guardado" else " · primera vez") +
                        e.optString("nota").takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty()
                }
                linea + (if (armados.isEmpty()) "\nAún no se ha armado." else "\nArmados:\n" + armados.joinToString("\n"))
            }, false))

            col.addView(UiCasa.titulo(ctx, "Reproductor de SOP"))
            if (techo.isNotBlank()) col.addView(UiCasa.texto(ctx, "Este aparato reproduce: $techo", false))
            col.addView(UiCasa.texto(ctx, if (reproducciones.length() == 0) "Nada ha sonado aún." else (reproducciones.length() - 1 downTo 0).mapNotNull { i ->
                val e = reproducciones.optJSONObject(i) ?: return@mapNotNull null
                val listo = e.optLong("listoMs", -1)
                "${hora.format(Date(e.optLong("h")))} · ${e.optString("tipo")} · ${e.optString("titulo").ifBlank { e.optString("id") }}\n   " +
                    listOfNotNull(
                        e.optString("ruta").takeIf { it.isNotBlank() }?.let { "por $it" },
                        if (listo >= 0) "sonó a los ${String.format(es, "%.1f", listo / 1000.0)} s" else if (e.has("error")) null else "no llegó a sonar",
                        e.optInt("alto").takeIf { it > 0 }?.let { "${it}p" },
                        e38(e),
                        e.optInt("cambios").takeIf { it > 0 }?.let { "cambió de ruta $it" },
                        e.optString("renovada").takeIf { it.isNotBlank() }?.let { "direcciones cambiadas sin parar $it" },
                        e.optString("fresca").takeIf { it.isNotBlank() }?.let { "pidió todo de nuevo: $it" },
                        e.optInt("esperas").takeIf { it > 0 }?.let { "espera larga $it" },
                        e.optInt("cortes").takeIf { it > 0 }?.let { "cortes $it" + e.optString("cortesEn").takeIf { s -> s.isNotBlank() }?.let { s -> " ($s)" }.orEmpty() },
                        e.optInt("siguen", -1).takeIf { it >= 0 }?.let { "Shorts por delante $it" },
                        e.optString("bajo").takeIf { it.isNotBlank() }?.let { "bajó a $it" },
                        e.optString("calidad").takeIf { it.isNotBlank() }?.let { "calidad $it" },
                        e.optString("fuera").takeIf { it.isNotBlank() }?.let { "fuera por el aparato: $it" },
                        e.optString("subs").takeIf { it.isNotBlank() }?.let { "subtítulos $it" },
                        e.optString("texto").takeIf { it.isNotBlank() }?.let { "pistas de texto: $it" },
                        e.optInt("lineas").takeIf { it > 0 }?.let { "líneas de subtítulos en pantalla $it" },
                        e.optString("vel").takeIf { it.isNotBlank() }?.let { "velocidad $it" },
                        e.optString("temporizador").takeIf { it.isNotBlank() }?.let { "temporizador: $it" },
                        e.optString("volumen estable").takeIf { it.isNotBlank() }?.let { "volumen estable $it" },
                        e.optString("iluminacion").takeIf { it.isNotBlank() }?.let { "iluminación: $it" },
                        e.optString("audio").takeIf { it.isNotBlank() }?.let { "audio $it" },
                        e.optInt("tramos").takeIf { it > 0 }?.let { "tramos por saltar $it, saltados ${e.optInt("saltos")}" +
                            e.optInt("tramosFuera").takeIf { f -> f > 0 }?.let { f -> " ($f más allá de lo cargado)" }.orEmpty() },
                        e.optString("voto").takeIf { it.isNotBlank() },
                        e.optString("siguiente").takeIf { it.isNotBlank() }?.let { "de «A continuación»: $it" },
                        e.optString("error").takeIf { it.isNotBlank() }?.let { "error: $it" }
                    ).joinToString(" · ")
            }.joinToString("\n"), false))

            col.addView(UiCasa.titulo(ctx, "Arranques de la interfaz"))
            col.addView(UiCasa.texto(ctx, if (arranques.length() == 0) "Ninguno aún." else (arranques.length() - 1 downTo 0).mapNotNull { i ->
                val e = arranques.optJSONObject(i) ?: return@mapNotNull null
                val lista = e.optLong("ms", -1)
                val en = e.optJSONObject("enganches")
                "${hora.format(Date(e.optLong("h")))} · " +
                    (if (lista < 0) "no llegó a estar lista" else "lista a los ${String.format(es, "%.1f", lista / 1000.0)} s") +
                    " · inyección ${e.optString("inyeccion")} · puente ${e.optString("puente")}" +
                    (if (en == null) "" else " · abrir ${if (en.optBoolean("orden")) "enganchado" else "SIN ENGANCHE"}" +
                        " · memoria limitada ${if (en.optBoolean("modo")) "puesta" else "sin poner"} · voz ${if (en.optBoolean("sinVoz")) "apagada" else "SIN APAGAR"}" +
                        (if (en.optBoolean("rendimiento")) " · MODO RENDIMIENTO" else "") +
                        (if (en.has("sinCuenta")) " · cuenta ${if (en.optBoolean("sinCuenta")) "apagada" else "SIN APAGAR"}" else "") +
                        " · respuestas ${en.optInt("respuestas")}" +
                        (if (en.has("quitados")) " · bloques quitados ${en.optInt("quitados")} · textos sin la fuente ${en.optInt("reescritos")}" else "") +
                        (if (en.has("tema")) " · estilo ${en.optString("tema")}" else ""))
            }.joinToString("\n"), false))

            col.addView(UiCasa.titulo(ctx, "Escala de la interfaz"))
            col.addView(UiCasa.texto(ctx, if (escalas.length() == 0) "Sin muestras aún." else (escalas.length() - 1 downTo 0).mapNotNull { i ->
                val e = escalas.optJSONObject(i) ?: return@mapNotNull null
                "${hora.format(Date(e.optLong("h")))} · ${e.optString("ev")} · WebView ${e.optString("ws")} · " +
                    "innerWidth ${e.optInt("iw")} (client ${e.optInt("cw")}) · vv.scale ${e.optString("vvs")} · " +
                    "dpr ${e.optString("dpr")} · físico ${e.optInt("fp")} px (pág ${e.optInt("fw")})" +
                    e.optString("fs").takeIf { it.isNotBlank() }?.let { " · raíz $it" }.orEmpty() +
                    e.optString("nota").takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty()
            }.joinToString("\n"), false))
            if (velosCuenta.length() > 0) {
                col.addView(UiCasa.texto(ctx, "Velos al abrir/cambiar cuenta:\n" + (velosCuenta.length() - 1 downTo 0).mapNotNull { i ->
                    val e = velosCuenta.optJSONObject(i) ?: return@mapNotNull null
                    "${hora.format(Date(e.optLong("h")))} · ${e.optString("m")} · " +
                        (if (e.optBoolean("t")) "soltado por tiempo (${e.optLong("ms") / 1000} s)" else "listo a los ${String.format(es, "%.1f", e.optLong("ms") / 1000.0)} s")
                }.joinToString("\n"), false))
            }

            col.addView(UiCasa.titulo(ctx, "Dominios cortados por la lista cerrada"))
            col.addView(UiCasa.texto(ctx, if (cortados.isEmpty()) "Ninguno." else
                cortados.entries.sortedByDescending { it.value }.joinToString("\n") { "${it.key}: ${it.value}" }, false))

            col.addView(UiCasa.titulo(ctx, "Caídas de la página"))
            col.addView(UiCasa.texto(ctx, if (caidas.length() == 0) "Ninguna." else (caidas.length() - 1 downTo 0).mapNotNull { i ->
                val e = caidas.optJSONObject(i) ?: return@mapNotNull null
                "${hora.format(Date(e.optLong("h")))} · ${e.optString("m")}"
            }.joinToString("\n"), false))

            col.addView(UiCasa.titulo(ctx, "Memoria del aparato con la interfaz nueva abierta"))
            col.addView(UiCasa.texto(ctx, if (memMinMb == 0L) "Sin muestras aún." else
                "Mínimo libre $memMinMb MB · «memoria baja» marcada $memBajaSeg s · avisos de presión $presion", false))
        }
        DialogoCasa(ctx)
            .setTitle("Interfaz nueva: la página")
            .setView(col)
            .setPantallaCompleta()
            .setNegativeButton("Borrar registro") { _, _ ->
                DialogoCasa(ctx).setTitle("¿Borrar el registro de la interfaz nueva?").setMessage("Se pierde lo medido. La medida sigue desde cero.")
                    .setNegativeButton("Cancelar", null)
                    .setPositiveButton("Borrar") { _, _ -> borrar(ctx) }
                    .show()
            }
            .setPositiveButton("Cerrar", null)
            .show()
        // El foco arranca en los botones de abajo y el diálogo baja hasta ellos: se vuelve arriba para leerlo desde el principio
        col.postDelayed({
            var p = col.parent
            while (p is android.view.View) { if (p.canScrollVertically(-1)) p.scrollTo(0, 0); p = p.parent }
        }, 300)
    }

    private fun borrar(ctx: Context) {
        synchronized(lock) {
            desde = System.currentTimeMillis()
            n = 0; lentos = 0; tirones = 0; congelados = 0; suma = 0.0; peor = 0; largos = JSONArray()
            vigLlamadas = 0; vigNodos = 0; vigMs = 0.0; vigPeor = 0.0
            atrapados = 0; escapados = 0; sonido = 0; cortosBloqueados = 0; ultimosCortosBloqueados = JSONArray(); ultimosAtrapados = JSONArray(); arranques = JSONArray(); caidas = JSONArray()
            cortados.clear(); memMinMb = 0; memBajaSeg = 0; presion = 0; reproducciones = JSONArray()
            inicios = JSONArray(); pintados = JSONObject(); escalas = JSONArray(); velosCuenta = JSONArray()
        }
        ctxApp = ctx.applicationContext
        guardarYa()
    }

    private fun fuenteDe(f: String) = when (f) {
        "cuenta" -> "de tu cuenta"; "local" -> "de lo que ves en SOP"; "general" -> "lo general (sin historial)"; else -> "error"
    }

    /** Nombre corto de la pantalla a partir del hash de la interfaz («#/browse?c=FEtopics_gaming» → «sección FEtopics_gaming»). */
    fun pantallaDe(hash: String): String {
        val h = hash.removePrefix("#")
        return when {
            h.isBlank() || h == "/" -> "Inicio"
            h.startsWith("/search") -> "Búsqueda"
            h.startsWith("/browse") -> Regex("[?&]c=([^&]+)").find(h)?.groupValues?.get(1)?.let { "sección $it" } ?: "sección"
            h.startsWith("/watch") -> "video (escapado)"
            else -> h.substringBefore('?').trim('/').ifBlank { "Inicio" }
        }
    }
}
