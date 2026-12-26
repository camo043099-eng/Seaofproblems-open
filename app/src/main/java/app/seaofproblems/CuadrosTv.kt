package app.seaofproblems

import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.view.FrameMetrics
import android.view.View
import android.view.Window
import android.widget.AbsListView
import android.widget.LinearLayout
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.WeakHashMap

/**
 * TV, P0 del bloque de navegación: mide cuánto tarda la interfaz en dibujar cada cuadro mientras se navega con el control
 * (el segundo que sigue a cada tecla o a cada cambio de foco) y guarda el registro, que se lee en Ajustes → Acerca de.
 *
 *  · Solo en TV: la única entrada es [Tv.vigilar], que en teléfono sale antes de llegar aquí.
 *  · Los cuadros se leen con FrameMetrics en un hilo propio: el hilo principal no hace nada por cuadro.
 *  · Lento = el cuadro no cupo en su turno de pantalla (16,7 ms a 60 Hz). Tirón = más de 50 ms. Congelado = más de 0,7 s.
 *  · Cada instalación nueva empieza de cero y guarda el resumen de la anterior, para comparar antes y después.
 *  · Solo se guardan nombres de pantalla y de zona (ids internos), nunca títulos ni textos de la interfaz.
 */
object CuadrosTv {
    private const val VENTANA_MS = 1000L        // un cuadro cuenta como «de navegación» si empieza en el segundo que sigue a la tecla
    private const val TIRON_MS = 50f
    private const val CONGELADO_MS = 700f
    private const val MAX_PANTALLAS = 24
    private const val MAX_ULTIMOS = 30
    private const val MAX_ULTIMOS_PANTALLA = 15
    private const val HIST_MAX = 1000           // histograma por milisegundo hasta 1 s; lo demás cae en la última casilla

    /** La actividad dice en qué pantalla está (Inicio, Música, reproductor…). Se consulta en el hilo principal, al moverse el foco. */
    @Volatile var pantalla: (() -> String)? = null

    // Fases de FrameMetrics, en el orden en que se muestran
    private val FASES = intArrayOf(
        FrameMetrics.UNKNOWN_DELAY_DURATION, FrameMetrics.INPUT_HANDLING_DURATION, FrameMetrics.ANIMATION_DURATION,
        FrameMetrics.LAYOUT_MEASURE_DURATION, FrameMetrics.DRAW_DURATION, FrameMetrics.SYNC_DURATION,
        FrameMetrics.COMMAND_ISSUE_DURATION, FrameMetrics.SWAP_BUFFERS_DURATION
    )
    private val NOMBRE_FASE = arrayOf(
        "espera del hilo principal", "teclas", "animaciones", "medir y acomodar", "dibujar",
        "subir imágenes", "órdenes a la GPU", "entrega a la pantalla"
    )

    private class Ventana(val esDialogo: Boolean) {
        @Volatile var pantalla = "Inicio"
        @Volatile var zona = ""
        @Volatile var marca = 0L                     // último cambio de foco en esta ventana (uptime ms)
        @Volatile var presupuestoNs = 16_666_667L    // un turno de pantalla según su frecuencia
        var leidoEn = 0L
        var oyente: Window.OnFrameMetricsAvailableListener? = null
    }

    private class Lento(val cuando: Long, val ms: Float, val pantalla: String, val zona: String, val fase: Int, val apertura: Boolean)

    private class Cuenta {
        var cuadros = 0L; var lentos = 0L; var tirones = 0L; var congelados = 0L
        var sumaMs = 0.0; var peorMs = 0f
        val ultimos = ArrayDeque<Lento>()
        fun sumar(ms: Float, lento: Boolean) {
            cuadros++; sumaMs += ms
            if (lento) lentos++
            if (ms > TIRON_MS) tirones++
            if (ms > CONGELADO_MS) congelados++
            if (ms > peorMs) peorMs = ms
        }
    }

    private val lock = Any()
    private val ventanas = WeakHashMap<Window, Ventana>()
    private var cargado = false
    private var prefsCtx: Context? = null
    private var desde = 0L
    private var instalacion = 0L
    private var total = Cuenta()
    private var porPantalla = LinkedHashMap<String, Cuenta>()
    private var hist = IntArray(HIST_MAX + 1)
    private var fasesNs = LongArray(FASES.size)      // tiempo de cada fase sumado sobre los cuadros lentos
    private var perdidos = 0L                         // informes de cuadro que el sistema no llegó a entregar
    private var anterior: JSONObject? = null
    private var presupuestoMostrado = 16_666_667L

    private val hilo: Handler by lazy { Handler(HandlerThread("cuadros-tv").apply { start() }.looper) }
    @Volatile private var guardadoPendiente = false

    // ---------- Pegues del hilo principal (fallo grave del 2026-12-06) ----------
    // El registro de cuadros solo mira el segundo que sigue a una tecla: el pegue al cargar el Inicio (sin tecla de por medio) no
    // en qué código está metido (solo nombres de clase y método, ofuscados en el release: se leen con el mapa de esa compilación)
    // y, al soltarse, apunta cuánto duró y en qué pantalla. Solo TV, como todo este registro.
    private const val PEGUE_MS = 1200L
    private const val LATIDO_MS = 400L
    private const val MAX_PEGUES = 12
    private const val MAX_MARCOS = 18

    private class Pegue(val cuando: Long, val ms: Long, val pantalla: String, val marcos: List<String>)
    private val pegues = ArrayDeque<Pegue>()
    @Volatile private var atendido = SystemClock.uptimeMillis()   // última vez que el hilo principal atendió un latido
    @Volatile private var latidoEnCola = false
    @Volatile private var pantallaUltima = "Inicio"
    private var pegueDesde = 0L                 // uptime en que se vio el pegue (0 = no hay)
    private var pegueMarcos: List<String> = emptyList()
    private var pegueCuando = 0L
    private var vigiaPuesto = false
    private val principal by lazy { Handler(Looper.getMainLooper()) }
    private val latido = Runnable {
        atendido = SystemClock.uptimeMillis(); latidoEnCola = false
        pantallaUltima = try { pantalla?.invoke()?.let { nombrePantalla(it) } } catch (_: Throwable) { null } ?: pantallaUltima
    }
    private var tickAnterior = 0L
    private val vigia = object : Runnable {
        override fun run() {
            val ahora = SystemClock.uptimeMillis()
            // Si este mismo hilo llegó tarde, el proceso entero estuvo detenido (congelado en segundo plano por el sistema): no es un pegue de la app
            if (tickAnterior != 0L && ahora - tickAnterior > LATIDO_MS + PEGUE_MS) { atendido = ahora; pegueDesde = 0L; pegueMarcos = emptyList() }
            tickAnterior = ahora
            val parado = ahora - atendido
            if (pegueDesde == 0L && latidoEnCola && parado > PEGUE_MS) {
                val pila = try { Looper.getMainLooper().thread.stackTrace } catch (_: Throwable) { emptyArray() }
                if (pila.firstOrNull()?.methodName != "nativePollOnce") {
                    pegueDesde = atendido; pegueCuando = System.currentTimeMillis() - parado
                    pegueMarcos = marcosDe(pila)
                }
            } else if (pegueDesde != 0L && !latidoEnCola) {
                val dur = (atendido - pegueDesde).coerceAtLeast(PEGUE_MS)
                synchronized(lock) {
                    pegues.addLast(Pegue(pegueCuando, dur, pantallaUltima, pegueMarcos))
                    while (pegues.size > MAX_PEGUES) pegues.removeFirst()
                }
                pegueDesde = 0L; pegueMarcos = emptyList()
                if (!guardadoPendiente) { guardadoPendiente = true; hilo.postDelayed({ guardadoPendiente = false; guardar() }, 2000) }
            }
            if (!latidoEnCola) { latidoEnCola = true; principal.post(latido) }
            hilo.postDelayed(this, LATIDO_MS)
        }
    }

    /** Marcos del hilo principal, sin los del bucle de mensajes de Android (que están siempre y no dicen nada). */
    private fun marcosDe(pila: Array<StackTraceElement>): List<String> =
        pila.map { "${it.className}.${it.methodName}:${it.lineNumber}" }
            .takeWhile { !it.startsWith("android.os.Looper.loop") }
            .take(MAX_MARCOS)

    /** Arranca el vigía una sola vez por proceso (desde [observar], con la primera ventana de TV). */
    private fun ponerVigia() {
        if (vigiaPuesto) return
        vigiaPuesto = true
        atendido = SystemClock.uptimeMillis()
        hilo.post(vigia)
    }

    // ---------- Enganche con Tv.vigilar ----------

    /** Empieza a medir los cuadros de una ventana de TV (la actividad o un diálogo). Una sola vez por ventana. */
    fun observar(window: Window) {
        val ctx = window.context
        if (!Tv.esTv(ctx)) return
        cargar(ctx.applicationContext)
        ponerVigia()
        if (ventanas.containsKey(window)) return
        val act = generateSequence(ctx) { (it as? android.content.ContextWrapper)?.baseContext }.filterIsInstance<android.app.Activity>().firstOrNull()
        val v = Ventana(esDialogo = act == null || act.window !== window)
        leerFrecuencia(window, v)
        anotar(v, window.currentFocus)
        val oyente = Window.OnFrameMetricsAvailableListener { _, m, caidos -> alCuadro(v, m, caidos) }
        try {
            window.addOnFrameMetricsAvailableListener(oyente, hilo)
            v.oyente = oyente
            ventanas[window] = v
        } catch (_: Throwable) { }   // ventana sin aceleración por hardware: no hay cuadros que leer
    }

    /** Deja de medir una ventana (el diálogo se cerró). */
    fun soltar(window: Window?) {
        if (window == null) return
        val v = ventanas.remove(window) ?: return
        v.oyente?.let { try { window.removeOnFrameMetricsAvailableListener(it) } catch (_: Throwable) { } }
    }

    /** El foco se movió dentro de [window]: abre la ventana de medida y anota dónde está la persona. Hilo principal. */
    fun alFoco(window: Window, nuevo: View?) {
        val v = ventanas[window] ?: return
        v.marca = SystemClock.uptimeMillis()
        anotar(v, nuevo)
        if (v.marca - v.leidoEn > 5000) leerFrecuencia(window, v)
    }

    /** Una tecla dentro de una hoja o diálogo (no pasa por la actividad): abre la ventana de medida aunque el foco no se mueva. */
    fun alTecla(window: Window?) {
        if (window == null || ventanas.isEmpty()) return
        ventanas[window]?.marca = SystemClock.uptimeMillis()
    }

    private fun anotar(v: Ventana, foco: View?) {
        val base = try { pantalla?.invoke() } catch (_: Throwable) { null } ?: "inicio"
        v.pantalla = if (v.esDialogo) "Hoja sobre ${nombrePantalla(base)}" else nombrePantalla(base)
        v.zona = zonaDe(foco)
    }

    private fun leerFrecuencia(window: Window, v: Ventana) {
        v.leidoEn = SystemClock.uptimeMillis()
        val hz = try { @Suppress("DEPRECATION") window.windowManager.defaultDisplay.refreshRate } catch (_: Throwable) { 60f }
        if (hz in 20f..240f) v.presupuestoNs = (1_000_000_000.0 / hz).toLong()
    }

    private fun nombrePantalla(s: String) = when (s) {
        "inicio" -> "Inicio"; "musica" -> "Música"; "reproductor" -> "Reproductor"; "busqueda" -> "Búsqueda"
        "perfil" -> "Perfil"; "biblioteca" -> "Biblioteca"; "favoritos" -> "Favoritos"; "historial" -> "Historial"
        "seguidos" -> "Seguidos"; "directo" -> "En directo"; "lista" -> "Lista"; "cifras" -> "Tu mar en cifras"
        else -> s.replaceFirstChar { it.uppercase() }
    }

    private val ETIQUETAS = setOf("tarjeta", "filaTv", "estanteTv", "chipsBusqueda", "finCabeceraTv")
    /** Contenedores del sistema y de las hojas: envuelven a todo y no dicen dónde estaba el foco. */
    private val GENERICOS = setOf("content", "main", "design_bottom_sheet", "coordinator", "container", "touch_outside", "parentPanel", "customPanel", "custom")
    private val FASE_CORTA = arrayOf("espera", "teclas", "animación", "medir", "dibujar", "imágenes", "GPU", "entrega")

    /** «tarjeta en estanteTv», «fila en listView»…: ids y marcas internas, nunca el texto de la vista. */
    private fun zonaDe(v: View?): String {
        if (v == null) return "sin foco"
        val partes = ArrayList<String>(2)
        var x: View? = v
        var pasos = 0
        while (x != null && partes.size < 2 && pasos < 12) {
            val n = etiqueta(x, x === v)
            if (n != null && partes.lastOrNull() != n) partes.add(n)
            x = x.parent as? View; pasos++
        }
        return partes.joinToString(" en ").ifEmpty { v.javaClass.simpleName }
    }

    private fun etiqueta(x: View, propia: Boolean): String? {
        (x.tag as? String)?.let { if (it in ETIQUETAS) return it }
        // Solo ids de recurso (paquete en el byte alto); los generados en código (1, 2, 3…) no tienen nombre y el sistema lo anota como error
        if (x.id != View.NO_ID && (x.id ushr 24) != 0) {
            val n = try { x.resources.getResourceEntryName(x.id) } catch (_: Throwable) { null }
            if (n != null && n !in GENERICOS) return n
        }
        if (x is AbsListView || x is androidx.recyclerview.widget.RecyclerView) return "lista"
        if (propia) return when {
            x.parent is AbsListView -> "fila"
            x is android.widget.ImageView -> "botón con icono"
            x is android.widget.TextView -> "botón"
            x is android.view.ViewGroup && x.isClickable -> "fila"
            else -> null
        }
        return null
    }

    // ---------- Medida (hilo «cuadros-tv») ----------

    private fun alCuadro(v: Ventana, m: FrameMetrics, caidos: Int) {
        val marca = maxOf(Tv.ultimaTecla, v.marca)
        if (marca == 0L) return
        val ahora = SystemClock.uptimeMillis()
        if (ahora - marca > VENTANA_MS + 2000) return   // lejos de cualquier tecla: ni se lee
        val totalNs = m.getMetric(FrameMetrics.TOTAL_DURATION)
        val inicio = if (Build.VERSION.SDK_INT >= 26) m.getMetric(FrameMetrics.INTENDED_VSYNC_TIMESTAMP) / 1_000_000L else ahora - totalNs / 1_000_000L
        if (inicio < marca - 20 || inicio > marca + VENTANA_MS) return
        val presupuesto = (if (Build.VERSION.SDK_INT >= 31) m.getMetric(FrameMetrics.DEADLINE) else 0L).takeIf { it > 0 } ?: v.presupuestoNs
        val ms = totalNs / 1_000_000f
        val lento = totalNs > presupuesto
        val apertura = m.getMetric(FrameMetrics.FIRST_DRAW_FRAME) == 1L
        var fase = 0
        val fases = if (lento) LongArray(FASES.size) { i -> m.getMetric(FASES[i]).coerceAtLeast(0) }.also { f -> fase = f.indices.maxByOrNull { f[it] } ?: 0 } else null
        val pantallaV = v.pantalla
        synchronized(lock) {
            if (!v.esDialogo) presupuestoMostrado = v.presupuestoNs
            perdidos += caidos
            total.sumar(ms, lento)
            hist[ms.toInt().coerceIn(0, HIST_MAX)]++
            val p = porPantalla[pantallaV] ?: (if (porPantalla.size >= MAX_PANTALLAS) porPantalla.getOrPut("Otras") { Cuenta() } else Cuenta().also { porPantalla[pantallaV] = it })
            p.sumar(ms, lento)
            if (fases != null) {
                for (i in fases.indices) fasesNs[i] += fases[i]
                val e = Lento(System.currentTimeMillis(), ms, pantallaV, if (apertura) "al abrir · ${v.zona}" else v.zona, fase, apertura)
                total.ultimos.addLast(e); while (total.ultimos.size > MAX_ULTIMOS) total.ultimos.removeFirst()
                p.ultimos.addLast(e); while (p.ultimos.size > MAX_ULTIMOS_PANTALLA) p.ultimos.removeFirst()
            }
        }
        if (!guardadoPendiente) { guardadoPendiente = true; hilo.postDelayed({ guardadoPendiente = false; guardar() }, 5000) }
    }

    // ---------- Guardado ----------

    private fun prefs() = prefsCtx?.getSharedPreferences("cuadros_tv", Context.MODE_PRIVATE)

    private fun cargar(app: Context) {
        synchronized(lock) {
            if (cargado) return
            cargado = true
            prefsCtx = app
            instalacion = try { app.packageManager.getPackageInfo(app.packageName, 0).lastUpdateTime } catch (_: Throwable) { 0L }
            val j = try { prefs()?.getString("registro", null)?.let { JSONObject(it) } } catch (_: Throwable) { null }
            if (j == null) { desde = System.currentTimeMillis(); return }
            anterior = j.optJSONObject("anterior")
            leerDe(j)
            if (j.optLong("instalacion") != instalacion) {
                // Instalación nueva: lo medido hasta ahora pasa a ser «la anterior» y se mide de cero
                if (total.cuadros > 0) anterior = resumenJson()
                reiniciar()
            }
        }
    }

    private fun reiniciar() {
        desde = System.currentTimeMillis()
        total = Cuenta(); porPantalla = LinkedHashMap(); hist = IntArray(HIST_MAX + 1); fasesNs = LongArray(FASES.size); perdidos = 0
        pegues.clear()
    }

    private fun leerDe(j: JSONObject) {
        desde = j.optLong("desde", System.currentTimeMillis())
        total = cuentaDe(j.optJSONObject("total"))
        porPantalla = LinkedHashMap()
        j.optJSONObject("pantallas")?.let { o -> for (k in o.keys()) porPantalla[k] = cuentaDe(o.optJSONObject(k)) }
        hist = IntArray(HIST_MAX + 1)
        j.optJSONObject("hist")?.let { o -> for (k in o.keys()) k.toIntOrNull()?.takeIf { it in 0..HIST_MAX }?.let { hist[it] = o.optInt(k) } }
        fasesNs = LongArray(FASES.size)
        j.optJSONArray("fases")?.let { a -> for (i in 0 until minOf(a.length(), FASES.size)) fasesNs[i] = a.optLong(i) }
        perdidos = j.optLong("perdidos")
        presupuestoMostrado = j.optLong("presupuesto", presupuestoMostrado)
        pegues.clear()
        j.optJSONArray("pegues")?.let { a ->
            for (i in 0 until a.length()) a.optJSONObject(i)?.let { e ->
                val m = e.optJSONArray("m")
                pegues.addLast(Pegue(e.optLong("h"), e.optLong("ms"), e.optString("pa"), if (m == null) emptyList() else (0 until m.length()).map { m.optString(it) }))
            }
        }
    }

    private fun cuentaDe(o: JSONObject?): Cuenta {
        val c = Cuenta()
        if (o == null) return c
        c.cuadros = o.optLong("n"); c.lentos = o.optLong("l"); c.tirones = o.optLong("t"); c.congelados = o.optLong("c")
        c.sumaMs = o.optDouble("s", 0.0); c.peorMs = o.optDouble("p", 0.0).toFloat()
        o.optJSONArray("u")?.let { a ->
            for (i in 0 until a.length()) a.optJSONObject(i)?.let { e ->
                c.ultimos.addLast(Lento(e.optLong("h"), e.optDouble("ms", 0.0).toFloat(), e.optString("pa"), e.optString("z"), e.optInt("f"), e.optBoolean("a")))
            }
        }
        return c
    }

    private fun cuentaJson(c: Cuenta) = JSONObject().apply {
        put("n", c.cuadros); put("l", c.lentos); put("t", c.tirones); put("c", c.congelados)
        put("s", c.sumaMs); put("p", c.peorMs.toDouble())
        put("u", JSONArray().apply {
            for (e in c.ultimos) put(JSONObject().apply { put("h", e.cuando); put("ms", e.ms.toDouble()); put("pa", e.pantalla); put("z", e.zona); put("f", e.fase); put("a", e.apertura) })
        })
    }

    /** Resumen corto de lo medido (sin la lista de cuadros), para guardarlo como «instalación anterior». */
    private fun resumenJson() = JSONObject().apply {
        put("desde", desde); put("hasta", System.currentTimeMillis())
        put("n", total.cuadros); put("l", total.lentos); put("t", total.tirones); put("c", total.congelados); put("p", total.peorMs.toDouble())
        put("p50", percentil(50)); put("p90", percentil(90)); put("p99", percentil(99))
    }

    private fun guardar() {
        val texto = synchronized(lock) {
            JSONObject().apply {
                put("instalacion", instalacion); put("desde", desde); put("perdidos", perdidos); put("presupuesto", presupuestoMostrado)
                put("total", cuentaJson(total))
                put("pantallas", JSONObject().apply { for ((k, c) in porPantalla) put(k, cuentaJson(c)) })
                put("hist", JSONObject().apply { for (i in hist.indices) if (hist[i] > 0) put(i.toString(), hist[i]) })
                put("fases", JSONArray().apply { for (x in fasesNs) put(x) })
                put("pegues", JSONArray().apply {
                    for (e in pegues) put(JSONObject().apply { put("h", e.cuando); put("ms", e.ms); put("pa", e.pantalla); put("m", JSONArray(e.marcos)) })
                })
                anterior?.let { put("anterior", it) }
            }.toString()
        }
        prefs()?.edit()?.putString("registro", texto)?.apply()
    }

    /** E-020: lo medido, en texto corto, para «Enviar medición». */
    fun resumenMedicion(): String = synchronized(lock) {
        "nativo: ${total.cuadros} cuadros · lentos ${pct(total.lentos, total.cuadros)} · tirones ${total.tirones} · congelados ${total.congelados}" +
            " · p50 ${percentil(50)} · p90 ${percentil(90)} · p99 ${percentil(99)} · peor ${ms(total.peorMs)} · pegues ${pegues.size}" +
            // E-020 (E): en qué se va el tiempo de los cuadros lentos, por fase del sistema, para elegir el siguiente sospechoso con datos
            fasesNs.sum().let { suma ->
                if (suma <= 0L) " · fases: sin cuadros lentos" else "\nfases de los cuadros lentos: " +
                    fasesNs.indices.sortedByDescending { fasesNs[it] }.joinToString(" · ") { "${NOMBRE_FASE[it]} ${pct(fasesNs[it], suma)}" } +
                    " · informes perdidos $perdidos"
            }
    }

    private fun percentil(p: Int): Int {
        val n = hist.sum()
        if (n == 0) return 0
        val objetivo = (n * p + 99) / 100
        var acum = 0
        for (i in hist.indices) { acum += hist[i]; if (acum >= objetivo) return i }
        return HIST_MAX
    }

    // ---------- Ajustes → Acerca de ----------

    private val es = Locale("es")
    private fun pct(a: Long, b: Long) = if (b == 0L) "0 %" else String.format(es, "%.1f %%", a * 100.0 / b)
    private fun ms(x: Float) = if (x >= 1000f) String.format(es, "%.1f s", x / 1000f) else String.format(es, "%.0f ms", x)
    /** «bajo 44 ms»; la última casilla del histograma junta todo lo de 1 s o más. */
    private fun hasta(p: Int) = if (p >= HIST_MAX) "de 1 s o más" else "bajo $p ms"
    private fun presupuestoTexto() =String.format(es, "%.1f ms", presupuestoMostrado / 1_000_000.0)

    /** Valor a la derecha de la fila de Ajustes. */
    fun valorAjustes(): String = synchronized(lock) {
        val base = if (total.cuadros == 0L) "Sin datos aún" else "${pct(total.lentos, total.cuadros)} lentos"
        if (pegues.isEmpty()) base else base + " · " + (if (pegues.size == 1) "1 pegue" else "${pegues.size} pegues")
    }

    fun mostrar(ctx: Context) {
        val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val fecha = SimpleDateFormat("d 'de' MMMM, HH:mm", es)
        val hora = SimpleDateFormat("HH:mm:ss", es)
        synchronized(lock) {
            col.addView(UiCasa.texto(ctx, "Mide cuánto tarda la pantalla en dibujar cada cuadro durante el segundo que sigue a cada tecla del control. " +
                "Lento: no cupo en su turno (${presupuestoTexto()}). Tirón: más de 50 ms. Congelado: más de 0,7 s. Cada instalación nueva empieza de cero."))
            // TV nueva (T1): lo que pasa dentro de su página se guarda aparte; sus cuadros nativos caen aquí como «TV nueva · …»
            VigiaTvNueva.cargar(ctx)
            col.addView(UiCasa.accion(ctx, "Interfaz nueva: la página", VigiaTvNueva.valor(), false,
                "Cuadros de la página, arranques, abrir, dominios cortados, caídas y memoria del aparato") { VigiaTvNueva.mostrar(ctx) }
                .apply { val m = (12 * ctx.resources.displayMetrics.density).toInt(); setPadding(m, paddingTop, m, paddingBottom) })
            col.addView(UiCasa.titulo(ctx, "Desde el ${fecha.format(Date(desde))}"))
            if (total.cuadros == 0L) {
                col.addView(UiCasa.texto(ctx, "Aún no hay cuadros medidos: navega un rato con el control y vuelve aquí.", false))
            } else {
                val prom = total.sumaMs / total.cuadros
                col.addView(UiCasa.texto(ctx,
                    "Cuadros al navegar: ${total.cuadros}\n" +
                    "Lentos: ${total.lentos} (${pct(total.lentos, total.cuadros)})\n" +
                    "Tirones: ${total.tirones} (${pct(total.tirones, total.cuadros)})   ·   Congelados: ${total.congelados}\n" +
                    "Tiempo por cuadro: promedio ${String.format(es, "%.1f", prom)} ms · mediana ${if (percentil(50) >= HIST_MAX) "de 1 s o más" else "${percentil(50)} ms"} · el 90 % ${hasta(percentil(90))} · el 99 % ${hasta(percentil(99))}\n" +
                    "Peor cuadro: ${ms(total.peorMs)}" +
                    (if (perdidos > 0) "\nInformes de cuadro que el sistema no entregó: $perdidos" else ""), false))
            }
            anterior?.let { a ->
                col.addView(UiCasa.titulo(ctx, "Instalación anterior"))
                val n = a.optLong("n")
                col.addView(UiCasa.texto(ctx,
                    "Del ${fecha.format(Date(a.optLong("desde")))} al ${fecha.format(Date(a.optLong("hasta")))}: $n cuadros, " +
                    "lentos ${pct(a.optLong("l"), n)}, tirones ${pct(a.optLong("t"), n)}, congelados ${a.optLong("c")}, " +
                    "mediana ${a.optInt("p50")} ms, el 90 % ${hasta(a.optInt("p90"))}, peor ${ms(a.optDouble("p", 0.0).toFloat())}"))
            }
            if (porPantalla.isNotEmpty()) {
                col.addView(UiCasa.titulo(ctx, "Por pantalla (abre una para ver sus cuadros lentos)"))
                for ((nombre, c) in porPantalla.entries.sortedByDescending { it.value.lentos }) {
                    col.addView(UiCasa.accion(ctx, nombre, "${pct(c.lentos, c.cuadros)} lentos", false,
                        "${c.cuadros} cuadros · tirones ${c.tirones} · peor ${ms(c.peorMs)}") { mostrarPantalla(ctx, nombre) }
                        .apply { val m = (12 * ctx.resources.displayMetrics.density).toInt(); setPadding(m, paddingTop, m, paddingBottom) })   // el marco de foco no tapa el texto
                }
            }
            val sumaFases = fasesNs.sum()
            if (sumaFases > 0) {
                col.addView(UiCasa.titulo(ctx, "En qué se fue el tiempo de los cuadros lentos"))
                col.addView(UiCasa.texto(ctx, fasesNs.indices.sortedByDescending { fasesNs[it] }.filter { fasesNs[it] * 100 / sumaFases >= 1 }
                    .joinToString("\n") { "${NOMBRE_FASE[it].replaceFirstChar { c -> c.uppercase() }}: ${pct(fasesNs[it], sumaFases)}" }, false))
            }
            col.addView(UiCasa.titulo(ctx, "Pegues de la app (con o sin tecla)"))
            if (pegues.isEmpty()) col.addView(UiCasa.texto(ctx, "Ninguno: la app no se ha quedado más de 1,2 s sin responder.", false))
            else {
                col.addView(UiCasa.texto(ctx, "Veces que la app dejó de responder más de 1,2 s, también al cargar una pantalla sin tocar nada. " +
                    "Debajo de cada una, dónde estaba metida (nombres internos de la compilación: sirven para encontrar la causa).", false))
                for (e in pegues.reversed()) {
                    col.addView(UiCasa.accion(ctx, "${hora.format(Date(e.cuando))} · ${e.pantalla}", ms(e.ms.toFloat()), false,
                        e.marcos.take(4).joinToString(" ← ").ifEmpty { "sin rastro" }) {
                        DialogoCasa(ctx).setTitle("Pegue de ${ms(e.ms.toFloat())}")
                            .setMessage("${fecha.format(Date(e.cuando))} · ${e.pantalla}\n\n" + e.marcos.joinToString("\n").ifEmpty { "Sin rastro" })
                            .setPantallaCompleta().setPositiveButton("Cerrar", null).show()
                    }.apply { val m = (12 * ctx.resources.displayMetrics.density).toInt(); setPadding(m, paddingTop, m, paddingBottom) })
                }
            }
            if (total.ultimos.isNotEmpty()) {
                col.addView(UiCasa.titulo(ctx, "Últimos cuadros lentos"))
                col.addView(UiCasa.texto(ctx, total.ultimos.reversed().take(12).joinToString("\n") {
                    "${hora.format(Date(it.cuando))} · ${it.pantalla} · ${it.zona} · ${ms(it.ms)} · ${FASE_CORTA[it.fase]}"
                }, false))
            }
        }
        DialogoCasa(ctx)
            .setTitle("Cuadros lentos al navegar")
            .setView(col)
            .setPantallaCompleta()
            .setNegativeButton("Borrar registro") { _, _ -> confirmarBorrar(ctx) }
            .setPositiveButton("Cerrar", null)
            .show()
    }

    private fun mostrarPantalla(ctx: Context, nombre: String) {
        val hora = SimpleDateFormat("HH:mm:ss", es)
        val texto = synchronized(lock) {
            val c = porPantalla[nombre] ?: return
            val prom = if (c.cuadros > 0) c.sumaMs / c.cuadros else 0.0
            "${c.cuadros} cuadros · lentos ${c.lentos} (${pct(c.lentos, c.cuadros)}) · tirones ${c.tirones} · congelados ${c.congelados}\n" +
                "Promedio ${String.format(es, "%.1f", prom)} ms · peor ${ms(c.peorMs)}\n\n" +
                (if (c.ultimos.isEmpty()) "Sin cuadros lentos guardados."
                else "Últimos cuadros lentos:\n" + c.ultimos.reversed().joinToString("\n") { "${hora.format(Date(it.cuando))} · ${it.zona} · ${ms(it.ms)} · ${FASE_CORTA[it.fase]}" })
        }
        DialogoCasa(ctx).setTitle(nombre).setMessage(texto).setPantallaCompleta().setPositiveButton("Cerrar", null).show()
    }

    private fun confirmarBorrar(ctx: Context) {
        DialogoCasa(ctx)
            .setTitle("¿Borrar el registro de cuadros?")
            .setMessage("Se pierde lo medido en esta instalación y en la anterior. La medida sigue desde cero.")
            .setNegativeButton("Cancelar", null)
            .setPositiveButton("Borrar") { _, _ ->
                synchronized(lock) { reiniciar(); anterior = null }
                hilo.post { guardar() }
            }
            .show()
    }
}
