package app.seaofproblems

import android.content.Context
import android.widget.LinearLayout
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Vigía de memoria al reproducir (cacería del OOM, pieza 2).
 * Mientras algo suena, MainActivity le pasa una muestra cada 10 s del heap de Java usado. Guarda el pico (con el tope del
 * aparato y la calidad que sonaba) y, si se pasa del 85 % del tope, MainActivity suelta solo caché no esencial y aquí queda
 * apuntado. Se ve en Ajustes → Acerca de → «Memoria al reproducir». Nunca toca la calidad.
 */
object VigiaMemoria {
    private const val MAX = 30
    const val UMBRAL = 0.85
    private val es = Locale("es")
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("vigia_memoria", Context.MODE_PRIVATE)
    private fun mb(b: Long) = b / (1024 * 1024)

    private var seguidasAltas = 0

    // ---- E-005/E-006/E-007/E-008: memoria por flujo ----
    // Qué estaba haciendo SOP y cuánta memoria había, ya armado de antemano: si llega un OutOfMemoryError, el reportero lo pega
    // al aviso sin tener que pedir memoria para calcularlo. Sin datos del contenido (ni títulos ni direcciones).
    @Volatile var flujo: String = "arranque"; private set
    @Volatile var contexto: String = ""; private set
    @Volatile private var historialKb = -1

    /** Marca el flujo que empieza (vinculando la cuenta, mezclando el historial…). */
    fun entrar(f: String) { flujo = f; armar(null) }

    /** Lo deja al terminar, si nadie lo cambió por medio. */
    fun salir(f: String) { if (flujo == f) { flujo = "app abierta"; armar(null) } }

    private fun armar(donde: String?) {
        val rt = Runtime.getRuntime()
        val usado = rt.totalMemory() - rt.freeMemory()
        contexto = "flujo: $flujo" + (donde?.let { " ($it)" } ?: "") +
            " · heap ${mb(usado)} de ${mb(rt.maxMemory())} MB · nativa ${mb(android.os.Debug.getNativeHeapAllocatedSize())} MB" +
            (if (historialKb >= 0) " · historial $historialKb KB" else "") + aparato
    }

    /** RAM total del aparato y si Android lo trata como de poca RAM (E-008: la TV de Francisco murió en primer plano con 177 MB). */
    @Volatile private var aparato = ""
    fun medirAparato(ctx: Context) {
        if (aparato.isNotEmpty()) return
        aparato = try {
            val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
            val mi = android.app.ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
            " · RAM " + String.format(Locale.US, "%.1f", mi.totalMem / 1_073_741_824.0).replace('.', ',') + " GB" +
                (if (am.isLowRamDevice) " (poca RAM)" else "") + " · clase ${am.memoryClass} MB"
        } catch (_: Throwable) { "" }
    }

    /** El tamaño del historial guardado del perfil activo (texto que se lee y reescribe entero; sospechoso de E-007). */
    private fun medirHistorial(ctx: Context) {
        historialKb = try {
            (Almacen.prefs(ctx, TvFlujo.perfilActivo(ctx), "historial").getString("lista", "") ?: "").length / 1024
        } catch (_: Throwable) { -1 }
    }

    /** Una muestra. Devuelve true si hay que soltar caché no esencial: dos muestras seguidas por encima del 85 % del tope con el
     *  heap ya crecido hasta casi el tope (si aún puede crecer, el sistema recoge la basura antes y no hay peligro). */
    fun muestrear(ctx: Context, calidad: String?): Boolean {
        val rt = Runtime.getRuntime()
        val usado = rt.totalMemory() - rt.freeMemory()
        val tope = rt.maxMemory()
        val p = prefs(ctx)
        if (usado > p.getLong("pico", 0L)) {
            p.edit().putLong("pico", usado).putLong("pico_t", System.currentTimeMillis()).putString("pico_calidad", calidad.orEmpty())
                .putLong("tope", tope).putLong("desde", p.getLong("desde", 0L).takeIf { it > 0 } ?: System.currentTimeMillis()).apply()
        }
        apuntarNativa(ctx, if (calidad.isNullOrBlank()) "sonando" else "sonando en $calidad")
        medirAparato(ctx); medirHistorial(ctx); armar(if (calidad.isNullOrBlank()) "sonando" else "sonando en $calidad")
        val alta = usado > tope * UMBRAL && rt.totalMemory() >= tope * 0.95
        seguidasAltas = if (alta) seguidasAltas + 1 else 0
        if (seguidasAltas >= 2) { seguidasAltas = 0; return true }
        return false
    }

    /**
     * Con la app abierta y nada sonando (al abrirla, al cargar el Inicio, navegando): se guarda aparte su propio pico, sin soltar nada.
     * Antes solo se medía mientras algo sonaba y el pegue de la TV al cargar el Inicio (2026-12-06) quedaba fuera de su vista.
     */
    fun muestrearAbierta(ctx: Context, pantalla: String?) {
        val rt = Runtime.getRuntime()
        val usado = rt.totalMemory() - rt.freeMemory()
        val p = prefs(ctx)
        if (usado > p.getLong("pico_ab", 0L)) {
            p.edit().putLong("pico_ab", usado).putLong("pico_ab_t", System.currentTimeMillis()).putString("pico_ab_pant", pantalla.orEmpty())
                .putLong("tope", rt.maxMemory()).putLong("desde", p.getLong("desde", 0L).takeIf { it > 0 } ?: System.currentTimeMillis()).apply()
        }
        apuntarNativa(ctx, pantalla?.let { "en $it" } ?: "con la app abierta")
        medirAparato(ctx); medirHistorial(ctx); armar(pantalla?.let { "en $it" })
    }

    /** Memoria nativa (imágenes decodificadas, decodificadores, búferes nativos): no cuenta en el tope de la app, sí en la del aparato. */
    private fun apuntarNativa(ctx: Context, donde: String) {
        val nativa = android.os.Debug.getNativeHeapAllocatedSize()
        val p = prefs(ctx)
        if (nativa > p.getLong("pico_nat", 0L))
            p.edit().putLong("pico_nat", nativa).putLong("pico_nat_t", System.currentTimeMillis()).putString("pico_nat_donde", donde).apply()
    }

    /** Apunta que el vigía actuó: cuánto había usado, el tope, la calidad y qué soltó. */
    fun registrarAlivio(ctx: Context, calidad: String?, solto: String) {
        val rt = Runtime.getRuntime()
        val a = try { JSONArray(prefs(ctx).getString("registro", "[]")) } catch (_: Exception) { JSONArray() }
        val nuevo = JSONArray()
        for (i in maxOf(0, a.length() - (MAX - 1)) until a.length()) nuevo.put(a.get(i))
        nuevo.put(JSONObject().put("t", System.currentTimeMillis()).put("u", rt.totalMemory() - rt.freeMemory()).put("m", rt.maxMemory())
            .put("c", calidad.orEmpty()).put("s", solto))
        prefs(ctx).edit().putString("registro", nuevo.toString()).apply()
    }

    /** Valor a la derecha de la fila de Ajustes. */
    fun valorAjustes(ctx: Context): String {
        val p = prefs(ctx)
        val pico = p.getLong("pico", 0L)
        return if (pico == 0L) "Sin datos aún" else "Pico ${mb(pico)} de ${mb(p.getLong("tope", Runtime.getRuntime().maxMemory()))} MB"
    }

    fun mostrar(ctx: Context) {
        val p = prefs(ctx)
        val fecha = SimpleDateFormat("d 'de' MMMM, HH:mm:ss", es)
        val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val tope = Runtime.getRuntime().maxMemory()
        col.addView(UiCasa.texto(ctx, "Cada 10 s (cada segundo en los primeros 20 s tras abrirla) se mide la memoria que usa la app, suene algo o no. Este aparato le da a la app " +
            "${mb(tope)} MB; si se llena, la app se cierra. El pico cuenta también memoria ya sin uso que el sistema aún no recogió, así que " +
            "puede verse alto sin peligro. Si se pasa del 85 % con el espacio ya agotado, se suelta caché que no hace falta (imágenes) y se apunta aquí."))
        val pico = p.getLong("pico", 0L)
        col.addView(UiCasa.titulo(ctx, "Pico al reproducir"))
        col.addView(UiCasa.texto(ctx, if (pico == 0L) "Aún no hay muestras: reproduce algo y vuelve aquí." else
            "${mb(pico)} MB de ${mb(p.getLong("tope", tope))} MB (${pico * 100 / maxOf(1L, p.getLong("tope", tope))} %)" +
                " · ${fecha.format(Date(p.getLong("pico_t", 0L)))}" +
                (p.getString("pico_calidad", null)?.takeIf { it.isNotBlank() }?.let { " · sonaba en $it" } ?: "") +
                "\nMedido desde el ${fecha.format(Date(p.getLong("desde", System.currentTimeMillis())))}", false))
        val picoAb = p.getLong("pico_ab", 0L)
        col.addView(UiCasa.titulo(ctx, "Pico con la app abierta, sin reproducir"))
        col.addView(UiCasa.texto(ctx, if (picoAb == 0L) "Aún no hay muestras." else
            "${mb(picoAb)} MB de ${mb(p.getLong("tope", tope))} MB (${picoAb * 100 / maxOf(1L, p.getLong("tope", tope))} %)" +
                " · ${fecha.format(Date(p.getLong("pico_ab_t", 0L)))}" +
                (p.getString("pico_ab_pant", null)?.takeIf { it.isNotBlank() }?.let { " · en $it" } ?: ""), false))
        val picoNat = p.getLong("pico_nat", 0L)
        col.addView(UiCasa.titulo(ctx, "Memoria nativa, pico"))
        col.addView(UiCasa.texto(ctx, if (picoNat == 0L) "Aún no hay muestras." else
            "${mb(picoNat)} MB · ${fecha.format(Date(p.getLong("pico_nat_t", 0L)))}" +
                (p.getString("pico_nat_donde", null)?.takeIf { it.isNotBlank() }?.let { " · $it" } ?: "") +
                "\nImágenes decodificadas, búferes del reproductor y copias de lo que llega de la red al analizarlo: no cuentan en el tope de la app, pero sí en la memoria del aparato.", false))
        val a = try { JSONArray(p.getString("registro", "[]")) } catch (_: Exception) { JSONArray() }
        col.addView(UiCasa.titulo(ctx, "Veces que tuvo que soltar caché"))
        col.addView(UiCasa.texto(ctx, if (a.length() == 0) "Ninguna." else (a.length() - 1 downTo 0).mapNotNull { i ->
            val o = a.optJSONObject(i) ?: return@mapNotNull null
            "${fecha.format(Date(o.optLong("t")))} · ${mb(o.optLong("u"))} de ${mb(o.optLong("m"))} MB" +
                (o.optString("c").takeIf { it.isNotBlank() }?.let { " · $it" } ?: "") + " · soltó ${o.optString("s")}"
        }.joinToString("\n"), false))
        DialogoCasa(ctx)
            .setTitle("Memoria al reproducir")
            .setView(col)
            .setPantallaCompleta()
            .setNegativeButton("Borrar registro") { _, _ ->
                DialogoCasa(ctx).setTitle("¿Borrar el registro de memoria?").setMessage("Se pierden el pico y los avisos. La medida sigue desde cero.")
                    .setNegativeButton("Cancelar", null)
                    .setPositiveButton("Borrar") { _, _ -> prefs(ctx).edit().clear().apply() }
                    .show()
            }
            .setPositiveButton("Cerrar", null)
            .show()
    }
}
