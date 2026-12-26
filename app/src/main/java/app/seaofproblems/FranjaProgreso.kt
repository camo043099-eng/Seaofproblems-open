package app.seaofproblems

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View

/**
 * Franja fina de progreso con los tramos que se saltan (patrocinios, intros…) marcados en un solo color de la paleta de
 * SOP, el de las marcas de la barra del reproductor (regla 3: sin los colores por categoría de otro servicio).
 * Sirve en la barra del mini-reproductor.
 */
class FranjaProgreso(ctx: Context, private val posicion: () -> Long, private val duracion: () -> Long) : View(ctx) {
    var tramos: List<Triple<Long, Long, String>> = emptyList()
        set(v) {
            if (field == v) return
            field = v
            invalidate()
        }
    var colorFondo = if (false) 0x33C3C9CF else 0x331D2456
    var colorAvance = (0xFF shl 24) or Edicion.ACENTO_RGB
        set(v) {
            if (field == v) return
            field = v
            invalidate()
        }
    /** Los tramos que se saltan, todos de un mismo color de la paleta (el de las marcas del reproductor). */
    var colorTramo = colorAvance
        set(v) {
            if (field == v) return
            field = v
            invalidate()
        }

    private val pincel = Paint(Paint.ANTI_ALIAS_FLAG)
    private var ultimoPxAvance = -1
    private var ultimaDuracion = -1L

    private val pulso = object : Runnable {
        override fun run() {
            removeCallbacks(this)
            if (!isAttachedToWindow || visibility != VISIBLE || windowVisibility != VISIBLE) return
            val d = duracion()
            val w = width
            val px = if (d > 0 && w > 0) (w * posicion().coerceIn(0L, d) / d).toInt() else 0
            if (d != ultimaDuracion || px != ultimoPxAvance) {
                invalidate()
            }
            postDelayed(this, 500L)
        }
    }

    private fun actualizarPulso() {
        removeCallbacks(pulso)
        if (isAttachedToWindow && visibility == VISIBLE && windowVisibility == VISIBLE) {
            postDelayed(pulso, 500L)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        actualizarPulso()
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(pulso)
        super.onDetachedFromWindow()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        actualizarPulso()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        actualizarPulso()
    }

    override fun onDraw(c: Canvas) {
        val d = duracion()
        val w = width.toFloat(); val h = height.toFloat()
        val r = h * 0.5f
        ultimaDuracion = d
        pincel.color = colorFondo
        c.drawRoundRect(0f, 0f, w, h, r, r, pincel)
        if (d > 0) {
            for ((rawA, rawB, _) in tramos) {
                val a = rawA.coerceIn(0L, d)
                val b = rawB.coerceIn(0L, d)
                if (b <= a) continue
                pincel.color = colorTramo
                c.drawRoundRect(w * a / d, 0f, w * b / d, h, r, r, pincel)
            }
            val avance = w * posicion().coerceIn(0L, d) / d
            ultimoPxAvance = avance.toInt()
            if (avance > 0f) {
                pincel.color = colorAvance
                c.drawRoundRect(0f, 0f, avance.coerceAtMost(w), h, r, r, pincel)
            }
        } else {
            ultimoPxAvance = 0
        }
    }
}
