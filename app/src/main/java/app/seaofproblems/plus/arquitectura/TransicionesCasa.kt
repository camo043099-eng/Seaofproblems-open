package app.seaofproblems.plus.arquitectura

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.animation.DecelerateInterpolator
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ImageView

/** Rectángulo simple independiente de Android para probar la geometría de vuelo en JVM. */
data class RectSimple(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width: Float get() = (right - left).coerceAtLeast(0f)
    val height: Float get() = (bottom - top).coerceAtLeast(0f)
    val centerX: Float get() = (left + right) * 0.5f
    val centerY: Float get() = (top + bottom) * 0.5f
}

/** Transformación de compositor para volar la portada de origen a destino sin re-layout. */
data class TransformVuelo(
    val startTranslationX: Float,
    val startTranslationY: Float,
    val startScaleX: Float,
    val startScaleY: Float
)

/** Geometría pura de vuelo de portada (100 % probable en JVM). */
object GeometriaVuelo {
    fun calcular(origen: RectSimple, destino: RectSimple): TransformVuelo? {
        if (origen.width <= 1f || origen.height <= 1f || destino.width <= 1f || destino.height <= 1f) {
            return null
        }
        return TransformVuelo(
            startTranslationX = origen.centerX - destino.centerX,
            startTranslationY = origen.centerY - destino.centerY,
            startScaleX = (origen.width / destino.width).coerceIn(0.08f, 4f),
            startScaleY = (origen.height / destino.height).coerceIn(0.08f, 4f)
        )
    }

    fun rectDeVistaEn(vista: View, contenedor: View): RectSimple? {
        if (!vista.isShown || vista.width <= 0 || vista.height <= 0) return null
        val pV = IntArray(2)
        val pC = IntArray(2)
        vista.getLocationInWindow(pV)
        contenedor.getLocationInWindow(pC)
        val l = (pV[0] - pC[0]).toFloat()
        val t = (pV[1] - pC[1]).toFloat()
        return RectSimple(l, t, l + vista.width, t + vista.height)
    }
}

enum class TipoTransicion {
    PESTANA,
    ENTRAR_DETALLE,
    VOLVER
}

/**
 * Animaciones propias de compositor de SOP Open (Kotlin + Views, sin librerías externas).
 * Solo anima `alpha`, `translationX/Y` y `scaleX/Y`. Se desactiva al instante en `AHORRO`.
 */
object TransicionesCasa {
    private val curvaSuave = PathInterpolator(0.22f, 1f, 0.36f, 1f)
    private val salidaRapida = DecelerateInterpolator()

    fun animarEntrada(vista: View, tipo: TipoTransicion, presupuesto: PresupuestoVisual) {
        vista.animate().cancel()
        if (!presupuesto.animacionesCompositor) {
            vista.alpha = 1f
            vista.translationX = 0f
            vista.translationY = 0f
            return
        }
        val d = vista.resources.displayMetrics.density
        when (tipo) {
            TipoTransicion.PESTANA -> {
                vista.alpha = 0f
                vista.translationY = 8f * d
                vista.animate()
                    .alpha(1f)
                    .translationY(0f)
                    .setDuration(190L)
                    .setInterpolator(curvaSuave)
                    .start()
            }
            TipoTransicion.ENTRAR_DETALLE -> {
                vista.alpha = 0f
                vista.translationX = 24f * d
                vista.animate()
                    .alpha(1f)
                    .translationX(0f)
                    .setDuration(220L)
                    .setInterpolator(curvaSuave)
                    .start()
            }
            TipoTransicion.VOLVER -> {
                vista.alpha = 0f
                vista.translationX = -18f * d
                vista.animate()
                    .alpha(1f)
                    .translationX(0f)
                    .setDuration(190L)
                    .setInterpolator(salidaRapida)
                    .start()
            }
        }
    }

    /** Respuesta táctil discreta (`scale 0.96f`), no consume el clic ni la pulsación larga. */
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    fun instalarPulsoTactil(vista: View, presupuesto: () -> PresupuestoVisual) {
        vista.setOnTouchListener { v, ev ->
            if (!presupuesto().animacionesCompositor) return@setOnTouchListener false
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.animate().cancel()
                    v.animate().scaleX(0.96f).scaleY(0.96f).setDuration(85L).setInterpolator(salidaRapida).start()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.animate().cancel()
                    v.animate().scaleX(1f).scaleY(1f).setDuration(170L).setInterpolator(curvaSuave).start()
                }
            }
            false
        }
    }

    /**
     * Vuelo compartido de la portada desde el miniplayer o una fila hasta la portada grande del reproductor.
     * Solo usa propiedades de compositor y limpia su vista temporal al terminar.
     */
    fun ejecutarVueloPortada(
        overlay: FrameLayout,
        origen: RectSimple?,
        destino: RectSimple?,
        bitmap: Bitmap?,
        radioDestinoPx: Float,
        presupuesto: PresupuestoVisual,
        alTerminar: () -> Unit
    ) {
        if (!presupuesto.animacionesCompositor || origen == null || destino == null || bitmap == null || bitmap.isRecycled) {
            alTerminar()
            return
        }
        val t = GeometriaVuelo.calcular(origen, destino)
        if (t == null) {
            alTerminar()
            return
        }
        val iv = ImageView(overlay.context).apply {
            setImageBitmap(bitmap)
            scaleType = ImageView.ScaleType.CENTER_CROP
            clipToOutline = true
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, radioDestinoPx)
                }
            }
        }
        val lp = FrameLayout.LayoutParams(destino.width.toInt(), destino.height.toInt()).apply {
            leftMargin = destino.left.toInt()
            topMargin = destino.top.toInt()
        }
        overlay.removeAllViews()
        overlay.visibility = View.VISIBLE
        overlay.addView(iv, lp)
        iv.translationX = t.startTranslationX
        iv.translationY = t.startTranslationY
        iv.scaleX = t.startScaleX
        iv.scaleY = t.startScaleY

        iv.animate()
            .translationX(0f)
            .translationY(0f)
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(290L)
            .setInterpolator(curvaSuave)
            .withEndAction {
                alTerminar()
                iv.animate()
                    .alpha(0f)
                    .setDuration(90L)
                    .withEndAction {
                        (iv.parent as? ViewGroup)?.removeView(iv)
                        overlay.visibility = View.GONE
                    }
                    .start()
            }
            .start()
    }
}

/**
 * Indicador de 3 barras finas que late únicamente mientras la pista está sonando y la vista es visible.
 * Se detiene solo en `onVisibilityChanged`, `onDetachedFromWindow` o cuando `animar = false` (batería/E-004).
 */
class PulsarBarrasVista(context: Context) : View(context) {
    private val d = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val rect = RectF()
    private var fase = 0f
    private var activo = false
    private var animador: ValueAnimator? = null

    fun fijarColor(color: Int) {
        paint.color = color
        invalidate()
    }

    fun fijarActivo(sonando: Boolean, permitirAnimar: Boolean) {
        val debe = sonando && permitirAnimar && isAttachedToWindow && visibility == VISIBLE
        activo = debe
        if (debe) arrancar() else detener()
        invalidate()
    }

    private fun arrancar() {
        if (animador?.isRunning == true) return
        animador = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 900L
            repeatCount = ValueAnimator.INFINITE
            addUpdateListener {
                fase = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    private fun detener() {
        animador?.cancel()
        animador = null
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (activo) arrancar()
    }

    override fun onDetachedFromWindow() {
        detener()
        super.onDetachedFromWindow()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility != VISIBLE) detener()
        else if (activo) arrancar()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val anchoBarra = (w / 5f).coerceAtLeast(2f * d)
        val hueco = (w - anchoBarra * 3f) * 0.5f
        val r = anchoBarra * 0.5f
        val alturas = if (animador?.isRunning == true) {
            floatArrayOf(
                0.35f + 0.58f * kotlin.math.abs(kotlin.math.sin(fase * Math.PI * 2.0)).toFloat(),
                0.28f + 0.68f * kotlin.math.abs(kotlin.math.sin(fase * Math.PI * 2.0 + 1.1)).toFloat(),
                0.32f + 0.54f * kotlin.math.abs(kotlin.math.sin(fase * Math.PI * 2.0 + 2.2)).toFloat()
            )
        } else {
            floatArrayOf(0.42f, 0.72f, 0.52f)
        }
        for (i in 0..2) {
            val left = i * (anchoBarra + hueco)
            val alto = (h * alturas[i]).coerceAtLeast(anchoBarra)
            rect.set(left, h - alto, left + anchoBarra, h)
            canvas.drawRoundRect(rect, r, r, paint)
        }
    }
}
