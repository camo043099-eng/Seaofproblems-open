package app.seaofproblems

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs

/**
 * La firma de PIPE, en código de SOP — dos vistas pequeñas:
 *
 * 1) [FormaDeOndaVista]: la barra de progreso como FORMA DE ONDA de la canción
 *    (así es el reproductor de PIPE): barras verticales con la silueta real de la
 *    pista; lo ya sonado en AMARILLO, lo que falta en gris. Se toca y se arrastra
 *    para buscar. La onda no se inventa: la aprende el reproductor mientras la
 *    canción suena entera (los picos del PCM que el motor ya decodifica) y se
 *    guarda con la canción en el almacén «Sin conexión». Sin onda aprendida
 *    (streaming aún no guardado), dibuja una línea fina de progreso.
 *
 * 2) [IndicadorSonandoVista]: las barritas de ecualizador del renglón que está
 *    sonando (en PIPE acompañan a la pista en curso en las listas). Solo se
 *    mueven mientras suena; en pausa quedan quietas.
 *
 * Colores de la casa: el amarillo es SOLO de la música (progreso e indicador de
 * «sonando ahora»); ningún otro control usa este color.
 */

class FormaDeOndaVista @JvmOverloads constructor(
    contexto: Context,
    attrs: AttributeSet? = null
) : View(contexto, attrs) {

    companion object {
        private val ACENTO = (0xFF shl 24) or Edicion.ACENTO_RGB
        private val GRIS = (0xFF shl 24) or Edicion.GRIS_ONDA_RGB
        private val GRIS_BARRA = (96 shl 24) or Edicion.GRIS_ONDA_RGB
        private const val ENTRADA_MS = 750f
    }

    /** Picos normalizados (0..1) de la pista; vacío = aún no se aprende la onda. */
    private var picos = FloatArray(0)

    /** Progreso de reproducción 0..1 (el objetivo: lo que dibuja la vista lo alcanza con suavidad). */
    var progreso: Float = 0f
        set(valor) {
            val nuevo = valor.coerceIn(0f, 1f)
            if (nuevo == field) return
            val w = width
            val sinCambioPx = !arrastrando && picos.isEmpty() && w > 0 &&
                abs(nuevo - field) * w < 0.5f && abs(nuevo - mostrado) * w < 0.5f
            field = nuevo
            if (!sinCambioPx) invalidate()
        }

    /** Aviso de búsqueda: fracción 0..1 donde el dedo soltó (o tocó). */
    var alBuscar: ((Float) -> Unit)? = null

    /** Repetir un tramo A–B: marcas (fracción 0..1 de la pista, -1 = sin marcar). Se dibujan sobre la onda con el tramo resaltado. */
    var marcaA: Float = -1f
        set(v) { if (field == v) return; field = v; invalidate() }
    var marcaB: Float = -1f
        set(v) { if (field == v) return; field = v; invalidate() }
    /** Toque largo sobre la onda (fracción 0..1): marcar A, luego B, y la tercera vez quitar el tramo. */
    var alPulsoLargo: ((Float) -> Unit)? = null
    private var largoDisparado = false
    private var xDown = 0f
    private val disparoLargo = Runnable {
        if (arrastrando && Math.abs(progreso - (xDown / width.toFloat()).coerceIn(0f, 1f)) < 0.02f) {
            largoDisparado = true; arrastrando = false
            performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
            alPulsoLargo?.invoke((xDown / width.toFloat()).coerceIn(0f, 1f))
            invalidate()
        }
    }

    private fun dibujarMarcas(canvas: Canvas, w: Float, h: Float) {
        if (marcaA < 0f) return
        val d = resources.displayMetrics.density
        val xa = w * marcaA
        val xb = if (marcaB > marcaA) w * marcaB else xa
        val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        if (xb > xa) { p.color = (60 shl 24) or Edicion.ACENTO_RGB; canvas.drawRect(xa, 0f, xb, h, p) }
        p.color = ACENTO; p.strokeWidth = 2.5f * d
        canvas.drawLine(xa, 0f, xa, h, p)
        if (xb > xa) canvas.drawLine(xb, 0f, xb, h, p)
        p.style = android.graphics.Paint.Style.FILL; p.textSize = 10f * d; p.isFakeBoldText = true
        canvas.drawText("A", (xa + 3f * d).coerceAtMost(w - 10f * d), 10f * d, p)
        if (xb > xa) canvas.drawText("B", (xb + 3f * d).coerceAtMost(w - 10f * d), 10f * d, p)
    }

    /** Aviso mientras el dedo recorre la onda (fracción 0..1); sirve para mostrar el tiempo al que se llegaría. */
    var alMover: ((Float) -> Unit)? = null

    /** true mientras el dedo está sobre la onda: el reproductor no debe pisar [progreso] en ese momento. */
    val enArrastre: Boolean get() = arrastrando

    /** true durante un instante tras soltar el dedo: el reproductor aún no llegó a la posición pedida y su lectura vieja haría rebotar la barra. */
    val recienSoltado: Boolean get() = android.os.SystemClock.uptimeMillis() - soltadoMs < 900L
    private var soltadoMs = 0L

    /** true si ya hay una onda aprendida de la pista actual. */
    var acentoPortada: Int = ACENTO
        set(value) { if (field == value) return; field = value; invalidate() }

    val tieneOnda: Boolean get() = picos.isNotEmpty()

    /** true mientras suena: las barras junto al punto de reproducción laten. En pausa quedan quietas. */
    var sonando: Boolean = false
        set(valor) {
            if (field == valor) return
            field = valor
            invalidate()
        }

    /** true cuando la pista ya termino: no hay sonido, asi que las barras bajan hasta quedar en linea. */
    var terminada: Boolean = false
        set(valor) {
            if (field == valor) return
            field = valor
            invalidate()
        }
    private var apagado = 0f

    private val pincelBarra = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pincelLinea = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = GRIS; alpha = 120; strokeWidth = 3f; strokeCap = Paint.Cap.ROUND
    }
    private val pulsoOnda = Runnable {
        if (isAttachedToWindow && visibility == VISIBLE && windowVisibility == VISIBLE) invalidate()
    }
    private var arrastrando = false

    // Estado de la animación (todo se resuelve en onDraw, sin hilos ni animadores sueltos)
    private var mostrado = 0f          // progreso que realmente se dibuja: persigue a [progreso] con suavidad
    private var entrada = 1f           // 0..1: las barras suben de izquierda a derecha cuando llega la onda
    private var entradaInicio = 0L
    private var realce = 0f            // 0..1: las barras se agrandan un poco mientras el dedo está encima

    /** Fija la onda aprendida de la pista (picos 0..1; se re-muestrea al ancho). Las barras suben de izquierda a derecha. */
    fun fijarOnda(amplitudes: FloatArray) {
        picos = amplitudes
        entrada = 0f
        entradaInicio = android.os.SystemClock.uptimeMillis()
        invalidate()
    }

    /** Quita la onda (cambio de pista aún sin onda): vuelve la línea fina. */
    fun limpiarOnda() {
        picos = FloatArray(0)
        progreso = 0f
        mostrado = 0f
        entrada = 1f; entradaInicio = 0L
        invalidate()
    }

    private fun suave(x: Float): Float { val k = 1f - x.coerceIn(0f, 1f); return 1f - k * k * k }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w == 0f || h == 0f) return
        val centroY = h / 2f
        val ahora = android.os.SystemClock.uptimeMillis()

        // --- avance de la animación de este cuadro
        var pendiente = false
        if (entradaInicio > 0L) {
            entrada = ((ahora - entradaInicio) / ENTRADA_MS).coerceIn(0f, 1f)
            if (entrada >= 1f) entradaInicio = 0L else pendiente = true
        }
        val dif = progreso - mostrado
        if (arrastrando || Math.abs(dif) < 0.0004f) mostrado = progreso
        else { mostrado += dif * 0.2f; pendiente = true }
        val objetivoRealce = if (arrastrando) 1f else 0f
        if (Math.abs(objetivoRealce - realce) < 0.01f) realce = objetivoRealce
        else { realce += (objetivoRealce - realce) * 0.22f; pendiente = true }

        val objetivoApagado = if (terminada) 1f else 0f
        if (Math.abs(objetivoApagado - apagado) < 0.01f) apagado = objetivoApagado
        else { apagado += (objetivoApagado - apagado) * 0.12f; pendiente = true }

        if (picos.isEmpty()) {
            // Sin picos medidos se muestra el avance real, sin inventar amplitudes.
            pincelLinea.strokeWidth = 3f * resources.displayMetrics.density
            pincelLinea.strokeCap = Paint.Cap.ROUND
            canvas.drawLine(0f, centroY, w, centroY, pincelLinea)
            pincelLinea.color = acentoPortada; pincelLinea.alpha = 255
            canvas.drawLine(0f, centroY, w * mostrado, centroY, pincelLinea)
            pincelLinea.color = GRIS; pincelLinea.alpha = 110
            dibujarMarcas(canvas, w, h)
            if (pendiente) postInvalidateOnAnimation()
            return
        }

        val densidad = resources.displayMetrics.density
        val anchoBarra = 3.5f * densidad
        val hueco = 2f * densidad
        val paso = anchoBarra + hueco
        val cuantas = (w / paso).toInt().coerceAtLeast(1)
        val altoMax = h * 0.46f * (1f + 0.14f * realce)
        val xCorte = w * mostrado
        val latido = 0.5f + 0.5f * Math.sin(ahora / 240.0).toFloat()    // 0..1, ~1,5 pulsos por segundo
        for (i in 0 until cuantas) {
            // Re-muestreo: el pico mayor del tramo que representa esta barra.
            val desde = (i * picos.size / cuantas).coerceIn(0, picos.size - 1)
            val hasta = (((i + 1) * picos.size) / cuantas).coerceIn(desde + 1, picos.size)
            var pico = 0.08f
            for (j in desde until hasta) if (picos[j] > pico) pico = picos[j]
            val x = i * paso + anchoBarra / 2f
            // Entrada: cada barra sube en su momento (de izquierda a derecha)
            val e = suave(entrada * 1.7f - (i.toFloat() / cuantas) * 0.7f)
            var mitad = pico.coerceIn(0.06f, 1f) * altoMax * (0.12f + 0.88f * e)
            // Junto al punto de reproducción las barras se agrandan y, si suena, laten
            val d = Math.abs(x - xCorte) / paso
            val campana = Math.exp(-(d * d) / 18.0).toFloat()
            mitad *= 1f + campana * (0.06f + if (sonando) 0.12f * latido else 0f)
            mitad = (mitad * (1f - apagado)).coerceIn(1.5f * densidad, h / 2f)
            // La frontera acento/suave se funde en un par de barras en vez de cortar en seco
            val t = ((xCorte - x) / paso + 0.5f).coerceIn(0f, 1f)
            pincelBarra.color = androidx.core.graphics.ColorUtils.blendARGB(GRIS_BARRA, acentoPortada, t)
            canvas.drawRoundRect(
                x - anchoBarra / 2f, centroY - mitad,
                x + anchoBarra / 2f, centroY + mitad,
                anchoBarra / 2f, anchoBarra / 2f, pincelBarra
            )
        }
        dibujarMarcas(canvas, w, h)
        // Mientras algo se mueve (entrada, avance, realce) se pide el siguiente cuadro; en reposo con onda sonando se limita a ~30 fps
        removeCallbacks(pulsoOnda)
        if (pendiente) postInvalidateOnAnimation()
        else if (sonando && isAttachedToWindow && visibility == VISIBLE) postDelayed(pulsoOnda, 33L)
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(pulsoOnda)
        super.onDetachedFromWindow()
    }

    override fun onTouchEvent(evento: MotionEvent): Boolean {
        when (evento.action) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                if (largoDisparado) return true
                if (evento.action == MotionEvent.ACTION_DOWN) { xDown = evento.x; largoDisparado = false; postDelayed(disparoLargo, android.view.ViewConfiguration.getLongPressTimeout().toLong()) }
                else if (Math.abs(evento.x - xDown) > 12f * resources.displayMetrics.density) removeCallbacks(disparoLargo)
                arrastrando = true
                parent?.requestDisallowInterceptTouchEvent(true)
                progreso = (evento.x / width.toFloat()).coerceIn(0f, 1f)
                alMover?.invoke(progreso)
                return true
            }
            MotionEvent.ACTION_UP -> {
                removeCallbacks(disparoLargo)
                if (largoDisparado) { largoDisparado = false; return true }
                if (arrastrando) { alBuscar?.invoke(progreso); soltadoMs = android.os.SystemClock.uptimeMillis() }
                arrastrando = false
                invalidate()
                performClick()
                return true
            }
            MotionEvent.ACTION_CANCEL -> { removeCallbacks(disparoLargo); largoDisparado = false; arrastrando = false; invalidate() }
        }
        return super.onTouchEvent(evento)
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }
}

/** Que pista suena y si esta sonando: lo leen las filas de las listas para mostrar (o no) las barritas del renglon en curso. */
object EstadoSonando {
    @Volatile var url: String? = null
    @Volatile var sonando: Boolean = false
}

class IndicadorSonandoVista @JvmOverloads constructor(
    contexto: Context,
    attrs: AttributeSet? = null
) : View(contexto, attrs) {

    companion object {
        private val ACENTO = (0xFF shl 24) or Edicion.ACENTO_RGB
        private const val BARRAS = 4
        private const val PASO_MS = 130L
    }

    /** Solo se mueve mientras suena; en pausa las barras quedan quietas. */
    var sonando: Boolean = false
        set(valor) {
            if (field == valor) return
            field = valor
            if (valor) {
                removeCallbacks(refresco)
                post(refresco)
            } else {
                removeCallbacks(refresco)
                invalidate()
            }
        }

    private var fase = 0
    private val alturas = floatArrayOf(0.5f, 0.9f, 0.35f, 0.7f)
    private val pincel = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ACENTO }

    private val refresco = object : Runnable {
        override fun run() {
            if (!sonando) return
            fase++
            for (i in 0 until BARRAS) {
                // Paseo suave y desigual: cada barra persigue una meta distinta.
                val meta = 0.25f + 0.75f * abs(kotlin.math.sin((fase + i * 2.3) * 0.9)).toFloat()
                alturas[i] = alturas[i] * 0.55f + meta * 0.45f
            }
            invalidate()
            postDelayed(this, PASO_MS)
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w == 0f || h == 0f) return
        val anchoBarra = w / (BARRAS * 2 - 1)
        for (i in 0 until BARRAS) {
            val alto = alturas[i].coerceIn(0.1f, 1f) * h
            val x = i * anchoBarra * 2f
            canvas.drawRoundRect(
                x, h - alto, x + anchoBarra, h,
                anchoBarra / 2f, anchoBarra / 2f, pincel
            )
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        // Las filas de una lista se reciclan: si volvió a la pantalla sonando, retoma el movimiento
        if (sonando) { removeCallbacks(refresco); post(refresco) }
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(refresco)
        super.onDetachedFromWindow()
    }
}
