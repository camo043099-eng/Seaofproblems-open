package app.seaofproblems

import android.view.MotionEvent
import android.view.View
import android.view.animation.OvershootInterpolator

/** Micro-animaciones de iconos al estilo YouTube: se hunden al tocar, rebotan al soltar y «saltan» al activarse (me gusta, favorito). */
object Animaciones {
    private val rebota = OvershootInterpolator(3.2f)
    private val salta = OvershootInterpolator(3.8f)

    /** Hundido al tocar y rebote al soltar. No consume el toque: clics y pulsaciones largas siguen igual. */
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    fun rebote(v: View?) {
        v ?: return
        if (Tv.esTv(v.context) || CelRendimiento.activo(v.context)) return
        v.setOnTouchListener { x, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> x.animate().cancel().also { x.animate().scaleX(0.82f).scaleY(0.82f).setDuration(90).setInterpolator(null).start() }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> x.animate().scaleX(1f).scaleY(1f).setDuration(300).setInterpolator(rebota).start()
            }
            false
        }
    }

    /** Salto con giro corto al activar un estado (me gusta, favorito). */
    fun salto(v: View?) {
        v ?: return
        if (Tv.esTv(v.context) || CelRendimiento.activo(v.context)) return
        v.animate().cancel()
        v.scaleX = 0.55f; v.scaleY = 0.55f; v.rotation = -14f
        v.animate().scaleX(1f).scaleY(1f).rotation(0f).setDuration(420).setInterpolator(salta).start()
    }
}
