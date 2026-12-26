package app.seaofproblems

import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.os.Build
import android.view.View

// Fondo «cristal» de las barras: tinte translúcido (uno por tema) sobre un desenfoque en vivo de lo que se desplaza por debajo.
// El desenfoque se hace en casa: se dibuja el contenido en un bitmap diminuto, se difumina y se estira (barato, sirve en Android 9+).
// Sin desenfoque posible (Android viejo o equipo de poca RAM) queda el mismo tinte translúcido, sin difuminar.
class FondoCristal(
    private val ctx: Context,
    private val vista: View,
    private val fuentes: () -> List<View>,
    private val lineaArriba: Boolean   // true: línea de borde en el filo superior (dock); false: en el inferior (barra superior)
) : Drawable() {
    private val escala = 0.1f
    private var bmp: Bitmap? = null
    private var pix = IntArray(0)
    private val pintaBmp = Paint(Paint.FILTER_BITMAP_FLAG)
    private val pintaTinte = Paint()
    private val pintaLinea = Paint()
    private val loc = IntArray(2)
    private val locF = IntArray(2)
    // El desenfoque en vivo (dibujar la lista dentro del fondo de la barra) ensució las pantallas: queda apagado y se usa el respaldo,
    // el mismo fondo translúcido con el tinte del tema, sin desenfoque. Se puede reactivar poniendo VIVO en true.
    private val blurActivo = VIVO && Build.VERSION.SDK_INT >= 28 &&
        !((ctx.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager)?.isLowRamDevice ?: false)

    companion object { const val VIVO = false }

    override fun draw(canvas: Canvas) {
        val b = bounds
        val w = b.width(); val h = b.height()
        if (w <= 0 || h <= 0) return
        if (blurActivo) try { pintarDesenfoque(canvas, w, h) } catch (_: Throwable) {}
        pintaTinte.color = ctx.getColor(R.color.mar_cristal)
        canvas.drawRect(b, pintaTinte)
        pintaLinea.color = ctx.getColor(R.color.mar_borde)
        val px = ctx.resources.displayMetrics.density.coerceAtLeast(1f)
        if (lineaArriba) canvas.drawRect(b.left.toFloat(), b.top.toFloat(), b.right.toFloat(), b.top + px, pintaLinea)
        else canvas.drawRect(b.left.toFloat(), b.bottom - px, b.right.toFloat(), b.bottom.toFloat(), pintaLinea)
    }

    private fun pintarDesenfoque(canvas: Canvas, w: Int, h: Int) {
        val bw = maxOf(8, (w * escala).toInt()); val bh = maxOf(2, (h * escala).toInt())
        var m = bmp
        if (m == null || m.width != bw || m.height != bh) { m = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888); bmp = m; pix = IntArray(bw * bh) }
        m!!.eraseColor(ctx.getColor(R.color.mar_fondo))
        val c = Canvas(m)
        vista.getLocationInWindow(loc)
        for (f in fuentes()) {
            if (!f.isShown || f.width == 0 || f.height == 0) continue
            f.getLocationInWindow(locF)
            c.save()
            c.scale(bw.toFloat() / w, bh.toFloat() / h)
            c.translate((locF[0] - loc[0]).toFloat(), (locF[1] - loc[1]).toFloat())
            c.clipRect(0, 0, f.width, f.height)
            f.draw(c)
            c.restore()
        }
        difuminar(m, 2)
        canvas.drawBitmap(m, null, bounds, pintaBmp)
    }

    // Desenfoque de caja separable (dos pasadas) sobre el bitmap diminuto
    private fun difuminar(m: Bitmap, radio: Int) {
        val w = m.width; val h = m.height
        m.getPixels(pix, 0, w, 0, 0, w, h)
        val tmp = IntArray(pix.size)
        fun pasada(src: IntArray, dst: IntArray, largo: Int, otro: Int, paso: Int, salto: Int) {
            for (o in 0 until otro) {
                for (i in 0 until largo) {
                    var r = 0; var g = 0; var bl = 0; var n = 0
                    for (k in -radio..radio) {
                        val j = (i + k).coerceIn(0, largo - 1)
                        val p = src[o * salto + j * paso]
                        r += (p shr 16) and 0xFF; g += (p shr 8) and 0xFF; bl += p and 0xFF; n++
                    }
                    dst[o * salto + i * paso] = (0xFF shl 24) or ((r / n) shl 16) or ((g / n) shl 8) or (bl / n)
                }
            }
        }
        repeat(2) {
            pasada(pix, tmp, w, h, 1, w)      // horizontal
            pasada(tmp, pix, h, w, w, 1)      // vertical
        }
        m.setPixels(pix, 0, w, 0, 0, w, h)
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(colorFilter: ColorFilter?) {}
    @Suppress("OVERRIDE_DEPRECATION")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}
