package app.seaofproblems

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.RectF
import android.graphics.Shader
import android.view.View
import kotlin.math.min

/**
 * La ola de la apertura de SOP, que se forma poco a poco: se traza su contorno en plateado, se llena de abajo
 * arriba, el trazo se funde y un brillo metálico la recorre. Es la misma ola del logo (`logo_ola`, rejilla de 108).
 * Solo dibuja: quien la anima pone el tiempo en [progresoMs] (de 0 a [DURACION_MS]).
 * Sin desenfoques ni capas: un trazo y dos rellenos por cuadro, para que vaya fluida también en la TV.
 */
class OlaQueSeForma(ctx: Context) : View(ctx) {
    companion object {
        const val DURACION_MS = 1700f
        private val METAL = intArrayOf(0xFFF4F6F8.toInt(), 0xFFA7AFB7.toInt(), 0xFFE9EDF1.toInt(), 0xFF7E868F.toInt())
        private val PASOS_METAL = floatArrayOf(0f, 0.35f, 0.6f, 1f)
        private fun fase(t: Float, desde: Float, hasta: Float) = ((t - desde) / (hasta - desde)).coerceIn(0f, 1f)
        private fun desacelerar(k: Float) = 1f - (1f - k) * (1f - k)
    }

    // El trazado de logo_ola.xml, punto por punto
    private val ola = Path().apply {
        moveTo(10f, 74f)
        cubicTo(30f, 70f, 36f, 29f, 63f, 27f)
        cubicTo(79f, 26f, 86f, 36f, 82f, 46f)
        cubicTo(76f, 39f, 65f, 39f, 58f, 46f)
        cubicTo(48f, 55f, 53f, 70f, 70f, 73f)
        cubicTo(82f, 75f, 92f, 70f, 98f, 64f)
        cubicTo(86f, 80f, 62f, 85f, 37f, 81f)
        cubicTo(24f, 79f, 16f, 76f, 10f, 74f)
        close()
    }
    private val medida = PathMeasure(ola, false)
    private val largo = medida.length
    private val tramo = Path()
    private val limites = RectF().also { ola.computeBounds(it, true) }
    private val metal = LinearGradient(limites.left, limites.top, limites.right, limites.bottom, METAL, PASOS_METAL, Shader.TileMode.CLAMP)
    private val pincelTrazo = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 1.6f; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND; shader = metal
    }
    private val pincelRelleno = Paint(Paint.ANTI_ALIAS_FLAG).apply { shader = metal }
    private val pincelBrillo = Paint(Paint.ANTI_ALIAS_FLAG)

    var progresoMs = 0f
        set(v) { field = v; invalidate() }

    override fun onDraw(c: Canvas) {
        val t = progresoMs
        val lado = min(width, height).toFloat()
        if (lado <= 0f) return
        c.save()
        c.translate((width - lado) / 2f, (height - lado) / 2f)
        c.scale(lado / 108f, lado / 108f)
        // 1. El agua sube de abajo arriba dentro de la ola
        val r = desacelerar(fase(t, 450f, 1250f))
        if (r > 0f) {
            c.save()
            c.clipRect(0f, limites.bottom - (limites.height() + 1f) * r, 108f, 108f)
            c.drawPath(ola, pincelRelleno)
            c.restore()
        }
        // 2. El contorno se traza y se funde cuando el agua ya lo llenó
        val k = fase(t, 0f, 950f)
        val a = 1f - fase(t, 1150f, 1450f)
        if (k > 0f && a > 0f) {
            tramo.rewind()
            medida.getSegment(0f, largo * desacelerar(k), tramo, true)
            pincelTrazo.alpha = (255 * a).toInt()
            c.drawPath(tramo, pincelTrazo)
        }
        // 3. Un brillo recorre la ola de izquierda a derecha
        val b = fase(t, 1200f, DURACION_MS)
        if (b > 0f && b < 1f) {
            val x = limites.left - 24f + (limites.width() + 48f) * b
            pincelBrillo.shader = LinearGradient(x - 12f, limites.top, x + 12f, limites.bottom,
                intArrayOf(0x00FFFFFF, 0x8CFFFFFF.toInt(), 0x00FFFFFF), null, Shader.TileMode.CLAMP)
            c.drawPath(ola, pincelBrillo)
        }
        c.restore()
    }
}
