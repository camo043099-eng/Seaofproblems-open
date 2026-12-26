package app.seaofproblems

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.SystemClock
import android.view.View

/**
 * Indicador de carga (Parte 41): un anillo semicircular (arco de 180°, extremos redondeados) que gira 360° cada ~900 ms,
 * lineal e infinito. Todo dibujado por código, sin imágenes ni dependencias.
 *
 *  · Anti-parpadeo: [pedir] solo lo hace visible si a los [retardoMs] ms la carga sigue viva (300 por defecto, 600 en el reproductor); [soltar] lo oculta al instante.
 *  · Tiempo mínimo visible: una vez mostrado se queda al menos [minVisibleMs] ms (500) aunque la carga termine antes: ni destello al aparecer ni parpadeo al irse.
 *  · Con «reducir movimiento» no gira: queda fijo con un pulso suave de opacidad (0,4 ↔ 1,0 en 1,2 s).
 *  · Nunca atrapa toques: no es clickable ni focusable.
 */
class CargandoView(context: Context, tamanoDp: Int, private val color: Int, private val retardoMs: Long = 300L, private val minVisibleMs: Long = 500L) : View(context) {

    /** Si devuelve false la carga ya terminó: el indicador se oculta (y no llega a mostrarse si aún no era visible). */
    var vigilar: (() -> Boolean)? = null

    /** Si devuelve false, el anfitrión no está a la vista (p. ej. la vista de música está minimizada): no se dibuja. */
    var puedeDibujar: (() -> Boolean)? = null

    /** true = «reducir movimiento»; se consulta al hacerse visible. */
    var reducirMovimiento: (() -> Boolean)? = null

    /** Solo para el registro de depuración. */
    var nombre = "?"

    /** Avisa de cuándo el indicador está «ocupado»: desde que se pide hasta que de verdad se retira (incluido su tiempo mínimo visible). */
    var alCambiarOcupado: ((Boolean) -> Unit)? = null

    /** Si devuelve una vista, el indicador se coloca centrado sobre ella (se recalcula en cada fotograma: la vista puede estar animándose). */
    var seguir: (() -> View?)? = null

    private var pedida = false
    private var saliendo = false          // la carga terminó pero se espera al tiempo mínimo visible
    private var visibleDesde = 0L
    private var quieto = false
    private val grosor = 3f * context.resources.displayMetrics.density
    private val area = RectF()
    private val pincel = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = grosor
        this.color = this@CargandoView.color
    }
    private val mostrarYa = Runnable {
        if (!pedida) return@Runnable
        if (vigilar?.invoke() == false) { soltar(); return@Runnable }
        quieto = reducirMovimiento?.invoke() == true
        visibility = VISIBLE
        visibleDesde = SystemClock.uptimeMillis()
        android.util.Log.d("Cargando", "VISIBLE $nombre retardo=$retardoMs tam=${width}x${height} quieto=$quieto")
        postInvalidateOnAnimation()
    }

    private val lado = (tamanoDp * context.resources.displayMetrics.density).toInt()

    init {
        visibility = GONE
        isClickable = false
        isFocusable = false
        isFocusableInTouchMode = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        elevation = 6f * context.resources.displayMetrics.density
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) = setMeasuredDimension(lado, lado)

    /** Pide el indicador: aparece a los [retardoMs] ms (300 por defecto; 600 en el reproductor) si la carga sigue viva. Se puede llamar repetidamente. */
    fun pedir() {
        if (saliendo) { saliendo = false; removeCallbacks(ocultarYa); pedida = true; postInvalidateOnAnimation(); return } // sigue visible: se cancela la salida
        if (pedida) return
        pedida = true
        alCambiarOcupado?.invoke(true)
        removeCallbacks(mostrarYa)
        postDelayed(mostrarYa, retardoMs)
    }

    /** La carga terminó: si aún no era visible se cancela; si lo es, se oculta al cumplirse el tiempo mínimo visible. */
    fun soltar() {
        pedida = false
        removeCallbacks(mostrarYa)
        if (visibility == GONE) { saliendo = false; alCambiarOcupado?.invoke(false); return }
        val restante = minVisibleMs - (SystemClock.uptimeMillis() - visibleDesde)
        if (restante > 0) {
            if (!saliendo) { saliendo = true; removeCallbacks(ocultarYa); postDelayed(ocultarYa, restante) }
        } else ocultarYa.run()
    }

    private val ocultarYa = Runnable {
        saliendo = false
        if (pedida) return@Runnable // volvió a pedirse mientras tanto
        if (visibility != GONE) { visibility = GONE; android.util.Log.d("Cargando", "OCULTO $nombre") }
        alCambiarOcupado?.invoke(false)
    }

    override fun onDraw(canvas: Canvas) {
        if (!pedida && !saliendo) return
        seguir?.invoke()?.takeIf { it.isAttachedToWindow && it.width > 0 }?.let { ancla ->
            val a = IntArray(2); val m = IntArray(2)
            ancla.getLocationOnScreen(a); getLocationOnScreen(m)
            val dx = (a[0] + ancla.width / 2f) - (m[0] + width / 2f)
            val dy = (a[1] + ancla.height / 2f) - (m[1] + height / 2f)
            if (kotlin.math.abs(dx) > 0.5f) translationX += dx
            if (kotlin.math.abs(dy) > 0.5f) translationY += dy
        }
        if (pedida && vigilar?.invoke() == false) { post { soltar() }; return }
        if (puedeDibujar?.invoke() == false) { postInvalidateOnAnimation(); return }
        val m = grosor / 2f + 1f
        area.set(m, m, width - m, height - m)
        val t = SystemClock.uptimeMillis()
        if (quieto) {
            // Fijo, con pulso de opacidad 0,4 ↔ 1,0 cada 1,2 s
            val fase = (t % 1200L) / 1200f
            val a = 0.7f + 0.3f * Math.cos(2.0 * Math.PI * fase).toFloat()
            pincel.alpha = (a * 255f).toInt().coerceIn(0, 255)
            canvas.drawArc(area, 180f, 180f, false, pincel)
        } else {
            pincel.alpha = 255
            val giro = (t % 900L) / 900f * 360f
            canvas.save()
            canvas.rotate(giro, width / 2f, height / 2f)
            canvas.drawArc(area, 0f, 180f, false, pincel)
            canvas.restore()
        }
        postInvalidateOnAnimation()
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(mostrarYa); removeCallbacks(ocultarYa)
        super.onDetachedFromWindow()
    }
}
