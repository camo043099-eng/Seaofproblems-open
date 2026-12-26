package app.seaofproblems

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.text.InputType
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * Punto 1 (SOP): Momentos guardados con nombre propio por perfil y aparato.
 * Permite guardar segundos exactos de un video/canción/Short, listarlos, renombrarlos,
 * borrarlos y volver a abrirlos directamente en `TvReproductorActivity` en ese segundo.
 *
 * En PRO (`!false`) permanece completamente inactivo y oculto.
 */
object MomentosGuardados {

    private const val PREF_BASE = "momentos_guardados"
    private const val CLAVE_LISTA = "lista"
    private const val MAX_MOMENTOS = 200
    private val SUGERENCIAS_RAPIDAS = listOf("Parte favorita", "Volver aquí", "Coro", "Resumen")

    data class Momento(
        val uid: String,
        val id: String,
        val titulo: String,
        val canal: String,
        val miniatura: String,
        val segundoMs: Long,
        val etiqueta: String,
        val guardadoMs: Long = System.currentTimeMillis(),
        val esShort: Boolean = false,
        val esMusica: Boolean = false
    )

    fun disponible(ctx: Context): Boolean =
        true

    private fun prefs(ctx: Context): SharedPreferences = TvFlujo.prefsPerfil(ctx, PREF_BASE)

    fun formatearTiempo(ms: Long): String {
        val totalSeg = (ms.coerceAtLeast(0L) / 1000L)
        val h = totalSeg / 3600L
        val m = (totalSeg % 3600L) / 60L
        val s = totalSeg % 60L
        return if (h > 0L) String.format(Locale.US, "%d:%02d:%02d", h, m, s)
        else String.format(Locale.US, "%d:%02d", m, s)
    }

    fun etiquetaPorDefecto(segundoMs: Long): String = "Momento ${formatearTiempo(segundoMs)}"

    internal fun construirUid(id: String, segundoMs: Long, guardadoMs: Long): String =
        "${id.trim()}@${segundoMs.coerceAtLeast(0L)}_$guardadoMs"

    /**
     * Guarda un momento con nombre propio en el perfil activo de este aparato (solo AVANZADO).
     * Si [etiqueta] va vacía, asigna un nombre legible con la marca de tiempo.
     */
    fun guardar(
        ctx: Context,
        id: String,
        titulo: String,
        canal: String = "",
        miniatura: String = "",
        segundoMs: Long,
        etiqueta: String = "",
        esShort: Boolean = false,
        esMusica: Boolean = false
    ): Momento? {
        if (!disponible(ctx)) return null
        val idLimpio = id.trim()
        if (idLimpio.isBlank()) return null
        val ahora = System.currentTimeMillis()
        val ms = segundoMs.coerceAtLeast(0L)
        val etq = etiqueta.trim().ifBlank { etiquetaPorDefecto(ms) }
        val m = Momento(
            uid = construirUid(idLimpio, ms, ahora),
            id = idLimpio,
            titulo = TvFlujo.limpio(titulo).ifBlank { "Video" },
            canal = TvFlujo.limpio(canal),
            miniatura = miniatura.trim(),
            segundoMs = ms,
            etiqueta = etq,
            guardadoMs = ahora,
            esShort = esShort,
            esMusica = esMusica
        )
        return if (guardar(ctx, m)) m else null
    }

    fun guardar(ctx: Context, momento: Momento): Boolean {
        if (!disponible(ctx)) return false
        if (momento.id.isBlank()) return false
        val p = prefs(ctx)
        val nuevoJson = agregarEnJson(p.getString(CLAVE_LISTA, "[]") ?: "[]", momento)
        p.edit().putString(CLAVE_LISTA, nuevoJson).apply()
        return true
    }

    fun listar(ctx: Context): List<Momento> {
        if (!disponible(ctx)) return emptyList()
        return parsearLista(prefs(ctx).getString(CLAVE_LISTA, "[]") ?: "[]")
    }

    fun listarDeVideo(ctx: Context, id: String): List<Momento> {
        if (!disponible(ctx) || id.isBlank()) return emptyList()
        val buscado = id.trim()
        return listar(ctx).filter { it.id == buscado }
    }

    fun eliminar(ctx: Context, uid: String): Boolean {
        if (!disponible(ctx) || uid.isBlank()) return false
        val p = prefs(ctx)
        val (nuevo, borrado) = eliminarEnJson(p.getString(CLAVE_LISTA, "[]") ?: "[]", uid)
        if (borrado) p.edit().putString(CLAVE_LISTA, nuevo).apply()
        return borrado
    }

    fun eliminar(ctx: Context, id: String, segundoMs: Long): Boolean {
        if (!disponible(ctx) || id.isBlank()) return false
        val seg = segundoMs.coerceAtLeast(0L) / 1000L
        val coincidente = listar(ctx).firstOrNull { it.id == id.trim() && (it.segundoMs / 1000L) == seg } ?: return false
        return eliminar(ctx, coincidente.uid)
    }

    fun renombrar(ctx: Context, uid: String, nuevaEtiqueta: String): Boolean {
        if (!disponible(ctx) || uid.isBlank() || nuevaEtiqueta.isBlank()) return false
        val p = prefs(ctx)
        val (nuevo, cambiado) = renombrarEnJson(p.getString(CLAVE_LISTA, "[]") ?: "[]", uid, nuevaEtiqueta.trim())
        if (cambiado) p.edit().putString(CLAVE_LISTA, nuevo).apply()
        return cambiado
    }

    fun limpiarTodo(ctx: Context) {
        if (!disponible(ctx)) return
        prefs(ctx).edit().remove(CLAVE_LISTA).apply()
    }

    /** Abre el video guardado en `TvReproductorActivity` exactamente desde el segundo guardado. */
    fun abrirMomento(ctx: Context, momento: Momento) {
        if (!disponible(ctx) || momento.id.isBlank()) return
        val seg = (momento.segundoMs / 1000L).toInt().coerceAtLeast(0)
        val tipo = if (momento.esShort) "short" else "video"
        if (ctx is Activity) {
            TvReproductorActivity.abrir(ctx, momento.id, tipo, seg, "", momento.titulo, emptyList(), momento.esMusica)
        } else {
            val i = Intent(ctx, TvReproductorActivity::class.java)
                .putExtra("id", momento.id)
                .putExtra("tipo", tipo)
                .putExtra("seg", seg)
                .putExtra("lista", "")
                .putExtra("titulo", momento.titulo)
                .putExtra("musica", momento.esMusica)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ctx.startActivity(i)
        }
    }

    /**
     * Diálogo simple y cómodo para TV/control remoto: permite elegir un nombre sugerido rápido
     * o escribir una etiqueta propia antes de guardar el segundo actual.
     */
    fun mostrarDialogoGuardar(
        act: Activity,
        id: String,
        titulo: String,
        canal: String = "",
        miniatura: String = "",
        segundoMs: Long,
        esShort: Boolean = false,
        esMusica: Boolean = false,
        alGuardar: ((Momento) -> Unit)? = null
    ) {
        if (!disponible(act) || id.isBlank()) return
        val d = act.resources.displayMetrics.density
        fun px(v: Int) = (v * d).toInt()
        val ms = segundoMs.coerceAtLeast(0L)
        val defecto = etiquetaPorDefecto(ms)
        val col = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, px(4), 0, px(8))
        }
        val campo = EditText(act).apply {
            setText(defecto)
            setSelection(defecto.length)
            hint = "Nombre del momento"
            isSingleLine = true
            textSize = 18f
            setTextColor(ContextCompat.getColor(act, R.color.mar_texto))
            setHintTextColor(ContextCompat.getColor(act, R.color.mar_texto_suave))
            imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            setPadding(px(12), px(10), px(12), px(10))
            setBackgroundResource(Estilo.buscador())
        }
        col.addView(TextView(act).apply {
            text = "${titulo.ifBlank { "Video" }} · ${formatearTiempo(ms)}"
            textSize = 15f
            setTextColor(ContextCompat.getColor(act, R.color.mar_texto_suave))
            setPadding(0, 0, 0, px(10))
        })
        col.addView(campo, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = px(10)
        })
        col.addView(TextView(act).apply {
            text = "Nombres rápidos"
            textSize = 14f
            setTextColor(ContextCompat.getColor(act, R.color.mar_texto_suave))
            setPadding(0, 0, 0, px(6))
        })
        val filaSug = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL }
        for (sug in SUGERENCIAS_RAPIDAS) {
            val chip = TextView(act).apply {
                text = sug
                textSize = 14f
                setTextColor(ContextCompat.getColor(act, R.color.mar_texto))
                setPadding(px(10), px(8), px(10), px(8))
                setBackgroundResource(Estilo.buscador())
                isFocusable = true
                isClickable = true
                setOnClickListener {
                    val txt = "$sug (${formatearTiempo(ms)})"
                    campo.setText(txt)
                    campo.setSelection(txt.length)
                }
            }
            filaSug.addView(chip, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = px(6)
            })
        }
        col.addView(filaSug)

        DialogoCasa(act)
            .setTitle("Guardar momento")
            .setView(col)
            .setPositiveButton("Guardar") { _, _ ->
                val etq = campo.text?.toString()?.trim().orEmpty()
                val guardado = guardar(act, id, titulo, canal, miniatura, ms, etq, esShort, esMusica)
                if (guardado != null) alGuardar?.invoke(guardado)
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    /**
     * Selector accesible en TV con la lista de momentos guardados (o los de un video específico).
     * Desde la lista se puede volver directo al segundo guardado, renombrar o borrar.
     */
    fun mostrarSelector(act: Activity, idVideo: String? = null) {
        if (!disponible(act)) return
        val items = if (idVideo.isNullOrBlank()) listar(act) else listarDeVideo(act, idVideo)
        if (items.isEmpty()) {
            DialogoCasa(act)
                .setTitle("Momentos guardados")
                .setMessage("Todavía no has guardado ningún momento. En el reproductor usa «Guardar momento» para marcar un segundo exacto.")
                .setPositiveButton("Entendido", null)
                .show()
            return
        }
        val etiquetas = items.map { m ->
            val marca = formatearTiempo(m.segundoMs)
            val base = if (m.canal.isNotBlank()) "${m.titulo} · ${m.canal}" else m.titulo
            "${m.etiqueta} ($marca) — $base"
        }.toTypedArray()
        DialogoCasa(act)
            .setTitle("Momentos guardados")
            .setItems(etiquetas) { _, pos ->
                items.getOrNull(pos)?.let { mostrarAccionesMomento(act, it) { mostrarSelector(act, idVideo) } }
            }
            .setNegativeButton("Cerrar", null)
            .show()
    }

    fun mostrarAccionesMomento(act: Activity, m: Momento, alCambiar: () -> Unit) {
        if (!disponible(act)) return
        val tiempo = formatearTiempo(m.segundoMs)
        val opciones = arrayOf("Reproducir desde $tiempo", "Renombrar", "Borrar")
        DialogoCasa(act)
            .setTitle(m.etiqueta)
            .setMessage("${m.titulo}${if (m.canal.isNotBlank()) " · ${m.canal}" else ""} · $tiempo")
            .setItems(opciones) { _, i ->
                when (i) {
                    0 -> abrirMomento(act, m)
                    1 -> mostrarDialogoRenombrar(act, m, alCambiar)
                    2 -> {
                        eliminar(act, m.uid)
                        alCambiar()
                    }
                }
            }
            .setNegativeButton("Volver", null)
            .show()
    }

    private fun mostrarDialogoRenombrar(act: Activity, m: Momento, alCambiar: () -> Unit) {
        val d = act.resources.displayMetrics.density
        val campo = EditText(act).apply {
            setText(m.etiqueta)
            setSelection(m.etiqueta.length)
            isSingleLine = true
            textSize = 18f
            setTextColor(ContextCompat.getColor(act, R.color.mar_texto))
            setPadding((12 * d).toInt(), (10 * d).toInt(), (12 * d).toInt(), (10 * d).toInt())
            setBackgroundResource(Estilo.buscador())
        }
        DialogoCasa(act)
            .setTitle("Renombrar momento")
            .setView(campo)
            .setPositiveButton("Guardar") { _, _ ->
                val nuevo = campo.text?.toString()?.trim().orEmpty()
                if (nuevo.isNotBlank() && renombrar(act, m.uid, nuevo)) alCambiar()
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    // ---------------------------------------------------------------- lógica pura JSON (testable en JVM)

    internal fun parsearLista(jsonTexto: String): List<Momento> = try {
        val arr = JSONArray(jsonTexto)
        val lista = ArrayList<Momento>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optString("id").trim()
            if (id.isBlank()) continue
            val ms = o.optLong("segundoMs", 0L).coerceAtLeast(0L)
            val guardadoMs = o.optLong("guardadoMs", 0L)
            val uid = o.optString("uid").takeIf { it.isNotBlank() } ?: construirUid(id, ms, guardadoMs)
            lista += Momento(
                uid = uid,
                id = id,
                titulo = o.optString("titulo", "Video"),
                canal = o.optString("canal", ""),
                miniatura = o.optString("miniatura", ""),
                segundoMs = ms,
                etiqueta = o.optString("etiqueta").takeIf { it.isNotBlank() } ?: etiquetaPorDefecto(ms),
                guardadoMs = guardadoMs,
                esShort = o.optBoolean("esShort", false),
                esMusica = o.optBoolean("esMusica", false)
            )
        }
        lista.sortedByDescending { it.guardadoMs }
    } catch (_: Exception) {
        emptyList()
    }

    internal fun agregarEnJson(jsonTexto: String, momento: Momento): String {
        val actuales = parsearLista(jsonTexto).toMutableList()
        val seg = momento.segundoMs.coerceAtLeast(0L) / 1000L
        actuales.removeAll { it.uid == momento.uid || (it.id == momento.id && (it.segundoMs / 1000L) == seg) }
        actuales.add(0, momento)
        return serializar(actuales.take(MAX_MOMENTOS))
    }

    internal fun eliminarEnJson(jsonTexto: String, uid: String): Pair<String, Boolean> {
        val actuales = parsearLista(jsonTexto)
        val filtrados = actuales.filterNot { it.uid == uid }
        if (filtrados.size == actuales.size) return jsonTexto to false
        return serializar(filtrados) to true
    }

    internal fun renombrarEnJson(jsonTexto: String, uid: String, nuevaEtiqueta: String): Pair<String, Boolean> {
        val limpio = nuevaEtiqueta.trim()
        if (limpio.isBlank()) return jsonTexto to false
        val actuales = parsearLista(jsonTexto)
        var cambiado = false
        val actualizados = actuales.map {
            if (it.uid == uid) { cambiado = true; it.copy(etiqueta = limpio) } else it
        }
        return if (cambiado) serializar(actualizados) to true else jsonTexto to false
    }

    internal fun serializar(lista: List<Momento>): String {
        val arr = JSONArray()
        for (m in lista) {
            arr.put(JSONObject().apply {
                put("uid", m.uid)
                put("id", m.id)
                put("titulo", m.titulo)
                put("canal", m.canal)
                put("miniatura", m.miniatura)
                put("segundoMs", m.segundoMs.coerceAtLeast(0L))
                put("etiqueta", m.etiqueta)
                put("guardadoMs", m.guardadoMs)
                put("esShort", m.esShort)
                put("esMusica", m.esMusica)
            })
        }
        return arr.toString()
    }
}
