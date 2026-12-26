package app.seaofproblems

import android.content.Context
import android.widget.LinearLayout
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Vigía del feed de Inicio (cacería del Inicio «en blanco», pieza 2).
 * MainActivity hace UNA comprobación cuando Inicio se asienta; si encuentra videos que no se ven (lista vacía con datos,
 * o la cabecera estirada que empuja el feed media pantalla), fuerza el repintado y deja aquí la fecha, la hora, qué vio
 * y cuántos videos había. Se ve en Ajustes → Acerca de → «Feed de Inicio en blanco». Solo en el teléfono.
 */
object VigiaFeed {
    private const val MAX = 40
    private val es = Locale("es")
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("vigia_feed", Context.MODE_PRIVATE)

    private fun leer(ctx: Context): JSONArray =
        try { JSONArray(prefs(ctx).getString("registro", "[]")) } catch (_: Exception) { JSONArray() }

    /** Apunta un caso: qué vio el vigía, cuántos videos tenía el feed y un detalle (medidas, aviso que había). */
    fun registrar(ctx: Context, que: String, videos: Int, detalle: String) {
        val a = leer(ctx)
        val nuevo = JSONArray()
        for (i in maxOf(0, a.length() - (MAX - 1)) until a.length()) nuevo.put(a.get(i))
        nuevo.put(JSONObject().put("t", System.currentTimeMillis()).put("que", que).put("n", videos).put("d", detalle))
        prefs(ctx).edit().putString("registro", nuevo.toString()).apply()
    }

    /** Valor a la derecha de la fila de Ajustes. */
    fun valorAjustes(ctx: Context): String = when (val n = leer(ctx).length()) {
        0 -> "Sin casos"
        1 -> "1 caso"
        else -> "$n casos"
    }

    fun mostrar(ctx: Context) {
        val a = leer(ctx)
        val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        col.addView(UiCasa.texto(ctx, "Cada vez que el Inicio se asienta, el vigía comprueba que los videos se vean. Si la lista quedó vacía " +
            "teniendo videos, o la cabecera quedó estirada empujando el feed hacia abajo, la repinta y lo apunta aquí. También apunta " +
            "cuando la vista previa queda sobre la tarjeta de otro video: la para."))
        if (a.length() == 0) {
            col.addView(UiCasa.texto(ctx, "Sin casos: el vigía no ha tenido que actuar.", false))
        } else {
            val fecha = SimpleDateFormat("d 'de' MMMM, HH:mm:ss", es)
            col.addView(UiCasa.titulo(ctx, "Casos (el más reciente primero)"))
            val lineas = (a.length() - 1 downTo 0).mapNotNull { i ->
                val o = a.optJSONObject(i) ?: return@mapNotNull null
                val n = o.optInt("n")
                "${fecha.format(Date(o.optLong("t")))} · ${o.optString("que")} · ${if (n == 1) "1 video" else "$n videos"}" +
                    o.optString("d").takeIf { it.isNotBlank() }?.let { "\n   $it" }.orEmpty()
            }
            col.addView(UiCasa.texto(ctx, lineas.joinToString("\n"), false))
        }
        DialogoCasa(ctx)
            .setTitle("Feed de Inicio en blanco")
            .setView(col)
            .setPantallaCompleta()
            .setNegativeButton("Borrar registro") { _, _ -> confirmarBorrar(ctx) }
            .setPositiveButton("Cerrar", null)
            .show()
    }

    private fun confirmarBorrar(ctx: Context) {
        DialogoCasa(ctx)
            .setTitle("¿Borrar el registro del vigía?")
            .setMessage("Se pierden los casos apuntados. El vigía sigue comprobando desde cero.")
            .setNegativeButton("Cancelar", null)
            .setPositiveButton("Borrar") { _, _ -> prefs(ctx).edit().remove("registro").apply() }
            .show()
    }
}
