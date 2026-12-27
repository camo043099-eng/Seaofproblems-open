package app.seaofproblems

import android.content.Context
import android.graphics.Bitmap
import android.util.AttributeSet
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils

/** Se conserva el orden de los vídeos y se reúnen los rieles en una sola fila. */
internal fun ordenarInicio(filas: List<ItemLista>): List<ItemLista> {
    if (filas.none { it.estante == "shorts" }) return filas
    val videos = filas.filterNot { it.estante == "shorts" }.toMutableList()
    val cortos = filas.filter { it.estante == "shorts" }
    val hijos = cortos.flatMap { it.hijos }.distinctBy { it.url }
    if (hijos.isNotEmpty()) videos.add(minOf(3, videos.size), cortos.first().copy(hijos = hijos))
    return videos
}

/** El color se toma al entregar la miniatura, también si ya estaba en la caché. */
class PortadaInicio(ctx: Context, attrs: AttributeSet?) :
    androidx.appcompat.widget.AppCompatImageView(ctx, attrs) {
    internal var panel: app.seaofproblems.plus.PanelPortada? = null
    internal fun avanzarPanel(progreso: Int) {
        val actual = panel ?: return
        if (actual.estilo != 3 && actual.estilo != 6 && actual.estilo != 8) return
        val nuevo = progreso.coerceIn(0, 1000) / 1000f
        if (nuevo != actual.avance) { actual.avance = nuevo; invalidate() }
    }

    internal fun panelDeMuestra(estilo: Int) {
        panel = if (estilo !in 1..8) null else app.seaofproblems.plus.PanelPortada().also { it.estilo = estilo }
        invalidate()
    }

    private fun dibujarImagen(c: android.graphics.Canvas) = super.onDraw(c)
    override fun onDraw(canvas: android.graphics.Canvas) {
        val estilo = panel ?: return dibujarImagen(canvas)
        estilo.pintar(canvas, width, height) { dibujarImagen(canvas) }
    }

    var alColor: ((Int) -> Unit)? = null
    private var revision = 0

    var destacada = false
        set(value) {
            if (field && !value) (parent as? android.view.View)?.apply {
                background = Estilo.placa(context, ContextCompat.getColor(context, R.color.mar_elevada), 11f)
            }
            revision++
            field = value
        }

    override fun setImageBitmap(bm: Bitmap?) {
        super.setImageBitmap(bm)
        val solicitud = ++revision
        if (!destacada && alColor == null) return
        val base = ContextCompat.getColor(context, R.color.mar_superficie)
        AmbienteSonoro.pedir(bm, ContextCompat.getColor(context, R.color.mar_acento)) { color ->
            if (solicitud != revision) return@pedir
            alColor?.invoke(color)
            if (destacada) {
                val tarjeta = parent as? android.view.View ?: return@pedir
                tarjeta.background = AmbienteSonoro.vertical(base, ColorUtils.blendARGB(base, color, .18f), base)
            }
        }
    }
}
