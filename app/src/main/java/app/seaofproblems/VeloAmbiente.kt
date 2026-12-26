package app.seaofproblems

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.os.SystemClock
import android.text.format.DateFormat
import android.view.View
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.sin

/**
 * Modo Ambiente en la ficha del video (teléfono, las dos ediciones): el color de la miniatura baja desde el borde de arriba
 * (justo debajo del video) y se apaga del todo a [alcancePx]. No pinta nada más: debajo y a los lados se ve el fondo de la
 * página tal cual (negro en AVANZADO, el amanecer o el gris en PRO), así que no hay borde contra el que cortar.
 * [color] trae su propia opacidad ([ALFA] cuando está entero; menos mientras aparece).
 */
class VeloAmbiente(private val alcancePx: Float) : Drawable() {
    var color: Int = 0
        set(v) { if (field != v) { field = v; armado = -1f; invalidateSelf() } }

    private val pintura = Paint(Paint.DITHER_FLAG)
    private var armado = -1f

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.isEmpty || (color ushr 24) == 0) return
        val alto = minOf(alcancePx, b.height().toFloat())
        if (armado != alto) {
            val medio = ((color ushr 24) * 0.42f).toInt() shl 24 or (color and 0x00FFFFFF)
            pintura.shader = LinearGradient(0f, 0f, 0f, alto, intArrayOf(color, medio, color and 0x00FFFFFF),
                floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP)
            armado = alto
        }
        canvas.save()
        canvas.translate(b.left.toFloat(), b.top.toFloat())
        canvas.drawRect(0f, 0f, b.width().toFloat(), alto, pintura)
        canvas.restore()
    }

    override fun onBoundsChange(bounds: Rect) { armado = -1f }
    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(colorFilter: ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT

    companion object {
        /** El color de la miniatura al 36 %: se nota que el video tiñe la página sin taparla. */
        const val ALFA = 0x5C
    }
}

/**
 * Reglas puras y cálculo de desplazamiento del modo ambiente «mar tormentoso» (SOLO SOP en TV).
 * El desplazamiento continuo tipo Lissajous recorre la zona segura sin detenerse en los mismos píxeles para evitar
 * marcado/quemado en pantallas OLED y TVs modernas.
 */
object AmbienteMarTormentoso {
    /** Pausa continua sin actividad antes de mostrar el modo ambiente mar tormentoso en TV AVANZADO. */
    const val PAUSA_LARGA_MS = 60_000L

    
    fun debeActivar(
        esAvanzado: Boolean,
        sonando: Boolean,
        listo: Boolean,
        playWhenReady: Boolean,
        panelVisible: Boolean
    ): Boolean = esAvanzado && sonando && listo && !playWhenReady && !panelVisible

    /**
     * Calcula la esquina superior izquierda del bloque del reloj dentro de la zona segura sobre el horizonte marino.
     * Usa periodos primos entre sí (137 s y 89 s) para evitar trayectorias repetitivas o píxeles fijos.
     */
    fun posicionReloj(
        tiempoMs: Long,
        ancho: Float,
        alto: Float,
        relojAncho: Float,
        relojAlto: Float,
        margen: Float
    ): Pair<Float, Float> {
        if (ancho <= 0f || alto <= 0f) return margen to margen
        val tSeg = max(0L, tiempoMs) / 1000.0
        val fx = (0.5 + 0.5 * sin(tSeg * (2.0 * PI / 137.0))).toFloat()
        val fy = (0.5 + 0.5 * sin(tSeg * (2.0 * PI / 89.0) + 1.15)).toFloat()
        val xMin = margen.coerceAtMost(ancho)
        val xMax = max(xMin, ancho - relojAncho - margen)
        val yMin = margen.coerceAtMost(alto)
        val techoHorizonte = alto * 0.56f
        val yMax = max(yMin, techoHorizonte - relojAlto)
        return (xMin + (xMax - xMin) * fx) to (yMin + (yMax - yMin) * fy)
    }

    fun formatearHora(ahoraMs: Long, es24Horas: Boolean, locale: Locale = Locale.getDefault()): String {
        val patron = if (es24Horas) "HH:mm" else "h:mm a"
        return SimpleDateFormat(patron, locale).format(Date(ahoraMs))
    }
}

/**
 * Pantalla animada de mar tormentoso nocturno (negro AMOLED + oleaje oscuro con crestas plateadas tenues, lluvia fina
 * y resplandor lejano ocasional) con reloj discreto que se desplaza suavemente para evitar quemado de pantalla.
 * Solo se instancia en AVANZADO dentro de [TvReproductorActivity].
 */
class MarTormentosoView(ctx: Context, private val bajoConsumo: Boolean = false) : View(ctx) {

    private val d = resources.displayMetrics.density
    private val cieloPaint = Paint(Paint.DITHER_FLAG)
    private val destelloPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val olaPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val crestaPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val lluviaPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x1FC3C9CF
        strokeCap = Paint.Cap.ROUND
    }
    private val relojPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xA8ECEFF2.toInt()
        textSize = 44f * d
        typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
    }
    private val subRelojPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x62C3C9CF
        textSize = 14f * d
        typeface = Typeface.DEFAULT
        letterSpacing = 0.06f
    }

    private val pathOla = Path()
    private val pathCresta = Path()
    private var cieloW = 0
    private var cieloH = 0
    private var inicioMs = SystemClock.elapsedRealtime()
    private var horaMinuto = -1L
    private var horaTexto = ""

    private data class CapaOla(
        val nivel: Float,
        val amplitudDp: Float,
        val frecuencia: Float,
        val velocidad: Float,
        val colorRelleno: Int,
        val colorCresta: Int,
        val grosorCrestaDp: Float
    )

    private val capas = listOf(
        CapaOla(0.60f, 10f, 0.0052f, 0.55f, 0xFF070C14.toInt(), 0x1EC3C9CF, 1.1f),
        CapaOla(0.69f, 14f, 0.0044f, -0.78f, 0xFF0A121D.toInt(), 0x26C3C9CF, 1.3f),
        CapaOla(0.79f, 18f, 0.0038f, 1.05f, 0xFF0D1724.toInt(), 0x33E9EDF1, 1.6f),
        CapaOla(0.89f, 22f, 0.0031f, -1.28f, 0xFF050910.toInt(), 0x3CE9EDF1, 1.8f)
    )

    private val pasoMs: Long get() = if (bajoConsumo) 66L else 33L
    private var animando = false
    private val cuadro = object : Runnable {
        override fun run() {
            if (!animando) return
            invalidate()
            postDelayed(this, pasoMs)
        }
    }

    init {
        isFocusable = false
        isFocusableInTouchMode = false
        isClickable = true
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        actualizarCiclo()
    }

    override fun onDetachedFromWindow() {
        detenerCiclo()
        super.onDetachedFromWindow()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility == VISIBLE && changedView === this) {
            inicioMs = SystemClock.elapsedRealtime()
        }
        actualizarCiclo()
    }

    private fun actualizarCiclo() {
        val debe = isAttachedToWindow && visibility == VISIBLE
        if (debe && !animando) {
            animando = true
            removeCallbacks(cuadro)
            post(cuadro)
        } else if (!debe && animando) {
            detenerCiclo()
        }
    }

    private fun detenerCiclo() {
        animando = false
        removeCallbacks(cuadro)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        cieloW = w
        cieloH = h
        if (w > 0 && h > 0) {
            cieloPaint.shader = LinearGradient(
                0f, 0f, 0f, h * 0.68f,
                intArrayOf(Color.BLACK, 0xFF04070D.toInt(), 0xFF09121D.toInt()),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP
            )
            destelloPaint.shader = RadialGradient(
                w * 0.72f, h * 0.34f, max(w, h) * 0.45f,
                intArrayOf(0xFFFFFFFF.toInt(), 0x448EA2B8, Color.TRANSPARENT),
                floatArrayOf(0f, 0.45f, 1f),
                Shader.TileMode.CLAMP
            )
        }
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val ahoraReal = System.currentTimeMillis()
        val minuto = ahoraReal / 60_000L
        if (minuto != horaMinuto) {
            horaMinuto = minuto
            horaTexto = AmbienteMarTormentoso.formatearHora(ahoraReal, DateFormat.is24HourFormat(context))
        }

        val elapsed = SystemClock.elapsedRealtime() - inicioMs
        val t = elapsed / 1000f

        // 1. Cielo nocturno de tormenta
        canvas.drawRect(0f, 0f, w, h, cieloPaint)

        // 2. Resplandor lejano muy tenue entre nubes (cada ~13 s, breve y discreto para no deslumbrar)
        val cicloRelampago = t % 13.5f
        val alfaRelampago = when {
            cicloRelampago in 2.10f..2.28f -> ((cicloRelampago - 2.10f) / 0.18f) * 24f
            cicloRelampago in 2.28f..2.65f -> (1f - (cicloRelampago - 2.28f) / 0.37f) * 24f
            cicloRelampago in 2.80f..2.94f -> ((cicloRelampago - 2.80f) / 0.14f) * 16f
            cicloRelampago in 2.94f..3.35f -> (1f - (cicloRelampago - 2.94f) / 0.41f) * 16f
            else -> 0f
        }.toInt().coerceIn(0, 26)
        if (alfaRelampago > 0) {
            destelloPaint.alpha = alfaRelampago
            canvas.drawRect(0f, 0f, w, h * 0.65f, destelloPaint)
        }

        // 3. Lluvia diagonal sutil en el horizonte
        if (!bajoConsumo) {
            lluviaPaint.strokeWidth = 1.2f * d
            val gotas = 22
            val dx = -16f * d
            val dy = 34f * d
            for (i in 0 until gotas) {
                val gx = ((i * 173f + t * 85f * (1f + (i % 3) * 0.18f)) % (w + 60f)) - 30f
                val gy = ((i * 97f + t * 260f * (1f + (i % 4) * 0.15f)) % (h * 0.72f))
                canvas.drawLine(gx, gy, gx + dx, gy + dy, lluviaPaint)
            }
        }

        // 4. Capas de oleaje animado
        val pasoX = max(22f, w / if (bajoConsumo) 18f else 28f)
        for ((idxCapa, capa) in capas.withIndex()) {
            val baseY = h * capa.nivel
            val amp = capa.amplitudDp * d
            val fase = t * capa.velocidad + idxCapa * 1.35f
            pathOla.reset()
            pathCresta.reset()
            var x = 0f
            var primero = true
            while (x <= w + pasoX) {
                val xTope = x.coerceAtMost(w)
                val onda1 = sin((xTope * capa.frecuencia + fase).toDouble()).toFloat()
                val onda2 = 0.45f * sin((xTope * capa.frecuencia * 1.85f - fase * 1.3f).toDouble()).toFloat()
                val y = baseY + amp * (onda1 + onda2) * 0.72f
                if (primero) {
                    pathOla.moveTo(0f, h)
                    pathOla.lineTo(0f, y)
                    pathCresta.moveTo(0f, y)
                    primero = false
                } else {
                    pathOla.lineTo(xTope, y)
                    pathCresta.lineTo(xTope, y)
                }
                if (x >= w) break
                x += pasoX
            }
            pathOla.lineTo(w, h)
            pathOla.close()
            olaPaint.color = capa.colorRelleno
            canvas.drawPath(pathOla, olaPaint)

            crestaPaint.color = capa.colorCresta
            crestaPaint.strokeWidth = capa.grosorCrestaDp * d
            canvas.drawPath(pathCresta, crestaPaint)
        }

        // 5. Reloj discreto que se desplaza suavemente (protección anti-quemado)
        val etiquetaPausa = "En pausa"
        val anchoHora = relojPaint.measureText(horaTexto)
        val anchoSub = subRelojPaint.measureText(etiquetaPausa)
        val bloqueW = max(anchoHora, anchoSub)
        val fmHora = relojPaint.fontMetrics
        val fmSub = subRelojPaint.fontMetrics
        val altoHora = fmHora.descent - fmHora.ascent
        val altoSub = fmSub.descent - fmSub.ascent
        val bloqueH = altoHora + 6f * d + altoSub
        val margen = 48f * d
        val (rx, ry) = AmbienteMarTormentoso.posicionReloj(elapsed, w, h, bloqueW, bloqueH, margen)

        canvas.drawText(horaTexto, rx, ry - fmHora.ascent, relojPaint)
        canvas.drawText(etiquetaPausa, rx + 2f * d, ry + altoHora + 6f * d - fmSub.ascent, subRelojPaint)
    }
}
