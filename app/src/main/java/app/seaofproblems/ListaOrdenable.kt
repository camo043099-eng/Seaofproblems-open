package app.seaofproblems

import android.content.Context
import android.graphics.Canvas
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView

/**
 * Lista reordenable por arrastre (Parte 3, pieza 2): cada fila lleva un asa vectorial (caja 44 dp, icono 24 dp); arrastrarla
 * cambia el orden al momento. Sirve para las listas propias y para la parte manual de la cola. Solo AndroidX RecyclerView.
 *
 * [alReordenar] recibe el orden nuevo al soltar. [alQuitar] (opcional) añade un ⋮ por fila con esa única acción (p. ej.
 * «Quitar de la cola»). Las filas con [fija] verdadero (la que está sonando) no se mueven.
 */
object ListaOrdenable {
    fun crear(
        ctx: Context,
        items: List<ItemLista>,
        cargarImagen: (ImageView, String?) -> Unit,
        alReordenar: (List<ItemLista>) -> Unit,
        textoQuitar: String? = null,
        alQuitar: ((ItemLista) -> Unit)? = null,
        alTocar: ((ItemLista) -> Unit)? = null,
        resaltarUrl: String? = null
    ): RecyclerView {
        val datos = items.toMutableList()
        val d = ctx.resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        val rv = RecyclerView(ctx)
        rv.layoutManager = LinearLayoutManager(ctx)
        lateinit var ayudante: ItemTouchHelper

        class Fila(val raiz: LinearLayout, val asa: ImageView, val mini: ImageView, val titulo: TextView, val sub: TextView, val mas: ImageView) :
            RecyclerView.ViewHolder(raiz)

        val adaptador = object : RecyclerView.Adapter<Fila>() {
            override fun onCreateViewHolder(padre: ViewGroup, tipo: Int): Fila {
                val raiz = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                    layoutParams = RecyclerView.LayoutParams(-1, dp(60))
                }
                val asa = ImageView(ctx).apply {
                    setImageResource(R.drawable.ic_op_asa); setColorFilter(ContextCompat.getColor(ctx, R.color.mar_texto_suave))
                    scaleType = ImageView.ScaleType.CENTER; contentDescription = "Arrastrar para reordenar"
                }
                raiz.addView(asa, LinearLayout.LayoutParams(dp(44), dp(44)))
                val mini = ImageView(ctx).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP; clipToOutline = true; setBackgroundColor(ContextCompat.getColor(ctx, R.color.mar_borde))
                    outlineProvider = object : android.view.ViewOutlineProvider() { override fun getOutline(v: View, o: android.graphics.Outline) { o.setRoundRect(0, 0, v.width, v.height, (10 * android.content.res.Resources.getSystem().displayMetrics.density)) } }
                }
                raiz.addView(mini, LinearLayout.LayoutParams(dp(44), dp(44)).apply { marginStart = dp(4) })
                val tx = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
                val titulo = TextView(ctx).apply { textSize = 15f; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END; setTextColor(ContextCompat.getColor(ctx, R.color.mar_texto)) }
                val sub = TextView(ctx).apply { textSize = 12f; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END; setTextColor(ContextCompat.getColor(ctx, R.color.mar_texto_suave)) }
                tx.addView(titulo); tx.addView(sub)
                raiz.addView(tx, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(12) })
                val mas = ImageView(ctx).apply {
                    setImageResource(R.drawable.ic_op_tres_puntos); setColorFilter(ContextCompat.getColor(ctx, R.color.mar_texto_suave))
                    scaleType = ImageView.ScaleType.CENTER; contentDescription = "Opciones"
                    visibility = if (alQuitar != null) View.VISIBLE else View.GONE
                }
                raiz.addView(mas, LinearLayout.LayoutParams(dp(44), dp(44)))
                val f = Fila(raiz, asa, mini, titulo, sub, mas)
                asa.setOnTouchListener { v, e ->
                    if (e.actionMasked == MotionEvent.ACTION_DOWN) {
                        ayudante.startDrag(f)
                        // Solo se bloquea a los ANTECESORES de la lista (hoja, scroll): si se bloqueara a la propia RecyclerView,
                        // ItemTouchHelper no vería los movimientos y el elemento no se desplazaría
                        rv.parent?.requestDisallowInterceptTouchEvent(true)
                    }
                    false
                }
                return f
            }

            override fun getItemCount() = datos.size

            override fun onBindViewHolder(f: Fila, pos: Int) {
                val it = datos[pos]
                f.titulo.text = it.titulo
                f.sub.text = listOfNotNull(it.canal?.takeIf { c -> c.isNotBlank() }, if (it.esMusica) "Música" else "Video",
                    if (it.duracionSeg > 0) "%d:%02d".format(it.duracionSeg / 60, it.duracionSeg % 60) else null).joinToString(" · ")
                cargarImagen(f.mini, it.miniaturaVista)
                f.raiz.setOnClickListener { _ -> alTocar?.invoke(it) }
                // El ítem recién agregado se resalta un instante
                f.raiz.background = null
                if (resaltarUrl != null && it.url == resaltarUrl) {
                    val va = android.animation.ValueAnimator.ofInt(110, 0).apply {
                        duration = 1600
                        addUpdateListener { a -> f.raiz.setBackgroundColor((a.animatedValue as Int shl 24) or (ContextCompat.getColor(ctx, R.color.mar_acento) and 0xFFFFFF)) }
                    }
                    va.start()
                }
                f.mas.setOnClickListener { _ ->
                    if (alQuitar != null) DialogoCasa(ctx).setTitle(it.titulo)
                        .setItems(arrayOf(textoQuitar ?: "Quitar")) { _, _ ->
                            val i = datos.indexOfFirst { x -> x === it }
                            if (i >= 0) { datos.removeAt(i); notifyItemRemoved(i); alQuitar(it); alReordenar(datos.toList()) }
                        }.show()
                }
            }
        }
        rv.adapter = adaptador
        ayudante = ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(ItemTouchHelper.UP or ItemTouchHelper.DOWN, 0) {
            override fun isLongPressDragEnabled() = false
            override fun onMove(r: RecyclerView, de: RecyclerView.ViewHolder, a: RecyclerView.ViewHolder): Boolean {
                val i = de.adapterPosition; val j = a.adapterPosition
                if (i < 0 || j < 0) return false
                datos.add(j, datos.removeAt(i))
                adaptador.notifyItemMoved(i, j)
                return true
            }
            override fun onSwiped(v: RecyclerView.ViewHolder, dir: Int) {}
            override fun onSelectedChanged(v: RecyclerView.ViewHolder?, estado: Int) {
                super.onSelectedChanged(v, estado)
                if (estado == ItemTouchHelper.ACTION_STATE_DRAG) v?.itemView?.alpha = 0.85f
            }
            override fun clearView(r: RecyclerView, v: RecyclerView.ViewHolder) {
                super.clearView(r, v)
                v.itemView.alpha = 1f
                alReordenar(datos.toList())   // el orden nuevo se persiste al soltar
            }
            override fun onChildDraw(c: Canvas, r: RecyclerView, v: RecyclerView.ViewHolder, dx: Float, dy: Float, estado: Int, activo: Boolean) {
                super.onChildDraw(c, r, v, 0f, dy, estado, activo)
            }
        })
        ayudante.attachToRecyclerView(rv)
        return rv
    }
}
