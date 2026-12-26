package app.seaofproblems.plus

import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.Drawable
import android.os.SystemClock
import android.text.TextUtils
import android.view.*
import android.widget.*
import androidx.activity.OnBackPressedCallback
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.core.graphics.ColorUtils
import androidx.media3.common.Player
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import app.seaofproblems.*
import kotlin.math.abs

/** Capa de la sesión activa. Solo se redibuja el fragmento que está sonando. */
internal class LetraInmersiva(
    private val act: MainActivity,
    private val motor: Player,
    private val arte: ImageView,
    private val reducir: Boolean,
    private val datos: () -> EstadoLetraPlus?,
    private val traducir: () -> Unit,
    private val ajustar: (Double) -> Unit
) : FrameLayout(act) {
    private fun dp(n: Int) = (resources.displayMetrics.density * n + .5f).toInt()
    private val tinta = act.getColor(R.color.mar_texto)
    private val azul = act.getColor(R.color.mar_acento)
    private val suave = act.getColor(R.color.mar_texto_suave)
    private val fondo = act.getColor(R.color.mar_fondo)
    private var estado: EstadoLetraPlus? = null
    private var lineas: List<Letras.Linea> = emptyList()
    private var tiempos = false
    private var segundo = 0.0
    private var activa = -1
    private var manualHasta = 0L
    private var cerrando = false
    private var arrastre = false
    private val automatico = act.getSharedPreferences("vista_letra", 0).getBoolean("ocultar", true)
    private var ultimoToque = SystemClock.uptimeMillis()
    private var tocando = false
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        tocando = ev.actionMasked != MotionEvent.ACTION_UP && ev.actionMasked != MotionEvent.ACTION_CANCEL
        ultimoToque = SystemClock.uptimeMillis()
        return super.dispatchTouchEvent(ev)
    }
    private var sonido = false
    private var acento = azul
    private val volver = object : OnBackPressedCallback(true) {
        override fun handleOnBackPressed() = cerrar()
    }
    private val columna = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
    private val lista = RecyclerView(act)
    private val gestor = LinearLayoutManager(act)
    private val controles = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
    private val titulo = texto(16f, true)
    private val artista = texto(13f)
    private val portada = ImageView(act)
    private val avance = SeekBar(act)
    private val posicion = texto(12f)
    private val duracion = texto(12f)
    private val traduccion = texto(14f, true)
    private val ajuste = texto(14f, true)
    private val aviso = texto(18f, true)
    private val play = icono(R.drawable.ic_mus_play, "Reproducir") { pulsar(R.id.btnMusPlay) }
    private val vista = texto(14f, true)
    private val adaptador = Filas()

    private fun texto(tam: Float, negrita: Boolean = false) = TextView(act).apply {
        textSize = tam
        setTextColor(if (negrita) tinta else suave)
        if (negrita) setTypeface(null, Typeface.BOLD)
        gravity = Gravity.CENTER_VERTICAL
    }
    private fun pulsar(id: Int) { act.findViewById<View>(id)?.performClick() }
    private fun icono(id: Int, nombre: String, accion: () -> Unit) = ImageView(act).apply {
        setImageResource(id)
        setColorFilter(tinta)
        contentDescription = nombre
        setPadding(dp(12), dp(12), dp(12), dp(12))
        setOnClickListener { accion() }
    }
    private fun fila() = LinearLayout(act).apply { gravity = Gravity.CENTER }
    private fun peso(h: Int = -2) = LinearLayout.LayoutParams(0, h, 1f)
    private fun pildora() = GradientDrawable().apply {
        setColor(act.getColor(R.color.mar_superficie))
        setStroke(dp(1), act.getColor(R.color.mar_borde))
        cornerRadius = dp(28).toFloat()
    }

    fun abrir() {
        val raiz = act.findViewById<ConstraintLayout>(R.id.main)
        if (raiz.findViewWithTag<View>("letra_inmersiva") != null) return
        tag = "letra_inmersiva"
        elevation = dp(32).toFloat()
        isClickable = true
        isFocusable = true
        setBackgroundColor(fondo)
        addView(columna, LayoutParams(-1, -1))
        val cab = fila().apply { setPadding(dp(4), dp(10), dp(12), dp(10)) }
        cab.addView(icono(R.drawable.ic_mus_abajo, "Volver a la portada") { cerrar() }, dp(48), dp(48))
        portada.scaleType = ImageView.ScaleType.CENTER_CROP
        portada.background = pildora().apply { cornerRadius = dp(12).toFloat() }
        portada.clipToOutline = true
        portada.setOnClickListener { cerrar() }
        cab.addView(portada, dp(48), dp(48))
        val rotulos = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), 0, dp(6), 0)
            for (v in listOf(titulo, artista)) {
                v.maxLines = 1
                v.ellipsize = TextUtils.TruncateAt.END
                addView(v)
            }
        }
        cab.addView(rotulos, peso())
        vista.apply {
            background = pildora()
            gravity = Gravity.CENTER
            text = "Ampliar"
            setOnClickListener { mostrarControles(controles.visibility != VISIBLE) }
        }
        cab.addView(vista, dp(86), dp(48))
        columna.addView(cab)
        lista.apply {
            layoutManager = gestor
            adapter = adaptador
            itemAnimator = null
            setHasFixedSize(true)
            overScrollMode = OVER_SCROLL_NEVER
            clipToPadding = false
            setPadding(dp(24), dp(24), dp(24), dp(24))
            addOnScrollListener(object : RecyclerView.OnScrollListener() {
                override fun onScrollStateChanged(rv: RecyclerView, nuevo: Int) {
                    if (nuevo == RecyclerView.SCROLL_STATE_DRAGGING) {
                        manualHasta = Long.MAX_VALUE
                        mostrarControles(true)
                    } else if (nuevo == RecyclerView.SCROLL_STATE_IDLE && manualHasta == Long.MAX_VALUE) {
                        manualHasta = SystemClock.uptimeMillis() + 4000
                    }
                }
            })
        }
        columna.addView(lista, LinearLayout.LayoutParams(-1, 0, 1f))
        aviso.gravity = Gravity.CENTER
        columna.addView(aviso, LinearLayout.LayoutParams(-1, 0, 1f))
        construirControles()
        columna.addView(controles)
        raiz.addView(this, ConstraintLayout.LayoutParams(-1, -1))
        act.onBackPressedDispatcher.addCallback(act, volver)
        if (!reducir) {
            alpha = 0f
            translationY = dp(26).toFloat()
            animate().alpha(1f).translationY(0f).setDuration(240).start()
        }
        post(pulso)
    }

    private fun construirControles() {
        controles.setPadding(dp(16), 0, dp(16), dp(10))
        val herramientas = fila()
        traduccion.apply {
            background = pildora()
            gravity = Gravity.CENTER
            setOnClickListener { traducir() }
        }
        herramientas.addView(traduccion, peso(dp(48)))
        fun paso(s: String, cambio: Double) = texto(22f, true).apply {
            text = s
            gravity = Gravity.CENTER
            contentDescription = if (cambio < 0) "Retrasar letra" else "Adelantar letra"
            setOnClickListener { ajustar(cambio); manualHasta = 0; activa = -2 }
        }
        herramientas.addView(paso("−", -.1), dp(48), dp(48))
        ajuste.gravity = Gravity.CENTER
        herramientas.addView(ajuste, dp(66), dp(48))
        herramientas.addView(paso("+", .1), dp(48), dp(48))
        controles.addView(herramientas)
        val linea = fila()
        linea.addView(posicion, dp(46), dp(48))
        avance.max = 1000
        avance.contentDescription = "Posición"
        avance.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onStartTrackingTouch(bar: SeekBar) { arrastre = true }
            override fun onProgressChanged(bar: SeekBar, valor: Int, usuario: Boolean) {
                if (usuario && motor.duration > 0) posicion.text = tiempo(motor.duration * valor / 1000)
            }
            override fun onStopTrackingTouch(bar: SeekBar) {
                if (motor.duration > 0) motor.seekTo(motor.duration * bar.progress / 1000)
                arrastre = false
                manualHasta = 0
                activa = -2
            }
        })
        linea.addView(avance, peso(dp(48)))
        linea.addView(duracion, dp(46), dp(48))
        controles.addView(linea)
        val acciones = fila()
        acciones.addView(icono(R.drawable.ic_op_ecualizador, "Ecualizador") {
            act.findViewById<ViewGroup>(R.id.main).findViewWithTag<View>("btn_mus_eq")?.performClick()
        }, peso(dp(50)))
        acciones.addView(icono(R.drawable.ic_mus_prev, "Anterior") { pulsar(R.id.btnMusPrev) }, peso(dp(50)))
        play.background = pildora()
        acciones.addView(play, dp(64), dp(56))
        acciones.addView(icono(R.drawable.ic_mus_next, "Siguiente") { pulsar(R.id.btnMusNext) }, peso(dp(50)))
        acciones.addView(icono(R.drawable.ic_op_cola, "Cola") { pulsar(R.id.btnMusCola) }, peso(dp(50)))
        controles.addView(acciones)
    }

    private fun mostrarControles(mostrar: Boolean) {
        if (mostrar == (controles.visibility == VISIBLE)) return
        vista.text = if (mostrar) "Ampliar" else "Controles"
        controles.visibility = if (mostrar) VISIBLE else GONE
        if (!reducir && mostrar) {
            controles.alpha = 0f
            controles.translationY = dp(18).toFloat()
            controles.animate().alpha(1f).translationY(0f).setDuration(200).start()
        }
    }

    private fun tiempo(ms: Long): String {
        val s = ms.coerceAtLeast(0) / 1000
        return "${s / 60}:${(s % 60).toString().padStart(2, '0')}"
    }

    private var ultimaPos = -1L
    private var ultimoArte: Drawable? = null
    private fun actualizar(e: EstadoLetraPlus) {
        val previo = estado
        estado = e
        if (previo?.item?.url != e.item.url || previo.acento != e.acento) {
            titulo.text = e.item.titulo
            artista.text = e.item.canal
            acento = e.acento.takeIf { Color.alpha(it) == 255 && ColorUtils.calculateContrast(it, fondo) >= 4.5 } ?: azul
            val superior = ColorUtils.blendARGB(fondo, acento, .14f)
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(superior, fondo, act.getColor(R.color.pastel_menta)))
            manualHasta = 0
            ultimaPos = -1
        }
        if (ultimoArte !== arte.drawable) {
            ultimoArte = arte.drawable
            portada.setImageDrawable(ultimoArte?.constantState?.newDrawable()?.mutate())
        }
        if (previo == null || previo.lineas !== e.lineas || previo?.plana != e.plana || previo.traducciones !== e.traducciones || previo.item.url != e.item.url) {
            tiempos = e.lineas.isNotEmpty()
            lineas = if (tiempos) e.lineas else e.plana.orEmpty().lineSequence().filter { it.isNotBlank() }
                .map { Letras.Linea(0.0, it) }.toList()
            aviso.visibility = if (lineas.isEmpty()) VISIBLE else GONE
            lista.visibility = if (lineas.isEmpty()) GONE else VISIBLE
            controles.getChildAt(0).visibility = if (tiempos) VISIBLE else GONE
            activa = -2
            adaptador.notifyDataSetChanged()
            if (!tiempos) gestor.scrollToPositionWithOffset(0, 0)
        }
        if (aviso.text != e.estado) aviso.text = e.estado
        val boton = when {
            e.traducciones != null -> "Solo original"
            e.accionTraduccion == "Solo original" -> "Doble línea"
            else -> e.accionTraduccion
        }
        if (traduccion.text != boton) traduccion.text = boton
        if (previo?.ajuste != e.ajuste) ajuste.text = String.format(java.util.Locale("es"), "%+.1f s", e.ajuste)
        val ms = motor.currentPosition
        val total = motor.duration
        if (ultimaPos / 1000 != ms / 1000 || ultimaPos < 0) {
            if (!arrastre) posicion.text = tiempo(ms)
            duracion.text = if (total > 0) tiempo(total) else "–:––"
        }
        if (ultimaPos < 0 || sonido != motor.playWhenReady) {
            sonido = motor.playWhenReady
            play.setImageResource(if (sonido) R.drawable.ic_mus_pause else R.drawable.ic_mus_play)
            play.contentDescription = if (sonido) "Pausar" else "Reproducir"
        }
        ultimaPos = ms
        if (!arrastre && total > 0) avance.progress = (ms * 1000 / total).toInt()
        if (!tiempos) return
        segundo = ms / 1000.0 + Letras.ADELANTO + e.ajuste
        val i = Letras.lineaActual(lineas, segundo)
        val reanudar = manualHasta != 0L && SystemClock.uptimeMillis() >= manualHasta
        if (reanudar) manualHasta = 0
        if (i != activa || reanudar) {
            val salto = activa < 0 || abs(i - activa) > 2
            activa = i
            for (k in 0 until lista.childCount) {
                (lista.getChildViewHolder(lista.getChildAt(k)) as Fila).enfocar(!salto && !reducir)
            }
            val destino = i.coerceAtLeast(0)
            if (manualHasta == 0L) {
                val v = gestor.findViewByPosition(destino)
                if (salto || reducir || v == null) gestor.scrollToPositionWithOffset(destino, 0)
                else lista.smoothScrollBy(0, v.top - lista.paddingTop, android.view.animation.DecelerateInterpolator(), 360)
            }
        }
        if (i >= 0) (lista.findViewHolderForAdapterPosition(i) as? Fila)?.verso?.pintar()
    }

    private val pulso = object : Runnable {
        override fun run() {
            removeCallbacks(this)
            if (cerrando || !isAttachedToWindow || windowVisibility != VISIBLE) return
            val e = datos() ?: return cerrar()
            actualizar(e)
            val animar = !reducir && motor.isPlaying && lineas.getOrNull(activa)?.palabras?.isNotEmpty() == true
            if (!motor.isPlaying) ultimoToque = SystemClock.uptimeMillis()
            if (automatico && !tocando && !arrastre && controles.visibility == VISIBLE &&
                SystemClock.uptimeMillis() - ultimoToque >= 5000L && !controles.isAccessibilityFocused) {
                val lector = act.getSystemService(android.view.accessibility.AccessibilityManager::class.java)
                if (lector?.isTouchExplorationEnabled != true) mostrarControles(false)
            }
            postDelayed(this, if (animar) 33L else if (motor.isPlaying) 100L else 300L)
        }
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        removeCallbacks(pulso)
        if (visibility == VISIBLE && isAttachedToWindow) post(pulso)
    }
    override fun onDetachedFromWindow() {
        removeCallbacks(pulso)
        volver.remove()
        super.onDetachedFromWindow()
    }
    private fun cerrar() {
        if (cerrando) return
        cerrando = true
        removeCallbacks(pulso)
        volver.remove()
        fun retirar() { (parent as? ViewGroup)?.removeView(this) }
        if (reducir) retirar() else animate().alpha(0f).translationY(dp(24).toFloat()).setDuration(180).withEndAction { retirar() }.start()
    }

    private inner class Filas : RecyclerView.Adapter<Fila>() {
        override fun getItemCount() = lineas.size
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = Fila(LinearLayout(act))
        override fun onBindViewHolder(holder: Fila, position: Int) = holder.cargar(position)
    }

    private inner class Fila(private val caja: LinearLayout) : RecyclerView.ViewHolder(caja) {
        val verso = Verso()
        val sub = texto(17f)
        init {
            caja.orientation = LinearLayout.VERTICAL
            caja.layoutParams = RecyclerView.LayoutParams(-1, -2)
            caja.setPadding(0, dp(11), 0, dp(13))
            caja.addView(verso, -1, -2)
            caja.addView(sub, -1, -2)
            sub.setPadding(0, dp(5), 0, 0)
            caja.setOnClickListener {
                val linea = lineas.getOrNull(adapterPosition) ?: return@setOnClickListener
                if (!tiempos) return@setOnClickListener
                val ajuste = estado?.ajuste ?: 0.0
                motor.seekTo(((linea.t - ajuste) * 1000).toLong().coerceAtLeast(0))
                manualHasta = 0
                activa = -2
                mostrarControles(true)
            }
        }
        fun cargar(i: Int) {
            val ln = lineas[i]
            caja.setPadding(0, dp(11), 0, if (tiempos && i == lineas.lastIndex) lista.height.coerceAtLeast(dp(13)) else dp(13))
            verso.text = ln.txt.ifBlank { "···" }
            verso.reloj = if (ln.palabras.isEmpty()) null else RelojLetra(ln.palabras, lineas.getOrNull(i + 1)?.t)
            sub.text = estado?.traducciones?.getOrNull(i)
            sub.visibility = if (sub.text.isNullOrBlank()) GONE else VISIBLE
            enfocar(false, i)
        }
        fun enfocar(animar: Boolean, i: Int = adapterPosition) {
            val actual = i == activa && tiempos
            val opacidad = when {
                actual || !tiempos -> 1f
                abs(i - activa) == 1 -> .66f
                else -> .56f
            }
            val escala = if (actual || !tiempos) 1f else .95f
            caja.pivotX = 0f
            caja.animate().cancel()
            if (animar) caja.animate().alpha(opacidad).scaleX(escala).scaleY(escala).setDuration(260).start()
            else { caja.alpha = opacidad; caja.scaleX = escala; caja.scaleY = escala }
            verso.activa = actual
            verso.setTextColor(if (actual && (verso.reloj == null || reducir)) acento else tinta)
            sub.setTextColor(if (actual) tinta else suave)
            verso.pintar()
        }
    }

    private inner class Verso : androidx.appcompat.widget.AppCompatTextView(act) {
        var reloj: RelojLetra? = null
        var activa = false
        private var progreso = -1f
        private val recorte = Path()
        private var gradiente: LinearGradient? = null
        init {
            textSize = if (resources.configuration.screenWidthDp < 360) 25f else 29f
            typeface = Typeface.create("sans-serif-black", Typeface.NORMAL)
            setLineSpacing(0f, 1.04f)
            includeFontPadding = false
            breakStrategy = android.text.Layout.BREAK_STRATEGY_SIMPLE
        }
        private var ultimoEntero = -1
        private var ultimoLineaFin = -1
        private var ultimoLimite = -1f
        fun pintar() {
            val nuevo = if (activa && !reducir) reloj?.avance(segundo) ?: -1f else -1f
            if (nuevo == progreso) return
            if (nuevo >= 0f && progreso >= 0f && abs(nuevo - progreso) < 0.02f) return
            progreso = nuevo
            invalidate()
        }
        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            gradiente = LinearGradient(0f, 0f, w.coerceAtLeast(1).toFloat(), h.toFloat(),
                intArrayOf(azul, acento, act.getColor(R.color.mar_acento_claro)), null, Shader.TileMode.CLAMP)
            ultimoEntero = -1
        }
        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val l = layout ?: return
            if (!activa || progreso <= 0f || text.isEmpty()) return
            val fin = progreso.coerceAtMost(text.length.toFloat())
            val entero = fin.toInt()
            val lineaAct = if (entero < text.length) l.getLineForOffset(entero) else (l.lineCount - 1).coerceAtLeast(0)
            val limite = if (entero < text.length) {
                val x = l.getPrimaryHorizontal(entero)
                val y = if (l.getLineForOffset(entero + 1) == lineaAct) l.getPrimaryHorizontal(entero + 1)
                    else if (l.getParagraphDirection(lineaAct) == 1) l.getLineRight(lineaAct) else l.getLineLeft(lineaAct)
                x + (y - x) * (fin - entero)
            } else l.getLineRight(lineaAct)
            val guardado = canvas.save()
            if (entero >= text.length || (l.lineCount == 1 && l.getParagraphDirection(0) == 1)) {
                val derecha = if (entero >= text.length) width.toFloat() else limite
                canvas.clipRect(0f, 0f, derecha.coerceAtLeast(0f), height.toFloat())
            } else if (l.getParagraphDirection(lineaAct) == 1 && (0..lineaAct).all { l.getParagraphDirection(it) == 1 }) {
                if (entero != ultimoEntero || lineaAct != ultimoLineaFin || abs(limite - ultimoLimite) > 0.25f) {
                    recorte.reset()
                    if (lineaAct > 0) {
                        recorte.addRect(0f, l.getLineTop(0).toFloat(), width.toFloat(), l.getLineBottom(lineaAct - 1).toFloat(), Path.Direction.CW)
                    }
                    recorte.addRect(0f, l.getLineTop(lineaAct).toFloat(), limite.coerceAtLeast(0f), l.getLineBottom(lineaAct).toFloat(), Path.Direction.CW)
                    ultimoEntero = entero; ultimoLineaFin = lineaAct; ultimoLimite = limite
                }
                canvas.clipPath(recorte)
            } else {
                if (entero != ultimoEntero || lineaAct != ultimoLineaFin || abs(limite - ultimoLimite) > 0.25f) {
                    recorte.reset()
                    if (entero > 0) l.getSelectionPath(0, entero, recorte)
                    if (entero < text.length) {
                        val x = l.getPrimaryHorizontal(entero)
                        recorte.addRect(minOf(x, limite), l.getLineTop(lineaAct).toFloat(), maxOf(x, limite), l.getLineBottom(lineaAct).toFloat(), Path.Direction.CW)
                    }
                    ultimoEntero = entero; ultimoLineaFin = lineaAct; ultimoLimite = limite
                }
                canvas.clipPath(recorte)
            }
            paint.shader = gradiente
            super.onDraw(canvas)
            paint.shader = null
            canvas.restoreToCount(guardado)
        }
    }
}
