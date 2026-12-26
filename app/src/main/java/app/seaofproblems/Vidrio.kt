package app.seaofproblems

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.view.PixelCopy
import android.view.ViewGroup
import android.widget.AbsListView
import android.widget.LinearLayout
import android.widget.ListAdapter
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.view.SurfaceView
import android.view.View
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import androidx.core.content.ContextCompat
import kotlin.math.max

/**
 * Cristal empañado claro de SOP (2.4): desenfoque simple de fondo + velo lechoso blanco + borde fino + sombra en capas.
 * Sin refracción SDF en bordes ni aros especulares (Liquid Glass retirado).
 * En API < 31 o si el dispositivo es lento degrada a superficie opaca lechosa (#F4F6FB) con la misma sombra en capas.
 */
@SuppressLint("NewApi")
object Vidrio {
    enum class Nivel { DESENFOQUE, SOLIDO }

    /** Verdadero mientras se captura el fondo: las piezas de cristal no se dibujan a sí mismas. */
    @Volatile var capturando = false

    /** Si la captura resulta lenta en este aparato, el cristal baja resolución y radio de desenfoque (pero sigue desenfocando). */
    @Volatile var lento = false
    private var muestras = 0
    private var acumulado = 0.0
    private const val MUESTRAS_JUICIO = 90
    private const val LIMITE_MS = 8.0

    // El efecto nunca desaparece en silencio en Premium: si el aparato va justo, baja la resolución/radio del desenfoque (ver `lento`).
    fun nivel(): Nivel = Nivel.SOLIDO

    fun medir(ms: Double) {
        if (lento) return
        muestras++; acumulado += ms
        if (muestras >= MUESTRAS_JUICIO) {
            android.util.Log.d("Vidrio", "captura media ${"%.2f".format(acumulado / muestras)} ms en $muestras cuadros (limite $LIMITE_MS)")
            if (acumulado / muestras > LIMITE_MS) lento = true
            muestras = 0; acumulado = 0.0
        }
    }

    /** Instala cristal empañado claro con esquinas finas (2–4 dp) y sombra en capas. */
    fun instalar(owner: View, fuente: () -> View?, radiosDp: FloatArray, desenfoqueDp: Float, @Suppress("UNUSED_PARAMETER") refAltoDp: Float, @Suppress("UNUSED_PARAMETER") refCantDp: Float, tinte: Float, sobreVideo: Boolean = false, color: Int? = null): FondoVidrio {
        quitar(owner)
        val finos = FloatArray(radiosDp.size) { if (radiosDp[it] > 0f) radiosDp[it].coerceIn(0f, 4f) + 8f else 0f }
        val d = FondoVidrio(owner, fuente, finos, desenfoqueDp, tinte)
        d.sobreVideo = sobreVideo
        d.color = color
        owner.background = d
        d.enganchar()
        return d
    }

    /** Botón/icono flotante sobre video con placa empañada clara de bordes finos (sin shader especular). */
    fun iconoCristal(v: View) {
        quitarIcono(v)
        val d = v.resources.displayMetrics.density
        v.background = android.graphics.drawable.GradientDrawable().apply {
            cornerRadius = 3f * d
            setColor(Estilo.lechoso(0xB3))
            setStroke(maxOf(1, (0.85f * d).toInt()), ContextCompat.getColor(v.context, R.color.mar_borde))
        }
        if (v is android.widget.ImageView) {
            androidx.core.widget.ImageViewCompat.setImageTintList(
                v, android.content.res.ColorStateList.valueOf(ContextCompat.getColor(v.context, R.color.mar_texto))
            )
        }
    }

    /** Icono directo sin caja: solo la ondulación táctil (zona táctil intacta). */
    fun sinCaja(v: View) {
        val tv = android.util.TypedValue()
        v.context.theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, tv, true)
        v.background = if (tv.resourceId != 0) ContextCompat.getDrawable(v.context, tv.resourceId) else null
    }

    /** Icono sobre video: sin placa, blanco con sombra suave para leerse sobre la imagen. */
    fun iconoSobreVideo(v: View) {
        sinCaja(v)
        if (v is android.widget.ImageView) {
            val base = v.drawable ?: return
            if (base is IconoConSombra) return
            v.imageTintList = null
            v.clearColorFilter()
            v.setImageDrawable(IconoConSombra(base))
        }
    }

    fun quitarIcono(v: View) { if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) v.setRenderEffect(null) }

    fun quitar(owner: View) {
        (owner.background as? FondoVidrio)?.soltar()
    }

    // ----- Video: los Shorts y el reproductor se pintan en una superficie que la captura de vistas no ve;
    // se copia a baja resolución (PixelCopy) para difuminarlo detrás de controles empañados sobre video.
    @Volatile var videoBmp: Bitmap? = null
    @Volatile var videoVista: SurfaceView? = null
    private val hilo = Handler(Looper.getMainLooper())
    private var copiando = false
    private val piezasVideo = java.util.Collections.newSetFromMap(java.util.WeakHashMap<View, Boolean>())
    private var activo = false
    private val ciclo = object : Runnable {
        override fun run() {
            if (!activo) return
            copiarVideo()
            hilo.postDelayed(this, 90)
        }
    }

    fun seguirVideo(v: View) { piezasVideo.add(v) }
    fun iniciarVideo(sv: SurfaceView?) {
        if (nivel() == Nivel.SOLIDO) return
        videoVista = sv
        if (sv != null && !activo) { activo = true; hilo.post(ciclo) }
    }
    fun detenerVideo() { activo = false; videoVista = null; hilo.removeCallbacks(ciclo) }

    private fun copiarVideo() {
        val sv = videoVista ?: return
        if (copiando || !sv.isShown || sv.width < 8 || sv.height < 8 || !sv.holder.surface.isValid) return
        val e = 6
        val bw = max(8, sv.width / e); val bh = max(8, sv.height / e)
        val b = videoBmp?.takeIf { it.width == bw && it.height == bh } ?: Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
        copiando = true
        try {
            PixelCopy.request(sv, b, { r ->
                copiando = false
                if (r == PixelCopy.SUCCESS) { videoBmp = b; piezasVideo.toList().forEach { if (it.isShown) it.invalidate() } }
            }, hilo)
        } catch (_: Throwable) { copiando = false }
    }
}

/** Contenedores lineales de cristal: durante la captura no se pintan ni ellos ni sus hijos. */
class LinearVidrio @JvmOverloads constructor(ctx: Context, attrs: AttributeSet? = null) : LinearLayout(ctx, attrs) {
    override fun draw(canvas: Canvas) {
        if (Vidrio.capturando && !canvas.isHardwareAccelerated) return
        super.draw(canvas)
    }
}

class ListaVidrio @JvmOverloads constructor(ctx: Context, attrs: AttributeSet? = null) : ListaAgrupable(ctx, attrs) {
    override fun draw(canvas: Canvas) {
        if (Vidrio.capturando && !canvas.isHardwareAccelerated) return
        super.draw(canvas)
    }
}

open class ListaAgrupable @JvmOverloads constructor(ctx: Context, attrs: AttributeSet? = null) : android.widget.ListView(ctx, attrs) {
    /** TV: decide si la posición del adaptador es una tarjeta de video que puede ir en una fila de varias. */
    var esTarjetaTv: ((ListAdapter, Int) -> Boolean)? = null
    private var interno: ListAdapter? = null

    /** TV: a dónde va «izquierda» desde la primera columna (el destino activo del riel). null = no sale por izquierda. */
    var destinoIzquierdaTv: (() -> View?)? = null
    /** TV: si «arriba» desde la fila superior puede salir del contenedor hacia una vista superior permitida. */
    var permitirSalirArribaTv: (() -> Boolean)? = null

    private var ultimaPosTv = -1
    private var ultimoCentroXTv = -1
    private var focoEnListaTv = false
    private var reponiendoFocoTv = false

    init {
        if (Tv.esTv(ctx)) Tv.prepararLista(this)
    }

    fun limpiarFocoGuardadoTv() { focoEnListaTv = false }

    private fun hijoDirecto(v: View): View? {
        var cur: View? = v
        while (cur != null && cur.parent !== this) cur = cur.parent as? View
        return cur
    }

    private fun rectEnLista(v: View): android.graphics.Rect? {
        if (!v.isAttachedToWindow || !Tv.dentroDe(v, this)) return null
        val r = android.graphics.Rect(0, 0, v.width, v.height)
        return try { offsetDescendantRectToMyCoords(v, r); r } catch (_: Throwable) { null }
    }

    private fun enfocablesEnVista(v: View, out: MutableList<View>) {
        if (!v.isShown) return
        if (v !is ViewGroup) {
            if (v.isFocusable && v.isEnabled) out.add(v)
            return
        }
        if (v !== this && v !is AbsListView && v.isFocusable && v.isEnabled &&
            (v.isClickable || v.descendantFocusability == ViewGroup.FOCUS_BLOCK_DESCENDANTS)) {
            out.add(v); return
        }
        if (v.descendantFocusability == ViewGroup.FOCUS_BLOCK_DESCENDANTS) return
        for (i in 0 until v.childCount) enfocablesEnVista(v.getChildAt(i), out)
    }

    private fun mejorPorX(candidatos: List<View>, cx: Int): View? {
        if (candidatos.isEmpty()) return null
        if (cx < 0) return candidatos.first()
        return candidatos.minByOrNull { v ->
            val r = rectEnLista(v)
            if (r != null) kotlin.math.abs(r.centerX() - cx) else Int.MAX_VALUE
        } ?: candidatos.first()
    }

    private fun asegurarVisible(v: View) {
        if (height <= 0) return
        val r = rectEnLista(v) ?: return
        val margen = (10 * resources.displayMetrics.density).toInt()
        val topVis = listPaddingTop + margen
        val botVis = (height - listPaddingBottom - margen).coerceAtLeast(topVis + 1)
        val dy = when {
            r.top < topVis -> r.top - topVis
            r.bottom > botVis -> (r.bottom - botVis).coerceAtMost(r.top - topVis)
            else -> 0
        }
        if (dy != 0) scrollListBy(dy)
    }

    private fun enfocarCercanaTv(preferArriba: Boolean = false) {
        if (reponiendoFocoTv || childCount == 0) return
        reponiendoFocoTv = true
        try {
            Tv.prepararFilas(this)   // P1: solo las filas montadas, sin recorrer de nuevo su interior
            val topVis = listPaddingTop
            val botVis = (height - listPaddingBottom).coerceAtLeast(topVis + 1)
            val filasOrdenadas = (0 until childCount).mapNotNull { i ->
                val ch = getChildAt(i)
                val cand = ArrayList<View>()
                enfocablesEnVista(ch, cand)
                if (cand.isEmpty()) null else Triple(i, ch, cand)
            }
            if (filasOrdenadas.isEmpty()) return
            // Prioriza filas dentro del rango visible y más cercanas a la posición previa
            val visibles = filasOrdenadas.filter { (_, ch, _) -> ch.bottom > topVis && ch.top < botVis }
            val grupo = visibles.ifEmpty { filasOrdenadas }
            val elegidaFila = if (ultimaPosTv >= 0) {
                grupo.minByOrNull { (_, ch, _) ->
                    val p = try { getPositionForView(ch) } catch (_: Throwable) { -1 }
                    if (p >= 0) kotlin.math.abs(p - ultimaPosTv) else Int.MAX_VALUE
                }
            } else if (preferArriba) grupo.lastOrNull() else grupo.firstOrNull()
            val target = elegidaFila?.let { (_, _, cand) -> mejorPorX(cand, ultimoCentroXTv) } ?: return
            target.requestFocus()
            asegurarVisible(target)
        } finally {
            reponiendoFocoTv = false
        }
    }

    override fun requestChildFocus(child: View?, focused: View?) {
        super.requestChildFocus(child, focused)
        if (child == null || !Tv.esTv(context)) return
        val p = try { getPositionForView(child) } catch (_: Throwable) { -1 }
        if (p >= 0) ultimaPosTv = p
        val target = focused ?: child
        rectEnLista(target)?.centerX()?.let { ultimoCentroXTv = it }
        focoEnListaTv = true
        post {
            if (!target.isAttachedToWindow || !Tv.dentroDe(target, this)) return@post
            if (target.isFocused || target.hasFocus()) asegurarVisible(target)
        }
    }

    override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: android.graphics.Rect?) {
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
        if (gainFocus && Tv.esTv(context) && findFocus() === this) {
            post { if (findFocus() === this) enfocarCercanaTv(direction == FOCUS_UP) }
        }
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        if (!Tv.esTv(context) || childCount == 0 || reponiendoFocoTv) return
        val winFocus = rootView?.findFocus()
        if (winFocus != null && !Tv.dentroDe(winFocus, this) && winFocus.isAttachedToWindow && winFocus.isShown) {
            focoEnListaTv = false
            return
        }
        if (!focoEnListaTv && !hasFocus()) return
        val f = findFocus()
        val offScreen = if (f != null && f !== this) {
            val rf = rectEnLista(f)
            rf == null || rf.bottom <= listPaddingTop || rf.top >= height - listPaddingBottom
        } else true
        if (f == null || f === this || !f.isAttachedToWindow || !f.isShown || offScreen) {
            post {
                if (!isAttachedToWindow || childCount == 0) return@post
                val wf = rootView?.findFocus()
                if (wf != null && !Tv.dentroDe(wf, this) && wf.isAttachedToWindow && wf.isShown) {
                    focoEnListaTv = false
                    return@post
                }
                enfocarCercanaTv()
            }
        }
    }

    /**
     * TV: encierra y desplaza el foco dentro de la lista/parrilla:
     *  · «izquierda/derecha» caminan por la fila y no escapan por derecha (izquierda solo vuelve al destino explícito si existe);
     *  · «abajo/arriba» avanzan fila a fila manteniendo la columna, desplazan si hay más contenido y aseguran visibilidad completa.
     */
    override fun focusSearch(focused: View?, direction: Int): View? {
        if (!Tv.esTv(context) || focused == null || childCount == 0) return super.focusSearch(focused, direction)
        if (direction == FOCUS_LEFT || direction == FOCUS_RIGHT) {
            val r = super.focusSearch(focused, direction)
            if (r != null && r !== focused && Tv.dentroDe(r, this)) return r
            if (direction == FOCUS_LEFT) {
                destinoIzquierdaTv?.invoke()?.let { dest ->
                    focoEnListaTv = false
                    return dest
                }
            }
            return focused
        }
        if (direction != FOCUS_DOWN && direction != FOCUS_UP) {
            val r = super.focusSearch(focused, direction)
            return if (r != null && Tv.dentroDe(r, this)) r else focused
        }

        val abajo = direction == FOCUS_DOWN
        val step = if (abajo) 1 else -1
        val filaActual = hijoDirecto(focused)
        val idxActual = if (filaActual != null) indexOfChild(filaActual) else -1
        val cx = rectEnLista(focused)?.centerX() ?: ultimoCentroXTv

        // 1. Movimiento vertical dentro de la misma fila/cabecera apilada (p. ej. botones/chips en Perfil, Biblioteca o Canal)
        if (filaActual != null && filaActual.tag != "filaTv" && filaActual.tag != "estanteTv") {
            val r = super.focusSearch(focused, direction)
            if (r != null && r !== focused && Tv.dentroDe(r, filaActual)) {
                asegurarVisible(r)
                return r
            }
        }

        // 2. Siguiente fila ya presente en la lista (incluye parcialmente recortada en el borde)
        if (idxActual >= 0) {
            var j = idxActual + step
            while (j in 0 until childCount) {
                val candFila = getChildAt(j)
                Tv.prepararFila(this, candFila)
                val cand = ArrayList<View>()
                enfocablesEnVista(candFila, cand)
                if (cand.isNotEmpty()) {
                    val elegido = mejorPorX(cand, cx)!!
                    asegurarVisible(elegido)
                    return elegido
                }
                j += step
            }
        }

        // 3. No hay fila enfocable ya montada en esa dirección: desplazar si aún queda lista por recorrer
        val hayMas = if (abajo) {
            lastVisiblePosition < count - 1 || getChildAt(childCount - 1).bottom > height - listPaddingBottom
        } else {
            firstVisiblePosition > 0 || getChildAt(0).top < listPaddingTop
        }
        if (hayMas) {
            val posAnterior = if (filaActual != null) try { getPositionForView(filaActual) } catch (_: Throwable) { -1 } else -1
            val stepScroll = (height / 3).coerceAtLeast(120)
            for (intento in 0 until 5) {
                if (!canScrollList(if (abajo) 1 else -1)) break
                scrollListBy(if (abajo) stepScroll else -stepScroll)
                Tv.prepararFilas(this)
                val filasOrden = if (abajo) (0 until childCount) else (childCount - 1 downTo 0)
                for (k in filasOrden) {
                    val v = getChildAt(k)
                    val p = try { getPositionForView(v) } catch (_: Throwable) { -1 }
                    val esNueva = if (posAnterior >= 0 && p >= 0) {
                        if (abajo) p > posAnterior else p < posAnterior
                    } else v !== filaActual
                    if (!esNueva) continue
                    val cand = ArrayList<View>()
                    enfocablesEnVista(v, cand)
                    if (cand.isNotEmpty()) {
                        val elegido = mejorPorX(cand, cx)!!
                        asegurarVisible(elegido)
                        return elegido
                    }
                }
            }
            return focused
        }

        // 4. Límite absoluto de la lista: abajo nunca escapa; arriba solo si la pantalla permite subir a cabecera superior
        if (!abajo && permitirSalirArribaTv?.invoke() == true) {
            val r = super.focusSearch(focused, FOCUS_UP)
            if (r != null && r !== focused && !Tv.dentroDe(r, this) && focused.nextFocusUpId == r.id) {
                focoEnListaTv = false
                return r
            }
        }
        return focused
    }

    override fun setAdapter(adapter: ListAdapter?) {
        if (Tv.esTv(context)) Tv.prepararLista(this)
        if (Tv.esTv(context) && adapter != null && adapter !is FilasTvAdapter) {
            interno = adapter
            super.setAdapter(FilasTvAdapter(this, adapter))
        } else { interno = null; super.setAdapter(adapter) }
    }

    /** Quien pregunta por el adaptador (clics, posiciones) ve siempre el original, no el agrupador de filas. */
    override fun getAdapter(): ListAdapter? = interno ?: super.getAdapter()
}

/** TV: agrupa tarjetas de video consecutivas en filas de tres (como las filas de YouTube TV); lo demás pasa tal cual. */
class FilasTvAdapter(private val lista: ListaAgrupable, private val base: ListAdapter) : android.widget.BaseAdapter() {
    private val porFila = 3
    private var filas: List<IntArray> = emptyList()   // [inicio, cuántas]
    init {
        reconstruir()
        base.registerDataSetObserver(object : android.database.DataSetObserver() {
            override fun onChanged() { reconstruir(); notifyDataSetChanged(); Tv.rearmar(lista) }
            override fun onInvalidated() { notifyDataSetInvalidated() }
        })
    }
    private fun reconstruir() {
        val f = ArrayList<IntArray>(); var i = 0; val n = base.count
        val es = lista.esTarjetaTv
        while (i < n) {
            if (es != null && es(base, i)) {
                var k = 1
                while (k < porFila && i + k < n && es(base, i + k)) k++
                f.add(intArrayOf(i, k)); i += k
            } else { f.add(intArrayOf(i, 1)); i++ }
        }
        filas = f
    }
    private fun agrupada(p: Int): Boolean { val es = lista.esTarjetaTv; return es != null && es(base, filas[p][0]) }
    override fun getCount() = filas.size
    override fun getItem(position: Int): Any? = base.getItem(filas[position][0])
    override fun getItemId(position: Int) = position.toLong()
    override fun getViewTypeCount() = base.viewTypeCount + 1
    override fun getItemViewType(position: Int): Int {
        if (agrupada(position)) return base.viewTypeCount
        return base.getItemViewType(filas[position][0])
    }
    override fun areAllItemsEnabled() = false
    override fun isEnabled(position: Int) = if (agrupada(position)) true else base.isEnabled(filas[position][0])
    override fun hasStableIds() = false
    override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
        if (!agrupada(position)) {
            val fila = base.getView(filas[position][0], convertView, parent)
            if (Tv.esTv(parent.context)) Tv.limpiarVistaLista(fila)
            return fila
        }
        val (ini, cuantas) = filas[position].let { it[0] to it[1] }
        val d = parent.resources.displayMetrics.density
        val fila = (convertView as? LinearLayout) ?: LinearLayout(parent.context).apply {
            orientation = LinearLayout.HORIZONTAL; clipChildren = false; clipToPadding = false; isBaselineAligned = false
            layoutParams = AbsListView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        fila.isFocusable = false; fila.tag = "filaTv"
        // Se conservan las vistas de la fila: solo se vuelve a poner el contenido. Así el foco no se pierde cuando los datos se refrescan.
        val tarjetas = ArrayList<View>(cuantas)
        for (c in 0 until porFila) {
            val lp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { setMargins((8 * d).toInt(), 0, (8 * d).toInt(), 0) }
            val actual = fila.getChildAt(c)
            if (c >= cuantas) {
                if (actual == null || actual.tag != "vacio") {
                    if (actual != null) fila.removeViewAt(c)
                    fila.addView(View(parent.context).apply { tag = "vacio"; isFocusable = false; isClickable = false }, c, lp)
                } else {
                    actual.isFocusable = false; actual.isClickable = false
                }
                continue
            }
            val pos = ini + c
            val tarjeta = base.getView(pos, actual?.takeIf { it.tag == "tarjeta" }, fila)
            tarjeta.tag = "tarjeta"
            if (tarjeta !== actual) {
                (tarjeta.parent as? ViewGroup)?.removeView(tarjeta)
                if (actual != null) fila.removeViewAt(c)
                fila.addView(tarjeta, c, lp)
            }
            // La tarjeta es UNA parada de foco: avatar, botones y demás hijos no se enfocan (el canal se abre con toque largo)
            if (tarjeta.id == View.NO_ID) tarjeta.id = View.generateViewId()
            tarjeta.isClickable = true; tarjeta.isFocusable = true
            Tv.limpiarVistaLista(tarjeta)
            (tarjeta as? ViewGroup)?.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
            tarjeta.nextFocusUpId = View.NO_ID; tarjeta.nextFocusDownId = View.NO_ID
            tarjeta.setOnClickListener { lista.onItemClickListener?.onItemClick(lista, tarjeta, pos + lista.headerViewsCount, base.getItemId(pos)) }
            tarjeta.setOnLongClickListener { lista.onItemLongClickListener?.onItemLongClick(lista, tarjeta, pos + lista.headerViewsCount, base.getItemId(pos)) ?: false }
            tarjetas.add(tarjeta)
        }
        val rielId = lista.destinoIzquierdaTv?.invoke()?.let { v ->
            if (v.id == View.NO_ID) v.id = View.generateViewId()
            v.id
        } ?: View.NO_ID
        for (i in tarjetas.indices) {
            val t = tarjetas[i]
            t.nextFocusLeftId = if (i > 0) tarjetas[i - 1].id else rielId
            t.nextFocusRightId = if (i + 1 < tarjetas.size) tarjetas[i + 1].id else t.id
        }
        while (fila.childCount > porFila) fila.removeViewAt(fila.childCount - 1)
        return fila
    }
}

class TextoVidrio @JvmOverloads constructor(ctx: Context, attrs: AttributeSet? = null) : android.widget.TextView(ctx, attrs) {
    override fun draw(canvas: Canvas) {
        if (Vidrio.capturando && !canvas.isHardwareAccelerated) return
        super.draw(canvas)
    }
}

class FrameVidrio @JvmOverloads constructor(ctx: Context, attrs: AttributeSet? = null) : FrameLayout(ctx, attrs) {
    override fun draw(canvas: Canvas) {
        if (Vidrio.capturando && !canvas.isHardwareAccelerated) return
        super.draw(canvas)
    }
}

@SuppressLint("NewApi")
class FondoVidrio(
    private val owner: View,
    private val fuente: () -> View?,
    private val radiosDp: FloatArray,
    private val desenfoqueDp: Float,
    private val tinte: Float
) : Drawable() {
    private val ctx = owner.context
    private val d = ctx.resources.displayMetrics.density
    private val handler = Handler(Looper.getMainLooper())
    private val nodo: RenderNode? = if (Build.VERSION.SDK_INT >= 31) RenderNode("vidrio") else null
    private val paintBmp = Paint(Paint.FILTER_BITMAP_FLAG)
    private val paintRelleno = Paint(Paint.ANTI_ALIAS_FLAG)
    private val paintFilo = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val camino = Path()
    private var bmp: Bitmap? = null
    private var tamEfecto = ""
    private var propia = false
    private var obs: ViewTreeObserver? = null
    private fun escala(w: Int, h: Int) = (if (w.toLong() * h > 500_000L) 0.0625f else 0.125f) * (if (Vidrio.lento) 0.6f else 1f)
    private var ultimaCaptura = 0L
    private var capW = 0
    private var capH = 0

    /** Esta pieza flota sobre video: el fondo se toma de la copia del video. */
    var sobreVideo = false

    /** Tinte opcional (p. ej. placa pastel lila para botones); por defecto velo lechoso blanco. */
    var color: Int? = null
    var intensidadSombra = 1f

    /** Opacidad fija del velo para paneles con mucho texto (comentarios, hojas): prima la legibilidad sobre el desenfoque. */
    var velo: Float? = null

    private val rezago = Runnable { propia = mismaVentana(); owner.invalidate() }
    private fun mismaVentana() = owner.rootView === fuente()?.rootView
    private var ultimoRefresco = 0L
    private val pre = ViewTreeObserver.OnPreDrawListener {
        if (!owner.isShown) return@OnPreDrawListener true
        if (propia) { propia = false; return@OnPreDrawListener true }
        val ahora = android.os.SystemClock.uptimeMillis()
        handler.removeCallbacks(rezago); handler.postDelayed(rezago, 140)
        // Tope de refresco: el fondo no necesita recalcularse en cada cuadro (menos CPU/GPU = menos calor)
        if (ahora - ultimoRefresco >= 140) {
            ultimoRefresco = ahora
            propia = mismaVentana()
            owner.invalidate()
        }
        true
    }
    private val adjunto = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) { conectar() }
        override fun onViewDetachedFromWindow(v: View) { desconectar() }
    }

    fun enganchar() {
        owner.addOnAttachStateChangeListener(adjunto)
        if (owner.isAttachedToWindow) conectar()
        if (sobreVideo) Vidrio.seguirVideo(owner)
    }
    fun soltar() { owner.removeOnAttachStateChangeListener(adjunto); desconectar() }
    private fun conectar() {
        desconectar()
        obs = fuente()?.viewTreeObserver?.also { if (it.isAlive) it.addOnPreDrawListener(pre) }
    }
    private fun desconectar() {
        obs?.let { if (it.isAlive) it.removeOnPreDrawListener(pre) }
        obs = null
        handler.removeCallbacks(rezago)
    }

    private fun radiosPx(): FloatArray {
        val tope = minOf(bounds.width(), bounds.height()) / 2f
        return FloatArray(4) { minOf(radiosDp[it] * d, tope) }
    }

    private fun trazar(r: RectF) {
        val a = radiosPx()
        camino.reset()
        camino.addRoundRect(r, floatArrayOf(a[0], a[0], a[1], a[1], a[2], a[2], a[3], a[3]), Path.Direction.CW)
    }

    override fun getOutline(outline: Outline) {
        val b = bounds
        if (b.isEmpty) return
        trazar(RectF(b))
        outline.alpha = 0.75f
        if (Build.VERSION.SDK_INT >= 30) outline.setPath(camino) else @Suppress("DEPRECATION") outline.setConvexPath(camino)
    }

    private fun solido(canvas: Canvas) {
        val b = RectF(bounds)
        val r = radiosPx()
        Estilo.dibujarSombraEnCapas(canvas, b, r, d, intensidadSombra)
        trazar(b)
        val base = color ?: ContextCompat.getColor(ctx, R.color.mar_superficie)
        paintRelleno.color = base or (0xFF shl 24)
        canvas.drawPath(camino, paintRelleno)
        paintFilo.strokeWidth = maxOf(1f, 0.85f * d)
        paintFilo.color = ContextCompat.getColor(ctx, R.color.mar_borde)
        canvas.drawPath(camino, paintFilo)
    }

    private fun capturar(w: Int, h: Int): Bitmap? {
        val esc = escala(w, h)
        val bw = max(2, (w * esc).toInt()); val bh = max(2, (h * esc).toInt())
        val b = bmp?.takeIf { it.width == bw && it.height == bh } ?: Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888).also { bmp = it }
        val c = Canvas(b)
        c.drawColor(ContextCompat.getColor(ctx, R.color.mar_fondo))
        val a = IntArray(2); owner.getLocationOnScreen(a)
        if (sobreVideo) {
            val v = Vidrio.videoBmp; val sv = Vidrio.videoVista
            if (v != null && sv != null && sv.isShown) {
                val s = IntArray(2); sv.getLocationOnScreen(s)
                val fx = v.width / sv.width.toFloat(); val fy = v.height / sv.height.toFloat()
                val x0 = (a[0] - s[0]) * fx; val y0 = (a[1] - s[1]) * fy
                val src = Rect(x0.toInt().coerceIn(0, v.width - 1), y0.toInt().coerceIn(0, v.height - 1),
                    (x0 + w * fx).toInt().coerceIn(1, v.width), (y0 + h * fy).toInt().coerceIn(1, v.height))
                if (src.width() > 0 && src.height() > 0) c.drawBitmap(v, src, Rect(0, 0, bw, bh), paintBmp)
                return b
            }
        }
        val f = fuente() ?: return null
        if (!f.isAttachedToWindow) return null
        val s = IntArray(2); f.getLocationOnScreen(s)
        c.scale(bw / w.toFloat(), bh / h.toFloat())
        c.translate(-(a[0] - s[0]).toFloat(), -(a[1] - s[1]).toFloat())
        Vidrio.capturando = true
        try { f.draw(c) } catch (_: Throwable) { return null } finally { Vidrio.capturando = false }
        return b
    }

    override fun draw(canvas: Canvas) {
        if (Vidrio.capturando || !canvas.isHardwareAccelerated) return
        val b = bounds
        if (b.isEmpty) return
        val nivel = Vidrio.nivel()
        val nd = nodo
        if (nivel == Vidrio.Nivel.SOLIDO || nd == null) { solido(canvas); return }
        val w = b.width(); val h = b.height()
        val t0 = System.nanoTime()
        // La captura (dibujar toda la ventana a escala mínima) es lo caro: se reutiliza entre cuadros y solo se refresca cada ~130 ms.
        // Así el deslizamiento y la animación del dock no se atropellan.
        val ahora = android.os.SystemClock.uptimeMillis()
        val previa = bmp
        val bm = if (previa != null && capW == w && capH == h && ahora - ultimaCaptura < 130) previa
            else (capturar(w, h)?.also { ultimaCaptura = ahora; capW = w; capH = h }) ?: run { solido(canvas); return }

        // Desenfoque simple de fondo (cristal empañado claro, sin refracción de borde)
        val clave = "$w×$h×${nivel.name}×${Vidrio.lento}"
        if (clave != tamEfecto) {
            tamEfecto = clave
            val bl = (desenfoqueDp * d * (if (Vidrio.lento) 0.6f else 1f)).coerceAtLeast(1f)
            nd.setRenderEffect(RenderEffect.createBlurEffect(bl, bl, Shader.TileMode.CLAMP))
        }
        val rf = RectF(b)
        val radios = radiosPx()
        Estilo.dibujarSombraEnCapas(canvas, rf, radios, d, intensidadSombra)

        nd.setPosition(b.left, b.top, b.right, b.bottom)
        val rc = nd.beginRecording(w, h)
        rc.drawBitmap(bm, null, Rect(0, 0, w, h), paintBmp)
        nd.endRecording()

        trazar(rf)
        canvas.save()
        canvas.clipPath(camino)
        canvas.drawRenderNode(nd)
        val base = color ?: Estilo.lechoso()
        // Velo lechoso ligero: el contenido de detrás debe verse desenfocado a simple vista (texto e iconos navy siguen legibles)
        val alfaVelo = ((velo ?: (tinte * 0.70f).coerceIn(0.30f, 0.56f)) * 255).toInt()
        paintRelleno.color = (base and 0x00FFFFFF) or (alfaVelo shl 24)
        canvas.drawPath(camino, paintRelleno)
        canvas.restore()

        paintFilo.strokeWidth = maxOf(1f, 0.85f * d)
        paintFilo.color = ContextCompat.getColor(ctx, R.color.mar_borde)
        canvas.drawPath(camino, paintFilo)
        Vidrio.medir((System.nanoTime() - t0) / 1_000_000.0)
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(colorFilter: ColorFilter?) {}
    @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT
}

/** Puente para que las tarjetas de las listas (adaptador anidado) abran el canal al tocar su logo. */
object PuenteTarjetas {
    @Volatile var alAvatar: ((ItemLista) -> Unit)? = null
}

/** Dibuja el icono en blanco con una sombra suave debajo (ignora tintes externos). */
class IconoConSombra(base: Drawable) : Drawable() {
    private val icono = (base.constantState?.newDrawable() ?: base).mutate().also { it.setTint(0xFFFFFFFF.toInt()) }
    private val sombra = (base.constantState?.newDrawable() ?: base).mutate()
    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.isEmpty) return
        val ins = (b.width() * 0.06f).toInt()
        val dy = maxOf(1, (b.height() * 0.045f).toInt())
        val r = Rect(b.left + ins, b.top + ins, b.right - ins, b.bottom - ins)
        sombra.setTint(0x40000000)
        sombra.setBounds(r.left, r.top + dy * 2, r.right, r.bottom + dy * 2); sombra.draw(canvas)
        sombra.setTint(0x66000000)
        sombra.setBounds(r.left, r.top + dy, r.right, r.bottom + dy); sombra.draw(canvas)
        icono.setBounds(r); icono.draw(canvas)
    }
    override fun getIntrinsicWidth() = icono.intrinsicWidth
    override fun getIntrinsicHeight() = icono.intrinsicHeight
    override fun setAlpha(alpha: Int) { icono.alpha = alpha }
    override fun setColorFilter(colorFilter: ColorFilter?) {}
    @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT
}
