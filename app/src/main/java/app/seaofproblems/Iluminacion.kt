package app.seaofproblems

import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.view.PixelCopy
import android.view.SurfaceView
import android.view.View
import kotlin.math.abs

/**
 * Iluminación cinematográfica (SOP): los colores del borde del video se extienden fuera de la imagen. En la TV y en el
 * reproductor del teléfono llenan solo las franjas negras de los lados (un Short, un video 4:3 o vertical); arriba y abajo de un
 * video más ancho que la pantalla quedan negras (SOP, 2026-12-14: «franjas tipo blur arriba y abajo de la imagen»). En el
 * teléfono en vertical, además, bañan la página justo debajo del video. Apagada por defecto: cuesta una toma pequeña del cuadro cada 0,7 s y, si la escena cambió,
 * tres repintados del fondo (unos 4 por segundo como mucho; ninguno con la escena quieta).
 */
object Iluminacion {
    const val PREF = "iluminacion_cine"
    fun activa(ajustes: SharedPreferences) = false && ajustes.getBoolean(PREF, false)

    /** Tamaño de la imagen que se pinta: 32 × 18 colores, reducidos de una toma de 96 × 54 (cada uno, la media de 9). */
    const val ANCHO = 32
    const val ALTO = 18
}

/**
 * Toma, mientras [debe] lo permita, una imagen pequeña del cuadro que muestra [superficie] y se la pasa a [alListo] con el
 * rectángulo del video dentro de [host]. La copia la hace el sistema fuera del hilo principal (PixelCopy); en el principal
 * solo se compara con la anterior: si casi no cambió, no se repinta nada. Si la superficie no se deja copiar (contenido
 * protegido, un decodificador que no entrega cuadros a la app), tras 10 intentos seguidos avisa con [alRendirse], deja de
 * pintar y vuelve a probar cada 5 s.
 */
class MuestreoVideo(
    private val host: View,
    private val superficie: () -> SurfaceView?,
    private val debe: () -> Boolean,
    private val alListo: (IntArray, RectF) -> Unit,
    private val alRendirse: () -> Unit,
) {
    private val principal = Handler(Looper.getMainLooper())
    private var hilo: HandlerThread? = null
    private var trabajo: Handler? = null
    private var corriendo = false
    private var enCurso = false
    private var fallosSeguidos = 0
    private var rendido = false
    private var ultima: IntArray? = null
    private val ultimoRect = RectF()
    private val toma = Bitmap.createBitmap(Iluminacion.ANCHO * 3, Iluminacion.ALTO * 3, Bitmap.Config.ARGB_8888)
    private val px = IntArray(toma.width * toma.height)
    private val a = IntArray(2)
    private val b = IntArray(2)

    /** Para el vigía: tomas hechas, cuánto tardó cada una (de pedirla a tenerla reducida), fallos y el último código. */
    var tomas = 0; private set
    var fallos = 0; private set
    var ultimoCodigo = 0; private set
    private var msTotal = 0L
    val msMedia: Double get() = if (tomas > 0) msTotal.toDouble() / tomas else 0.0
    var pintadas = 0; private set

    fun iniciar() {
        if (corriendo) return
        corriendo = true
        enCurso = false
        hilo = HandlerThread("sop-iluminacion").also { it.start(); trabajo = Handler(it.looper) }
        principal.postDelayed(tic, 300)
    }

    fun parar() {
        corriendo = false
        principal.removeCallbacks(tic)
        hilo?.quitSafely()
        hilo = null
        trabajo = null
        ultima = null
    }

    /** Tras un cambio de video: lo de antes no cuenta para decidir si repintar. */
    fun olvidar() { ultima = null }

    fun reiniciarCuentas() { tomas = 0; fallos = 0; ultimoCodigo = 0; msTotal = 0; pintadas = 0 }

    private val tic = object : Runnable {
        override fun run() {
            if (!corriendo) return
            principal.postDelayed(this, if (rendido) 5_000L else CADA_MS)
            if (enCurso || !debe()) return
            val sv = superficie() ?: return
            if (sv.width <= 0 || sv.height <= 0 || !sv.isShown) return
            val sup = sv.holder.surface
            if (sup == null || !sup.isValid) return
            val t = trabajo ?: return
            sv.getLocationInWindow(a); host.getLocationInWindow(b)
            val x = (a[0] - b[0]).toFloat(); val y = (a[1] - b[1]).toFloat()
            val rect = RectF(x, y, x + sv.width, y + sv.height)
            enCurso = true
            val t0 = SystemClock.uptimeMillis()
            t.post {
                try {
                    PixelCopy.request(sup, toma, { r -> listo(r, rect, t0) }, t)
                } catch (_: Throwable) {
                    listo(-1, rect, t0)
                }
            }
        }
    }

    /** En el hilo de trabajo: reduce la toma a 32 × 18 y pasa al principal. */
    private fun listo(r: Int, rect: RectF, t0: Long) {
        if (r != PixelCopy.SUCCESS) {
            principal.post { enCurso = false; fallo(r) }
            return
        }
        val w = toma.width
        toma.getPixels(px, 0, w, 0, 0, w, toma.height)
        val chica = IntArray(Iluminacion.ANCHO * Iluminacion.ALTO)
        for (yy in 0 until Iluminacion.ALTO) for (xx in 0 until Iluminacion.ANCHO) {
            var rr = 0; var gg = 0; var bb = 0
            for (dy in 0 until 3) {
                val fila = (yy * 3 + dy) * w + xx * 3
                for (dx in 0 until 3) {
                    val c = px[fila + dx]
                    rr += (c shr 16) and 255; gg += (c shr 8) and 255; bb += c and 255
                }
            }
            chica[yy * Iluminacion.ANCHO + xx] = (0xFF shl 24) or ((rr / 9) shl 16) or ((gg / 9) shl 8) or (bb / 9)
        }
        val ms = SystemClock.uptimeMillis() - t0
        principal.post {
            enCurso = false
            if (!corriendo) return@post
            tomas++; msTotal += ms; fallosSeguidos = 0
            val volvio = rendido
            rendido = false
            val antes = ultima
            if (!volvio && antes != null && rect == ultimoRect && diferencia(antes, chica) < UMBRAL) return@post
            ultima = chica
            ultimoRect.set(rect)
            pintadas++
            alListo(chica, rect)
        }
    }

    private fun fallo(codigo: Int) {
        if (!corriendo) return
        fallos++; ultimoCodigo = codigo
        fallosSeguidos++
        if (fallosSeguidos >= 10 && !rendido) {
            rendido = true
            ultima = null
            alRendirse()
        }
    }

    /** Diferencia media por canal (0–255) entre dos tomas. */
    private fun diferencia(x: IntArray, y: IntArray): Int {
        var s = 0L
        for (i in x.indices) {
            val p = x[i]; val q = y[i]
            s += abs(((p shr 16) and 255) - ((q shr 16) and 255)) + abs(((p shr 8) and 255) - ((q shr 8) and 255)) + abs((p and 255) - (q and 255))
        }
        return (s / (x.size * 3)).toInt()
    }

    companion object {
        const val CADA_MS = 700L
        /** Por debajo de esta diferencia media (de 255) la toma nueva no se pinta: ahorra repintar en una escena quieta. */
        const val UMBRAL = 3
    }
}

/**
 * Pinta el resplandor: el fondo [base] y, encima, la imagen pequeña del video estirada sobre el rectángulo del video, con su
 * borde extendido hacia afuera (cada franja toma el color del borde que tiene al lado) y fundiéndose con el fondo en
 * [alcance] px. Entre una toma y la siguiente, un fundido corto (3 pasos de 90 ms) hecho sobre la imagen pequeña.
 * Con [debajo], el video está justo encima del borde superior (la página del teléfono): solo se ve su borde de abajo, que
 * baja y se funde. Con [suave], los colores se acercan al fondo para que el texto encima siga leyéndose. Con [soloLados], solo
 * pinta las franjas de la izquierda y la derecha, y solo si cada una pasa del 4 % del ancho (una franja más fina parecería un fallo).
 */
class ResplandorDrawable(
    private val base: Int,
    private val alcance: Float,
    private val intensidad: Int,
    private val debajo: Boolean = false,
    suave: Boolean = false,
    private val soloLados: Boolean = false,
) : Drawable() {
    private val ancho = Iluminacion.ANCHO
    private val alto = Iluminacion.ALTO
    private val mostrado = Bitmap.createBitmap(ancho, alto, Bitmap.Config.ARGB_8888)
    private val ahora = IntArray(ancho * alto)
    private val desde = IntArray(ancho * alto)
    private var hacia: IntArray? = null
    private var mezcla = 1f
    private var hayImagen = false
    private val video = RectF()
    private val m = Matrix()
    private val fuente = RectF(0f, 0f, ancho.toFloat(), alto.toFloat())
    private val fondo = Paint().apply { color = base }
    private val brillo = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG).apply {
        shader = BitmapShader(mostrado, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        alpha = intensidad
        if (suave) colorFilter = filtroSuave(base)
    }
    private val fundido = Paint()
    private val tmp = RectF()

    /** Una toma nueva ([px], 32 × 18) con el rectángulo del video dentro de este fondo. */
    fun poner(px: IntArray, rectVideo: RectF) {
        if (!hayImagen) { java.util.Arrays.fill(ahora, base or (0xFF shl 24)); mostrado.setPixels(ahora, 0, ancho, 0, 0, ancho, alto) }
        System.arraycopy(ahora, 0, desde, 0, ahora.size)
        hacia = px
        if (!debajo) video.set(rectVideo)
        hayImagen = true
        mezcla = 0f
        unscheduleSelf(paso)
        paso.run()
    }

    /** Sin imagen: solo el fondo. */
    fun apagar() {
        unscheduleSelf(paso)
        hayImagen = false
        hacia = null
        mezcla = 1f
        invalidateSelf()
    }

    private val paso = object : Runnable {
        override fun run() {
            val h = hacia ?: return
            mezcla = if (mezcla < 0.3f) 0.34f else if (mezcla < 0.6f) 0.67f else 1f
            val t = mezcla
            for (i in ahora.indices) {
                val p = desde[i]; val q = h[i]
                val r = (((p shr 16) and 255) + (((q shr 16) and 255) - ((p shr 16) and 255)) * t).toInt()
                val g = (((p shr 8) and 255) + (((q shr 8) and 255) - ((p shr 8) and 255)) * t).toInt()
                val bl = ((p and 255) + ((q and 255) - (p and 255)) * t).toInt()
                ahora[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or bl
            }
            mostrado.setPixels(ahora, 0, ancho, 0, 0, ancho, alto)
            invalidateSelf()
            if (mezcla < 1f) scheduleSelf(this, SystemClock.uptimeMillis() + 90)
        }
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        canvas.drawRect(b, fondo)
        if (!hayImagen || b.isEmpty) return
        val r = if (debajo) tmp.apply { set(b.left.toFloat(), b.top - b.width() * 9f / 16f, b.right.toFloat(), b.top.toFloat()) } else video
        if (r.isEmpty) return
        m.setRectToRect(fuente, r, Matrix.ScaleToFit.FILL)
        brillo.shader.setLocalMatrix(m)
        if (soloLados) {
            val minimo = b.width() * 0.04f
            if (r.left - b.left >= minimo) { canvas.save(); canvas.clipRect(b.left.toFloat(), b.top.toFloat(), r.left, b.bottom.toFloat()); pintar(canvas, b, r); canvas.restore() }
            if (b.right - r.right >= minimo) { canvas.save(); canvas.clipRect(r.right, b.top.toFloat(), b.right.toFloat(), b.bottom.toFloat()); pintar(canvas, b, r); canvas.restore() }
            return
        }
        pintar(canvas, b, r)
    }

    private fun pintar(canvas: Canvas, b: Rect, r: RectF) {
        canvas.drawRect(b, brillo)
        // El resplandor se funde con el fondo hacia afuera, por cada lado en que sobra espacio
        val l = b.left.toFloat(); val t = b.top.toFloat(); val rt = b.right.toFloat(); val bt = b.bottom.toFloat()
        if (r.left > l) fundir(canvas, r.left, 0f, r.left - alcance, 0f, l, t, r.left, bt)
        if (r.right < rt) fundir(canvas, r.right, 0f, r.right + alcance, 0f, r.right, t, rt, bt)
        if (r.top > t) fundir(canvas, 0f, r.top, 0f, r.top - alcance, l, t, rt, r.top)
        if (r.bottom < bt) fundir(canvas, 0f, r.bottom, 0f, r.bottom + alcance, l, r.bottom.coerceAtLeast(t), rt, bt)
    }

    private fun fundir(c: Canvas, x0: Float, y0: Float, x1: Float, y1: Float, izq: Float, arr: Float, der: Float, aba: Float) {
        if (der <= izq || aba <= arr) return
        fundido.shader = LinearGradient(x0, y0, x1, y1, base and 0x00FFFFFF, base or (0xFF shl 24), Shader.TileMode.CLAMP)
        c.drawRect(izq, arr, der, aba, fundido)
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(colorFilter: ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.OPAQUE
    override fun onBoundsChange(bounds: Rect) { invalidateSelf() }

    private companion object {
        /** Tema oscuro: colores a dos tercios; tema claro: a medio camino del blanco. Así el texto encima se sigue leyendo. */
        fun filtroSuave(base: Int): ColorFilter {
            val claro = (Color.red(base) * 299 + Color.green(base) * 587 + Color.blue(base) * 114) / 1000 > 140
            val cm = if (claro) ColorMatrix(floatArrayOf(
                0.5f, 0f, 0f, 0f, 127f,
                0f, 0.5f, 0f, 0f, 127f,
                0f, 0f, 0.5f, 0f, 127f,
                0f, 0f, 0f, 1f, 0f))
            else ColorMatrix().apply { setScale(0.65f, 0.65f, 0.65f, 1f) }
            return ColorMatrixColorFilter(cm)
        }
    }
}
