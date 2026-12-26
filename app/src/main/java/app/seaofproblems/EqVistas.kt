package app.seaofproblems

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.view.View
import kotlin.math.max

/**
 * Curva de respuesta de frecuencia del ecualizador (20 Hz .. 20 kHz, ±18 dB),
 * dibujada sobre cuadrícula logarítmica con relleno metálico suave (SOP).
 */
class CurvaEqVista(ctx: Context, private val acento: Int, private val textoSuave: Int) : View(ctx) {
    private val d = resources.displayMetrics.density
    private val pGrid = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = (textoSuave and 0x00FFFFFF) or 0x33000000
        strokeWidth = max(1f, 0.8f * d)
    }
    private val pCero = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = (textoSuave and 0x00FFFFFF) or 0x66000000
        strokeWidth = max(1f, 1.1f * d)
    }
    private val pTxt = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = (textoSuave and 0x00FFFFFF) or 0xCC000000.toInt()
        textSize = 9.5f * d
    }
    private val pLinea = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = acento
        style = Paint.Style.STROKE
        strokeWidth = 2.1f * d
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }
    private val pFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private var puntos = FloatArray(96)

    fun actualizar(curvaDb: FloatArray) {
        puntos = curvaDb
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 4f || h <= 4f) return
        val padL = 24f * d; val padR = 8f * d; val padT = 8f * d; val padB = 18f * d
        val cw = w - padL - padR; val ch = h - padT - padB
        if (cw <= 4f || ch <= 4f) return

        val yCero = padT + ch * 0.5f
        for (db in intArrayOf(-12, -6, 0, 6, 12)) {
            val y = yCero - (db / 18f) * (ch * 0.5f)
            canvas.drawLine(padL, y, padL + cw, y, if (db == 0) pCero else pGrid)
            if (db == 12 || db == 0 || db == -12) {
                canvas.drawText(if (db > 0) "+$db" else "$db", 2f * d, y + 3f * d, pTxt)
            }
        }
        val marcasFreq = listOf(0.0f to "20", 0.23f to "100", 0.56f to "1k", 0.89f to "10k")
        for ((f, label) in marcasFreq) {
            val x = padL + f * cw
            canvas.drawLine(x, padT, x, padT + ch, pGrid)
            canvas.drawText(label, (x - 6f * d).coerceAtLeast(padL), h - 4f * d, pTxt)
        }

        if (puntos.size < 2) return
        val path = Path()
        val fill = Path()
        for (i in puntos.indices) {
            val x = padL + (i.toFloat() / (puntos.size - 1)) * cw
            val y = (yCero - (puntos[i].coerceIn(-18f, 18f) / 18f) * (ch * 0.5f)).coerceIn(padT, padT + ch)
            if (i == 0) {
                path.moveTo(x, y)
                fill.moveTo(x, yCero)
                fill.lineTo(x, y)
            } else {
                path.lineTo(x, y)
                fill.lineTo(x, y)
            }
        }
        fill.lineTo(padL + cw, yCero)
        fill.close()
        pFill.shader = LinearGradient(
            0f, padT, 0f, padT + ch,
            (acento and 0x00FFFFFF) or 0x55000000,
            (acento and 0x00FFFFFF) or 0x08000000,
            Shader.TileMode.CLAMP
        )
        canvas.drawPath(fill, pFill)
        canvas.drawPath(path, pLinea)
    }
}

/**
 * Medidor de energía real en 8 bandas (60 Hz .. 12 kHz) alimentado por [EqAvanzado.energia8].
 */
class BarrasEnergiaVista(ctx: Context, private val acento: Int, private val textoSuave: Int) : View(ctx) {
    private val d = resources.displayMetrics.density
    private val pFondo = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = (textoSuave and 0x00FFFFFF) or 0x22000000
    }
    private val pBarra = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = acento }
    private val pTxt = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = (textoSuave and 0x00FFFFFF) or 0xCC000000.toInt()
        textSize = 9.5f * d
        textAlign = Paint.Align.CENTER
    }
    private val rect = RectF()
    private val refresco = object : Runnable {
        override fun run() {
            if (!isAttachedToWindow) return
            invalidate()
            postDelayed(this, 60L)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        removeCallbacks(refresco)
        post(refresco)
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(refresco)
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 8f || h <= 20f) return
        val labelH = 14f * d
        val barArea = (h - labelH - 4f * d).coerceAtLeast(8f)
        val n = 8
        val gap = 6f * d
        val bw = (w - gap * (n + 1)) / n
        val r = 2.5f * d
        for (i in 0 until n) {
            val left = gap + i * (bw + gap)
            val right = left + bw
            rect.set(left, 2f * d, right, 2f * d + barArea)
            canvas.drawRoundRect(rect, r, r, pFondo)
            val nivel = EqAvanzado.energia8[i].coerceIn(0.02f, 1f)
            val bh = barArea * nivel
            rect.set(left, 2f * d + (barArea - bh), right, 2f * d + barArea)
            canvas.drawRoundRect(rect, r, r, pBarra)
            canvas.drawText(EqAvanzado.ETIQUETAS_8_BANDAS[i], (left + right) * 0.5f, h - 2f * d, pTxt)
        }
    }
}
