package app.seaofproblems

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import android.widget.LinearLayout
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * E-004: vigía de CPU en segundo plano. Android cerró SOP en el POCO por gastar demasiada CPU con la app en segundo plano y no se
 * sabe qué la gastaba. Al salir de la app se toma una foto del tiempo de CPU de cada hilo del proceso; mientras sigue fuera, una
 * vez por minuto se mira cuánto gastó cada uno y se guarda (si el sistema cierra la app, lo último queda guardado). Al volver se
 * apunta el resumen de toda la salida. Se ve en Ajustes → Acerca de → «CPU en segundo plano». Solo nombres de hilos y el estado
 * (reproduciendo, descargando o en reposo), nunca títulos ni datos de la cuenta. No cambia nada de lo que hace la app.
 */
object VigiaCpu {
    // El total incluye los hilos que terminaron antes de la segunda foto.
    private var cpuSalida = 0L
    private var cpuMinuto = 0L

    private const val CADA_MS = 60_000L
    private const val MAX_REGISTRO = 30
    private const val UMBRAL_PCT = 1.0          // un minuto se apunta en el registro si pasó del 1 % de un núcleo
    private val es = Locale("es")
    private val h = Handler(Looper.getMainLooper())
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("vigia_cpu", Context.MODE_PRIVATE)

    private val tick: Long by lazy { try { Os.sysconf(OsConstants._SC_CLK_TCK).takeIf { it > 0 } ?: 100L } catch (_: Throwable) { 100L } }

    private var ctxApp: Context? = null
    private var estado: (() -> String)? = null
    private var fuera = false
    private var salidaEn = 0L
    private var fotoSalida: Map<String, Long> = emptyMap()
    private var fotoMinuto: Map<String, Long> = emptyMap()
    private var minutoEn = 0L

    /** Tiempo de CPU (ms) de cada hilo del proceso, agrupado por nombre (los números del nombre se juntan: «pool-#-thread-#»). */
    private fun foto(): Map<String, Long> {
        val out = HashMap<String, Long>()
        val dirs = File("/proc/self/task").listFiles() ?: return out
        for (d in dirs) {
            val linea = try { File(d, "stat").readText() } catch (_: Throwable) { continue }
            val a = linea.indexOf('(')
            val b = linea.lastIndexOf(')')
            if (a < 0 || b <= a) continue
            val nombre = linea.substring(a + 1, b).replace(Regex("\\d+"), "#").ifBlank { "?" }
            val campos = linea.substring(b + 2).split(' ')
            if (campos.size < 13) continue
            val ticks = (campos[11].toLongOrNull() ?: 0L) + (campos[12].toLongOrNull() ?: 0L)   // utime + stime
            out[nombre] = (out[nombre] ?: 0L) + ticks * 1000L / tick
        }
        return out
    }

    private fun delta(antes: Map<String, Long>, ahora: Map<String, Long>): List<Pair<String, Long>> =
        ahora.map { (k, v) -> k to (v - (antes[k] ?: 0L)).coerceAtLeast(0L) }.filter { it.second > 0 }.sortedByDescending { it.second }

    private fun json(lista: List<Pair<String, Long>>, n: Int = 6) = JSONArray().apply {
        lista.take(n).forEach { (k, v) -> put(JSONObject().put("h", k).put("ms", v)) }
    }

    private val revisar = object : Runnable {
        override fun run() {
            val ctx = ctxApp ?: return
            if (!fuera) return
            try {
                val ahora = SystemClock.elapsedRealtime()
                val f = foto()
                val d = delta(fotoMinuto, f)
                val cpuAhora = android.os.Process.getElapsedCpuTime()
                val total = (cpuAhora - cpuMinuto).coerceAtLeast(0L)
                val pct = total * 100.0 / maxOf(1L, ahora - minutoEn)
                val o = JSONObject().put("t", System.currentTimeMillis()).put("min", (ahora - salidaEn) / 60_000L)
                    .put("ms", total).put("pct", Math.round(pct * 10) / 10.0).put("estado", estadoAhora()).put("hilos", json(d))
                val p = prefs(ctx)
                val e = p.edit().putString("ultimo", o.toString())
                if (pct >= UMBRAL_PCT) {
                    val r = try { JSONArray(p.getString("registro", "[]")) } catch (_: Throwable) { JSONArray() }
                    r.put(o)
                    while (r.length() > MAX_REGISTRO) r.remove(0)
                    e.putString("registro", r.toString())
                }
                e.apply()
                fotoMinuto = f; minutoEn = ahora; cpuMinuto = cpuAhora
            } catch (_: Throwable) {}
            h.postDelayed(this, CADA_MS)
        }
    }

    private fun estadoAhora(): String = try { estado?.invoke() ?: "?" } catch (_: Throwable) { "?" }

    /** La app pasó a segundo plano (onStop). [estadoDe] dice si está reproduciendo, descargando o en reposo. */
    fun alSalir(ctx: Context, estadoDe: () -> String) {
        ctxApp = ctx.applicationContext
        estado = estadoDe
        h.removeCallbacks(revisar)
        try {
            fotoSalida = foto(); fotoMinuto = fotoSalida
            cpuSalida = android.os.Process.getElapsedCpuTime(); cpuMinuto = cpuSalida
            salidaEn = SystemClock.elapsedRealtime(); minutoEn = salidaEn
            fuera = true
            h.postDelayed(revisar, CADA_MS)
        } catch (_: Throwable) { fuera = false }
    }

    /** La app volvió a primer plano (onStart): se apunta el resumen de toda la salida. */
    fun alVolver() {
        val ctx = ctxApp ?: return
        h.removeCallbacks(revisar)
        if (!fuera) return
        fuera = false
        try {
            val dur = SystemClock.elapsedRealtime() - salidaEn
            if (dur < CADA_MS) return
            val d = delta(fotoSalida, foto())
            val total = (android.os.Process.getElapsedCpuTime() - cpuSalida).coerceAtLeast(0L)
            val o = JSONObject().put("t", System.currentTimeMillis()).put("min", dur / 60_000L).put("ms", total)
                .put("pct", Math.round(total * 1000.0 / dur) / 10.0).put("hilos", json(d))
            val p = prefs(ctx)
            val r = try { JSONArray(p.getString("salidas", "[]")) } catch (_: Throwable) { JSONArray() }
            r.put(o)
            while (r.length() > MAX_REGISTRO) r.remove(0)
            p.edit().putString("salidas", r.toString()).apply()
        } catch (_: Throwable) {}
    }

    fun valorAjustes(ctx: Context): String {
        val u = try { prefs(ctx).getString("ultimo", null)?.let { JSONObject(it) } } catch (_: Throwable) { null }
        return if (u == null) "Sin datos aún" else "Último minuto fuera: ${u.optDouble("pct")} %"
    }

    private fun hilos(o: JSONObject): String {
        val a = o.optJSONArray("hilos") ?: return ""
        return (0 until a.length()).mapNotNull { a.optJSONObject(it) }.joinToString(" · ") { "${it.optString("h")} ${it.optLong("ms")} ms" }
    }

    fun mostrar(ctx: Context) {
        val p = prefs(ctx)
        val fecha = SimpleDateFormat("d MMM HH:mm", es)
        val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        col.addView(UiCasa.texto(ctx, "Con la app en segundo plano, se mide la CPU total del proceso cada minuto. El desglose solo incluye hilos presentes al tomar la muestra. " +
            "El porcentaje es de un núcleo (100 % = un núcleo entero todo el minuto). Si el sistema cierra la app, lo último medido queda aquí."))
        val u = try { p.getString("ultimo", null)?.let { JSONObject(it) } } catch (_: Throwable) { null }
        col.addView(UiCasa.titulo(ctx, "Último minuto en segundo plano"))
        col.addView(UiCasa.texto(ctx, if (u == null) "Aún no hay medidas: sal de la app un par de minutos y vuelve." else
            "${fecha.format(Date(u.optLong("t")))} · a los ${u.optLong("min")} min de salir · ${u.optDouble("pct")} % · ${u.optString("estado")}\n${hilos(u)}", false))
        fun lista(clave: String, conEstado: Boolean): String {
            val a = try { JSONArray(p.getString(clave, "[]")) } catch (_: Throwable) { JSONArray() }
            if (a.length() == 0) return "Ninguno."
            return (a.length() - 1 downTo 0).mapNotNull { a.optJSONObject(it) }.joinToString("\n\n") { o ->
                "${fecha.format(Date(o.optLong("t")))} · ${o.optLong("min")} min · ${o.optDouble("pct")} %" +
                    (if (conEstado) " · ${o.optString("estado")}" else "") + "\n${hilos(o)}"
            }
        }
        col.addView(UiCasa.titulo(ctx, "Minutos que pasaron del 1 %"))
        col.addView(UiCasa.texto(ctx, lista("registro", true), false))
        col.addView(UiCasa.titulo(ctx, "Cada salida completa"))
        col.addView(UiCasa.texto(ctx, lista("salidas", false), false))
        DialogoCasa(ctx)
            .setTitle("CPU en segundo plano")
            .setView(col)
            .setPantallaCompleta()
            .setNegativeButton("Borrar registro") { _, _ ->
                DialogoCasa(ctx).setTitle("¿Borrar el registro de CPU?").setMessage("Se pierden las medidas guardadas. La medida sigue desde cero.")
                    .setNegativeButton("Cancelar", null)
                    .setPositiveButton("Borrar") { _, _ -> prefs(ctx).edit().clear().apply() }
                    .show()
            }
            .setPositiveButton("Cerrar", null)
            .show()
    }
}
