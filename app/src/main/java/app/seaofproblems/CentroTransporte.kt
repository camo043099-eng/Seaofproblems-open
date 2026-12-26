package app.seaofproblems

import android.content.Context
import android.util.AttributeSet
import android.view.MotionEvent
import android.widget.LinearLayout

/**
 * Contenedor de los botones de transporte (anterior / reproducir-pausar / siguiente) del reproductor de video (Parte 44).
 * Mientras [bloqueado] está activo, no se dibuja ni recibe toques aunque Media3 le pida visibilidad u opacidad al animar
 * el controlador; al desbloquear se restauran los últimos valores que Media3 pidió, así el comportamiento normal no cambia.
 */
class CentroTransporte(context: Context, attrs: AttributeSet? = null) : LinearLayout(context, attrs) {

    private var pedidaVisibilidad = VISIBLE
    private var pedidaAlfa = 1f

    var bloqueado = false
        set(valor) {
            if (field == valor) return
            if (valor) {
                pedidaVisibilidad = visibility
                pedidaAlfa = alpha
                field = true
                super.setVisibility(INVISIBLE)
                super.setAlpha(0f)
            } else {
                field = false
                super.setVisibility(pedidaVisibilidad)
                super.setAlpha(pedidaAlfa)
            }
        }

    override fun setVisibility(visibility: Int) {
        if (bloqueado) { pedidaVisibilidad = visibility; return }
        super.setVisibility(visibility)
    }

    override fun setAlpha(alpha: Float) {
        if (bloqueado) { pedidaAlfa = alpha; return }
        super.setAlpha(alpha)
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean = if (bloqueado) false else super.dispatchTouchEvent(ev)
}
