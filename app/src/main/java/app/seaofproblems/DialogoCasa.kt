package app.seaofproblems

import android.content.Context
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog

/**
 * Diálogo/hoja PROPIO de la app (reemplaza a AlertDialog de serie y a PopupMenu): paleta pastel amanecer, acento #5B54C7,
 * botón principal con placa pastel lila/amanecer y secundarios con el fondo de buscador.
 * Misma forma de uso que AlertDialog.Builder (setTitle/setMessage/setView/setItems/setPositiveButton/...).
 */
class DialogoCasa(private val ctx: Context) {
    private var titulo: String? = null
    private var mensaje: CharSequence? = null
    private var vista: View? = null
    private var items: Array<String>? = null
    private var alElegir: ((Any?, Int) -> Unit)? = null
    private var cancelable = true
    private class Boton(val texto: String, val accion: ((Any?, Int) -> Unit)?, val cierra: Boolean)
    private var positivo: Boton? = null
    private var negativo: Boton? = null
    private var neutro: Boton? = null
    private var alMostrar: (() -> Unit)? = null
    private var hoja: BottomSheetDialog? = null
    private var tvMensaje: TextView? = null
    private var btnPositivo: TextView? = null

    companion object { const val BUTTON_POSITIVE = -1 }

    fun setTitle(t: CharSequence?) = apply { titulo = t?.toString() }
    fun setMessage(m: CharSequence?) = apply { mensaje = m; tvMensaje?.text = m }
    fun setView(v: View) = apply { vista = v }
    fun setCancelable(b: Boolean) = apply { cancelable = b }
    private var completa = false
    /** Ocupa toda la pantalla (fondo plano, sin esquinas): para Ajustes, que se siente como pantalla propia. */
    fun setPantallaCompleta() = apply { completa = true }
    private var iconosItems: IntArray? = null
    fun setItems(l: Array<String>, iconos: IntArray? = null, f: (Any?, Int) -> Unit) = apply { items = l; alElegir = f; iconosItems = iconos }
    fun setPositiveButton(t: String, f: ((Any?, Int) -> Unit)?) = apply { positivo = Boton(t, f, true) }
    /** Botón principal que NO cierra el diálogo al tocarlo (p. ej. un formulario que valida antes de cerrar). */
    fun setPositiveButtonSinCerrar(t: String, f: () -> Unit) = apply { positivo = Boton(t, { _, _ -> f() }, false) }
    fun setNegativeButton(t: String, f: ((Any?, Int) -> Unit)?) = apply { negativo = Boton(t, f, true) }
    fun setNeutralButton(t: String, f: ((Any?, Int) -> Unit)?) = apply { neutro = Boton(t, f, true) }
    fun setOnShowListener(f: () -> Unit) = apply { alMostrar = f }
    private var pieFijo = false
    private var cabeceraFija: View? = null
    fun accionesFijas(cabecera: View? = null) = apply { pieFijo = true; cabeceraFija = cabecera }
    fun create() = this
    private var retroceder: (() -> Boolean)? = null
    fun alVolver(f: () -> Boolean) = apply { retroceder = f }
    fun dismiss() { hoja?.dismiss() }
    fun isShowing() = hoja?.isShowing == true
    fun getButton(@Suppress("UNUSED_PARAMETER") cual: Int): TextView? = btnPositivo

    private fun dp(v: Int) = (v * ctx.resources.displayMetrics.density).toInt()
    private fun c(res: Int) = ContextCompat.getColor(ctx, res)

    fun show(): DialogoCasa {
        val h = HojaTv(ctx)
        hoja = h
        retroceder?.let { volver ->
            h.onBackPressedDispatcher.addCallback(h, object : androidx.activity.OnBackPressedCallback(true) {
                override fun handleOnBackPressed() { if (!volver()) h.dismiss() }
            })
        }
        val col = LinearVidrio(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(Estilo.E5), dp(Estilo.E5), dp(Estilo.E5), dp(Estilo.E5))
        }
        val actividad = generateSequence(ctx) { (it as? android.content.ContextWrapper)?.baseContext }.filterIsInstance<android.app.Activity>().firstOrNull()
        col.background = if (actividad is MainActivity && !Tv.esTv(ctx)) actividad.vidrioSop(if (completa) 0 else 24, !completa)
            else if (completa) Estilo.fondoAmanecer(ctx) else Estilo.fondoHoja(ctx)
        if (completa) col.minimumHeight = ctx.resources.displayMetrics.heightPixels
        @Suppress("UNUSED_VARIABLE") val sinUsar = actividad
        titulo?.let { col.addView(TextView(ctx).apply { text = it; textSize = 22f; setTypeface(null, Typeface.BOLD); setTextColor(c(R.color.mar_texto)); setPadding(0, 0, 0, dp(8)) }) }
        if (mensaje != null) {
            tvMensaje = TextView(ctx).apply { text = mensaje; textSize = 15f; setTextColor(c(R.color.mar_texto_suave)); setPadding(0, 0, 0, dp(12)) }
            col.addView(tvMensaje)
        }
        vista?.let { v -> (v.parent as? android.view.ViewGroup)?.removeView(v); col.addView(v) }
        items?.forEachIndexed { i, t ->
            col.addView(TextView(ctx).apply {
                text = t; textSize = 17f; setTextColor(c(R.color.mar_texto)); setPadding(0, dp(14), 0, dp(14))
                iconosItems?.getOrNull(i)?.let { ic ->
                    val d = ContextCompat.getDrawable(ctx, ic)!!.mutate().apply { setTint(c(R.color.mar_texto)); setBounds(0, 0, dp(24), dp(24)) }
                    setCompoundDrawablesRelative(d, null, null, null); compoundDrawablePadding = dp(14); gravity = Gravity.CENTER_VERTICAL
                }
                setOnClickListener { h.dismiss(); alElegir?.invoke(h, i) }
            })
        }
        fun boton(b: Boton, principal: Boolean, cual: Int): TextView = TextView(ctx).apply {
            minimumHeight = dp(50); text = b.texto; textSize = 16f; gravity = Gravity.CENTER; setTypeface(null, Typeface.BOLD)
            setTextColor(c(R.color.mar_texto))
            setBackgroundResource(if (principal) Estilo.degradado() else Estilo.buscador())
            setOnClickListener { b.accion?.invoke(h, cual); if (b.cierra) h.dismiss() }
        }
        val botones = listOfNotNull(
            neutro?.let { boton(it, false, -3) },
            negativo?.let { boton(it, false, -2) },
            positivo?.let { boton(it, true, -1).also { b -> btnPositivo = b } }
        )
        val fijo = pieFijo && !Tv.esTv(ctx) && botones.isNotEmpty()
        if (fijo) {
            val alto = (ctx.resources.configuration.screenHeightDp * .85f).toInt()
            val contenedor = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                background = col.background
            }
            col.background = null
            val altoFijo = if (cabeceraFija == null) 0 else (alto / 4).coerceIn(80, 144)
            cabeceraFija?.let { grafica ->
                (grafica.parent as? android.view.ViewGroup)?.removeView(grafica)
                contenedor.addView(grafica, LinearLayout.LayoutParams(-1, dp(altoFijo)).apply {
                    marginStart = dp(16); marginEnd = dp(16); topMargin = dp(16)
                })
            }
            contenedor.addView(androidx.core.widget.NestedScrollView(ctx).apply {
                addView(col)
            }, LinearLayout.LayoutParams(-1, dp((alto - 84 - altoFijo - (if (altoFijo > 0) 16 else 0)).coerceAtLeast(72))))
            val acciones = LinearLayout(ctx).apply { setPadding(dp(12), dp(8), dp(12), dp(16)) }
            botones.forEachIndexed { i, b ->
                b.textSize = 14f
                b.maxLines = 1
                b.ellipsize = android.text.TextUtils.TruncateAt.END
                b.minimumHeight = dp(48)
                acciones.addView(b, LinearLayout.LayoutParams(0, dp(48), 1f).apply { if (i > 0) marginStart = dp(6) })
            }
            contenedor.addView(acciones)
            h.setContentView(contenedor)
        } else if (botones.isNotEmpty()) {
            val fila = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            botones.forEachIndexed { i, b -> fila.addView(b, LinearLayout.LayoutParams(0, dp(48), 1f).apply { if (i > 0) marginStart = dp(8) }) }
            col.addView(fila, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
        }
        if (!fijo) h.setContentView(android.widget.ScrollView(ctx).apply {
            isFillViewport = completa
            // TV: la pantalla completa no estira las filas a 1800 px: columna de ancho de TV, centrada (sin franjas enormes para opciones pequeñas)
            if (completa && Tv.esTv(ctx)) addView(col, android.widget.FrameLayout.LayoutParams((ctx.resources.displayMetrics.density * 760).toInt(), android.view.ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL))
            else addView(col)
        })
        h.setCancelable(cancelable)
        h.setOnShowListener {
            // El contenedor de la hoja no pinta fondo propio: se ven las esquinas y la transparencia del aspecto elegido
            h.findViewById<android.view.View>(com.google.android.material.R.id.design_bottom_sheet)?.setBackgroundColor(android.graphics.Color.TRANSPARENT)
            alMostrar?.invoke()
        }
        if (!Tv.esTv(ctx) && (ctx as? MainActivity)?.reducirMovimiento() == false) {
            col.alpha = 0.65f
            col.translationY = dp(8).toFloat()
            col.animate().alpha(1f).translationY(0f).setDuration(210)
                .setInterpolator(android.view.animation.PathInterpolator(0.2f, 0f, 0f, 1f)).start()
        }
        h.show()
        h.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        if (completa) { h.behavior.skipCollapsed = true; h.behavior.isDraggable = false; h.window?.setLayout(android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.MATCH_PARENT) }
        if (completa && Tv.esTv(ctx)) {   // TV: la pantalla completa lo es de verdad (ancho total y fondo sólido), sin ver lo de detrás
            h.behavior.maxWidth = android.view.ViewGroup.LayoutParams.MATCH_PARENT
            h.window?.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(androidx.core.content.ContextCompat.getColor(ctx, R.color.mar_fondo)))
            h.window?.setDimAmount(0f)
        }
        if (!cancelable) h.behavior.isDraggable = false
        return this
    }
}
