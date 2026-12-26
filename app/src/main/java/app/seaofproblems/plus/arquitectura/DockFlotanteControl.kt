package app.seaofproblems.plus.arquitectura

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.DecelerateInterpolator
import android.widget.AbsListView
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat
import app.seaofproblems.R
import kotlin.math.abs

/**
 * Control de histéresis de scroll para el dock flotante que se recoge (puro, probable en JVM).
 * No consume el scroll: acumula deltas en la misma dirección y reinicia al invertirla.
 */
class EstadoColapsoDock(
    private val umbralColapsarPx: Float,
    private val umbralExpandirPx: Float
) {
    var colapsado: Boolean = false
        private set

    private var acumulado = 0f
    private var ultimaDir = 0

    /**
     * Procesa un desplazamiento vertical (`dy > 0` = bajando contenido / leyendo más abajo).
     * Devuelve `true` si cambió el estado [colapsado].
     */
    fun alDesplazar(dy: Float, enInicio: Boolean): Boolean {
        if (enInicio) {
            acumulado = 0f
            ultimaDir = 0
            return if (colapsado) {
                colapsado = false
                true
            } else false
        }
        if (dy == 0f) return false
        val dir = if (dy > 0f) 1 else -1
        if (dir != ultimaDir) {
            acumulado = 0f
            ultimaDir = dir
        }
        acumulado += abs(dy)
        if (!colapsado && dir > 0 && acumulado >= umbralColapsarPx) {
            colapsado = true
            acumulado = 0f
            return true
        }
        if (colapsado && dir < 0 && acumulado >= umbralExpandirPx) {
            colapsado = false
            acumulado = 0f
            return true
        }
        return false
    }

    fun expandir(): Boolean {
        acumulado = 0f
        ultimaDir = 0
        if (!colapsado) return false
        colapsado = false
        return true
    }

    fun colapsar(): Boolean {
        acumulado = 0f
        ultimaDir = 0
        if (colapsado) return false
        colapsado = true
        return true
    }
}

enum class GestoMini {
    NINGUNO,
    ABRIR_REPRODUCTOR,
    SIGUIENTE,
    ANTERIOR
}

/**
 * Árbitro de un solo eje para los gestos del miniplayer (puro, probable en JVM).
 * Sesgo vertical de `1.5×` para evitar confundir el arrastre hacia arriba con un salto lateral.
 */
class ArbitroGestoMini(
    private val touchSlopPx: Float,
    private val sesgoVertical: Float = 1.5f,
    private val umbralHorizontalPx: Float,
    private val umbralVerticalPx: Float
) {
    private var x0 = 0f
    private var y0 = 0f
    private var ejeBloqueado = 0 // 0=sin decidir, 1=horizontal, 2=vertical

    fun iniciar(x: Float, y: Float) {
        x0 = x
        y0 = y
        ejeBloqueado = 0
    }

    fun mover(x: Float, y: Float): Pair<Float, Float> {
        val dx = x - x0
        val dy = y - y0
        if (ejeBloqueado == 0 && (abs(dx) > touchSlopPx || abs(dy) > touchSlopPx)) {
            ejeBloqueado = if (abs(dy) > abs(dx) * sesgoVertical) 2 else 1
        }
        return when (ejeBloqueado) {
            1 -> dx to 0f
            2 -> 0f to dy.coerceAtMost(0f)
            else -> 0f to 0f
        }
    }

    fun soltar(x: Float, y: Float): GestoMini {
        val dx = x - x0
        val dy = y - y0
        val eje = ejeBloqueado
        ejeBloqueado = 0
        return when (eje) {
            2 -> if (dy <= -umbralVerticalPx) GestoMini.ABRIR_REPRODUCTOR else GestoMini.NINGUNO
            1 -> when {
                dx <= -umbralHorizontalPx -> GestoMini.SIGUIENTE
                dx >= umbralHorizontalPx -> GestoMini.ANTERIOR
                else -> GestoMini.NINGUNO
            }
            else -> GestoMini.NINGUNO
        }
    }
}

/** Calcula el margen inferior seguro: respeta la barra del sistema con un piso de `15 dp`. */
object PisoInsets {
    const val PISO_INFERIOR_DP = 15

    fun margenInferiorPx(insetSistemaPx: Int, densidad: Float): Int {
        val piso = (PISO_INFERIOR_DP * densidad).toInt()
        return maxOf(insetSistemaPx, piso)
    }
}

/** Destino del dock flotante (solo iconos vectoriales y etiquetas breves en español). */
data class DestinoDock(
    val id: String,
    val etiqueta: String,
    val iconoRes: Int
)

/**
 * Dock flotante que se recoge de SOP Open (100 % Kotlin + Views, implementación propia):
 *  - Todos los controles táctiles miden ≥ 48 dp (regla familiar `sop-diseno`).
 *  - Franja muerta superior de 8 dp para impedir toques fantasma sobre las tarjetas que pasan debajo.
 *  - Transición expandido ↔ recogido de 180 ms animando solo `translationY`, `scaleX/Y` y `alpha`
 *    (jamás `width`, `height` ni `margin` por cuadro).
 *  - Superficie clara lechosa de `CristalCasa` (sin `OnPreDrawListener` en reposo).
 */
class DockFlotanteView(
    context: Context,
    private val destinos: List<DestinoDock>,
    private val cristal: CristalCasa,
    private val alSeleccionar: (String) -> Unit,
    private val alAbrirMini: () -> Unit,
    private val alPlayPauseMini: () -> Unit,
    private val alSiguienteMini: () -> Unit,
    private val alAnteriorMini: () -> Unit
) : FrameLayout(context) {

    private val d = resources.displayMetrics.density
    private val interpolador = DecelerateInterpolator()
    private val controlColapso = EstadoColapsoDock(
        umbralColapsarPx = 50f * d,
        umbralExpandirPx = 32f * d
    )
    private val slop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private val arbitroMini = ArbitroGestoMini(
        touchSlopPx = slop,
        sesgoVertical = 1.5f,
        umbralHorizontalPx = 72f * d,
        umbralVerticalPx = 56f * d
    )

    private var presupuesto: PresupuestoVisual =
        PoliticaRendimiento.presupuestoPara(NivelRendimiento.EQUILIBRADO, Runtime.getRuntime().maxMemory())
    private var destinoActivoId: String = destinos.firstOrNull()?.id.orEmpty()
    private var miniVisible: Boolean = false
    private var miniSonando: Boolean = false
    private var miniProgreso: Float = 0f
    private var miniTituloTexto: String = ""
    private var miniSubTexto: String = ""
    private var miniModoTexto: String = "Solo Música"
    private var insetInferiorPx: Int = PisoInsets.margenInferiorPx(0, d)
    private var ultimaReservaNotificadaPx: Int = -1
    private var alCambiarAlturaReserva: ((Int) -> Unit)? = null

    private val bloqueExpandido = LinearLayout(context)
    private val contenedorMini = FrameLayout(context)
    private val filaExpandidaMini = LinearLayout(context)
    private val barraProgresoPista = View(context)
    private val barraProgresoRelleno = View(context)
    private val barraTabs = LinearLayout(context)
    private val filaRecogida = LinearLayout(context)
    private val guardiaToques = View(context)

    private val vistasTab = HashMap<String, LinearLayout>()
    private val iconosTab = HashMap<String, ImageView>()
    private val labelsTab = HashMap<String, TextView>()

    private val marcoMiniPortada = FrameLayout(context)
    private val ivMiniPortada = ImageView(context)
    private val pulsarMini = PulsarBarrasVista(context)
    private val tvMiniTitulo = TextView(context)
    private val tvMiniSub = TextView(context)
    private val btnMiniPlay = ImageView(context)
    private val btnMiniNext = ImageView(context)

    private val chipActivoIcono = ImageView(context)
    private val chipActivoLabel = TextView(context)
    private val pulsarCompacto = PulsarBarrasVista(context)
    private val btnCompactoPlay = ImageView(context)
    private val tvCompactoTitulo = TextView(context)
    private val btnExpandirDock = ImageView(context)

    private var ultimoScrollY = 0
    private var ultimoPrimerItemList = 0
    private var ultimoTopList = 0

    init {
        clipChildren = false
        clipToPadding = false
        isClickable = false
        // Velo suave anti-bandas detrás del dock: el contenido se funde limpiamente al llegar abajo
        background = cristal.degradadoSuave(col(R.color.mar_fondo), arribaHaciaAbajo = false)

        val columna = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
        }

        // Guardia de toques de 8 dp encima del dock: evita abrir tarjetas justo al rozar el borde
        guardiaToques.apply {
            isClickable = true
            isFocusable = false
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            setBackgroundColor(Color.TRANSPARENT)
        }
        columna.addView(guardiaToques, LinearLayout.LayoutParams(-1, dp(8)))

        val areaDock = FrameLayout(context).apply {
            clipChildren = false
            clipToPadding = false
            setPadding(dp(12), 0, dp(12), 0)
        }

        // ---- Estado expandido: miniplayer arriba + barra de pestañas abajo ----
        bloqueExpandido.apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
        }
        construirMiniExpandido()
        construirBarraTabs()
        bloqueExpandido.addView(
            contenedorMini,
            LinearLayout.LayoutParams(-1, dp(62)).apply { bottomMargin = dp(8) }
        )
        bloqueExpandido.addView(barraTabs, LinearLayout.LayoutParams(-1, dp(64)))

        // ---- Estado recogido: una sola fila compacta con controles >= 48 dp ----
        construirFilaRecogida()
        filaRecogida.visibility = View.GONE
        filaRecogida.alpha = 0f
        filaRecogida.translationY = dp(18).toFloat()

        areaDock.addView(bloqueExpandido, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        areaDock.addView(filaRecogida, FrameLayout.LayoutParams(-1, dp(56), Gravity.BOTTOM))

        // Medición real para garantizar que el miniplayer jamás tape la última tarjeta
        val observadorLayout = View.OnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
            if ((bottom - top) != (oldBottom - oldTop)) notificarAlturaReserva()
        }
        bloqueExpandido.addOnLayoutChangeListener(observadorLayout)
        filaRecogida.addOnLayoutChangeListener(observadorLayout)

        columna.addView(areaDock, LinearLayout.LayoutParams(-1, -2))
        addView(columna, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))

        aplicarInsets(0)
        aplicarPresupuesto(presupuesto)
        pintarTabs()
        actualizarVisibilidadMini()
    }

    private fun dp(v: Int): Int = (v * d).toInt()
    private fun col(res: Int): Int = ContextCompat.getColor(context, res)

    @android.annotation.SuppressLint("ClickableViewAccessibility")
    private fun construirMiniExpandido() {
        contenedorMini.apply {
            clipChildren = false
            clipToPadding = false
            isClickable = true
            isFocusable = true
            contentDescription = "Abrir reproductor Solo Música"
        }
        filaExpandidaMini.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(6), dp(6), dp(8))
            isClickable = false
            isFocusable = false
        }
        marcoMiniPortada.apply {
            background = cristal.obtenerPlaca(col(R.color.pastel_lila), col(R.color.mar_borde), dp(10).toFloat(), maxOf(1, dp(1)))
            clipToOutline = true
        }
        ivMiniPortada.scaleType = ImageView.ScaleType.CENTER_CROP
        marcoMiniPortada.addView(ImageView(context).apply {
            setImageResource(R.drawable.ic_nav_musica)
            setColorFilter(col(R.color.mar_acento))
            setPadding(dp(10), dp(10), dp(10), dp(10))
        }, FrameLayout.LayoutParams(-1, -1))
        marcoMiniPortada.addView(ivMiniPortada, FrameLayout.LayoutParams(-1, -1))
        filaExpandidaMini.addView(marcoMiniPortada, LinearLayout.LayoutParams(dp(44), dp(44)).apply { marginEnd = dp(10) })

        val textos = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val filaTitulo = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        pulsarMini.fijarColor(col(R.color.mar_acento))
        pulsarMini.visibility = View.GONE
        tvMiniTitulo.apply {
            textSize = 14f
            setTypeface(null, Typeface.BOLD)
            setTextColor(col(R.color.mar_texto))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        filaTitulo.addView(pulsarMini, LinearLayout.LayoutParams(dp(12), dp(12)).apply { marginEnd = dp(6) })
        filaTitulo.addView(tvMiniTitulo, LinearLayout.LayoutParams(0, -2, 1f))
        tvMiniSub.apply {
            textSize = 12f
            setTextColor(col(R.color.mar_texto_suave))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        textos.addView(filaTitulo)
        textos.addView(tvMiniSub)
        filaExpandidaMini.addView(textos, LinearLayout.LayoutParams(0, -2, 1f))

        btnMiniPlay.apply {
            setImageResource(R.drawable.ic_mus_play)
            setColorFilter(col(R.color.mar_texto))
            setPadding(dp(12), dp(12), dp(12), dp(12))
            contentDescription = "Reproducir o pausar"
            setOnClickListener { alPlayPauseMini() }
        }
        btnMiniNext.apply {
            setImageResource(R.drawable.ic_mus_next)
            setColorFilter(col(R.color.mar_texto_suave))
            setPadding(dp(12), dp(12), dp(12), dp(12))
            contentDescription = "Siguiente"
            setOnClickListener { alSiguienteMini() }
        }
        TransicionesCasa.instalarPulsoTactil(btnMiniPlay) { presupuesto }
        TransicionesCasa.instalarPulsoTactil(btnMiniNext) { presupuesto }
        // Controles >= 48 dp para la familia (sop-diseno)
        filaExpandidaMini.addView(btnMiniPlay, LinearLayout.LayoutParams(dp(48), dp(48)))
        filaExpandidaMini.addView(btnMiniNext, LinearLayout.LayoutParams(dp(48), dp(48)))

        contenedorMini.addView(filaExpandidaMini, FrameLayout.LayoutParams(-1, -1))

        // Línea de progreso fina de 2 dp impulsada solo por scaleX (cero re-layout por tick)
        barraProgresoPista.background = cristal.obtenerPlaca(col(R.color.mar_borde), Color.TRANSPARENT, dp(1).toFloat(), 0)
        barraProgresoRelleno.apply {
            background = cristal.obtenerPlaca(col(R.color.mar_acento), Color.TRANSPARENT, dp(1).toFloat(), 0)
            pivotX = 0f
            pivotY = 0f
            scaleX = 0f
        }
        val lpBarra = FrameLayout.LayoutParams(-1, dp(2), Gravity.BOTTOM).apply {
            leftMargin = dp(18)
            rightMargin = dp(18)
            bottomMargin = dp(3)
        }
        contenedorMini.addView(barraProgresoPista, lpBarra)
        contenedorMini.addView(barraProgresoRelleno, FrameLayout.LayoutParams(-1, dp(2), Gravity.BOTTOM).apply {
            leftMargin = dp(18)
            rightMargin = dp(18)
            bottomMargin = dp(3)
        })

        var movido = false
        contenedorMini.setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    movido = false
                    arbitroMini.iniciar(ev.rawX, ev.rawY)
                }
                MotionEvent.ACTION_MOVE -> {
                    val (dx, dy) = arbitroMini.mover(ev.rawX, ev.rawY)
                    if (dx != 0f || dy != 0f) {
                        movido = true
                        v.translationX = dx * 0.35f
                        v.translationY = dy * 0.35f
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val g = if (ev.actionMasked == MotionEvent.ACTION_UP) {
                        arbitroMini.soltar(ev.rawX, ev.rawY)
                    } else GestoMini.NINGUNO
                    if (presupuesto.animacionesCompositor) {
                        v.animate().translationX(0f).translationY(0f).setDuration(140L).setInterpolator(interpolador).start()
                    } else {
                        v.translationX = 0f
                        v.translationY = 0f
                    }
                    when (g) {
                        GestoMini.ABRIR_REPRODUCTOR -> { alAbrirMini(); return@setOnTouchListener true }
                        GestoMini.SIGUIENTE -> { alSiguienteMini(); return@setOnTouchListener true }
                        GestoMini.ANTERIOR -> { alAnteriorMini(); return@setOnTouchListener true }
                        GestoMini.NINGUNO -> if (!movido && ev.actionMasked == MotionEvent.ACTION_UP) {
                            alAbrirMini()
                            return@setOnTouchListener true
                        }
                    }
                }
            }
            true
        }
    }

    private fun construirBarraTabs() {
        barraTabs.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6), dp(6), dp(6), dp(6))
        }
        for (dest in destinos) {
            val item = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                minimumHeight = dp(52)
                isClickable = true
                isFocusable = true
                contentDescription = dest.etiqueta
                setOnClickListener {
                    if (dest.id == destinoActivoId) {
                        expandir()
                    } else {
                        alSeleccionar(dest.id)
                    }
                }
            }
            val ic = ImageView(context).apply {
                setImageResource(dest.iconoRes)
                scaleType = ImageView.ScaleType.FIT_CENTER
            }
            val lbl = TextView(context).apply {
                text = dest.etiqueta
                textSize = 11.5f
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            item.addView(ic, LinearLayout.LayoutParams(dp(22), dp(22)))
            item.addView(lbl, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(2) })
            TransicionesCasa.instalarPulsoTactil(item) { presupuesto }
            vistasTab[dest.id] = item
            iconosTab[dest.id] = ic
            labelsTab[dest.id] = lbl
            barraTabs.addView(item, LinearLayout.LayoutParams(0, dp(52), 1f).apply {
                if (dest != destinos.first()) marginStart = dp(2)
            })
        }
    }

    private fun construirFilaRecogida() {
        filaRecogida.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val chipActivo = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(48)
            setPadding(dp(14), dp(6), dp(14), dp(6))
            isClickable = true
            isFocusable = true
            setOnClickListener { expandir() }
        }
        chipActivoIcono.scaleType = ImageView.ScaleType.FIT_CENTER
        chipActivoLabel.apply {
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            setTextColor(col(R.color.mar_acento))
            maxLines = 1
        }
        chipActivo.addView(chipActivoIcono, LinearLayout.LayoutParams(dp(20), dp(20)).apply { marginEnd = dp(6) })
        chipActivo.addView(chipActivoLabel)
        TransicionesCasa.instalarPulsoTactil(chipActivo) { presupuesto }
        filaRecogida.addView(chipActivo, LinearLayout.LayoutParams(-2, dp(48)).apply { marginEnd = dp(8) })

        val miniCompacto = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), 0, dp(4), 0)
            isClickable = true
            isFocusable = true
            setOnClickListener { alAbrirMini() }
        }
        pulsarCompacto.fijarColor(col(R.color.mar_acento))
        pulsarCompacto.visibility = View.GONE
        tvCompactoTitulo.apply {
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            setTextColor(col(R.color.mar_texto))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        btnCompactoPlay.apply {
            setImageResource(R.drawable.ic_mus_play)
            setColorFilter(col(R.color.mar_acento))
            setPadding(dp(12), dp(12), dp(12), dp(12))
            contentDescription = "Reproducir o pausar"
            setOnClickListener { alPlayPauseMini() }
        }
        TransicionesCasa.instalarPulsoTactil(btnCompactoPlay) { presupuesto }
        miniCompacto.addView(pulsarCompacto, LinearLayout.LayoutParams(dp(11), dp(11)).apply { marginEnd = dp(6) })
        miniCompacto.addView(tvCompactoTitulo, LinearLayout.LayoutParams(0, -2, 1f))
        miniCompacto.addView(btnCompactoPlay, LinearLayout.LayoutParams(dp(48), dp(48)))
        filaRecogida.addView(miniCompacto, LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginEnd = dp(8) })

        btnExpandirDock.apply {
            setImageResource(R.drawable.ic_op_chevron_abajo)
            rotation = 180f
            setColorFilter(col(R.color.mar_texto))
            setPadding(dp(12), dp(12), dp(12), dp(12))
            contentDescription = "Expandir barra"
            isClickable = true
            isFocusable = true
            setOnClickListener { expandir() }
        }
        TransicionesCasa.instalarPulsoTactil(btnExpandirDock) { presupuesto }
        filaRecogida.addView(btnExpandirDock, LinearLayout.LayoutParams(dp(48), dp(48)))

        chipActivo.tag = "placa_dock"
        miniCompacto.tag = "placa_dock"
        btnExpandirDock.tag = "placa_dock"
    }

    fun aplicarPresupuesto(nuevo: PresupuestoVisual) {
        presupuesto = nuevo
        val borde = col(R.color.mar_borde)
        val superF = col(R.color.mar_superficie)
        val pxBorde = maxOf(1, dp(1))
        cristal.aplicarSuperficie(barraTabs, nuevo, superF, borde, dp(28).toFloat(), pxBorde)
        cristal.aplicarSuperficie(contenedorMini, nuevo, superF, borde, dp(20).toFloat(), pxBorde)
        for (i in 0 until filaRecogida.childCount) {
            val ch = filaRecogida.getChildAt(i)
            if (ch.tag == "placa_dock") {
                cristal.aplicarSuperficie(ch, nuevo, superF, borde, dp(24).toFloat(), pxBorde)
            }
        }
        actualizarIndicadoresSonando()
    }

    fun aplicarInsets(insetNavBarBottomPx: Int) {
        insetInferiorPx = PisoInsets.margenInferiorPx(insetNavBarBottomPx, d)
        setPadding(0, 0, 0, insetInferiorPx)
        notificarAlturaReserva()
    }

    fun fijarDestinoActivo(id: String) {
        val cambio = id != destinoActivoId
        destinoActivoId = id
        pintarTabs(animarCambio = cambio)
    }

    fun actualizarMini(
        visible: Boolean,
        titulo: String,
        subtitulo: String,
        sonando: Boolean,
        modoEtiqueta: String,
        progreso: Float = miniProgreso
    ) {
        val cambioVis = visible != miniVisible
        miniVisible = visible
        miniTituloTexto = titulo
        miniSubTexto = subtitulo
        miniSonando = sonando
        miniModoTexto = modoEtiqueta
        miniProgreso = progreso.coerceIn(0f, 1f)
        tvMiniTitulo.text = titulo.ifBlank { "Sin pista activa" }
        tvMiniSub.text = listOfNotNull(subtitulo.takeIf { it.isNotBlank() }, modoEtiqueta.takeIf { it.isNotBlank() }).joinToString(" · ")
        tvCompactoTitulo.text = titulo.ifBlank { modoEtiqueta }
        val icPlay = if (sonando) R.drawable.ic_mus_pause else R.drawable.ic_mus_play
        btnMiniPlay.setImageResource(icPlay)
        btnCompactoPlay.setImageResource(icPlay)
        barraProgresoRelleno.scaleX = miniProgreso
        actualizarIndicadoresSonando()
        if (cambioVis) actualizarVisibilidadMini()
    }

    fun fijarProgresoMini(fraccion: Float) {
        miniProgreso = fraccion.coerceIn(0f, 1f)
        barraProgresoRelleno.scaleX = miniProgreso
    }

    private fun actualizarIndicadoresSonando() {
        val mostrar = miniVisible && miniSonando
        pulsarMini.visibility = if (mostrar) View.VISIBLE else View.GONE
        pulsarCompacto.visibility = if (mostrar) View.VISIBLE else View.GONE
        val permitir = presupuesto.animacionesCompositor
        pulsarMini.fijarActivo(mostrar, permitir)
        pulsarCompacto.fijarActivo(mostrar, permitir)
    }

    fun vistaPortadaMini(): ImageView = ivMiniPortada

    fun obtenerRectPortadaMini(contenedor: View): RectSimple? = when {
        controlColapso.colapsado || !miniVisible -> null
        else -> GeometriaVuelo.rectDeVistaEn(marcoMiniPortada, contenedor)
    }

    private fun actualizarVisibilidadMini() {
        contenedorMini.visibility = if (miniVisible) View.VISIBLE else View.GONE
        notificarAlturaReserva()
    }

    private fun pintarTabs(animarCambio: Boolean = false) {
        val acento = col(R.color.mar_acento)
        val suave = col(R.color.mar_texto_suave)
        val lila = col(R.color.pastel_lila)
        for (dest in destinos) {
            val activo = dest.id == destinoActivoId
            val ic = iconosTab[dest.id]
            ic?.setColorFilter(if (activo) acento else suave)
            labelsTab[dest.id]?.apply {
                setTextColor(if (activo) acento else suave)
                setTypeface(null, if (activo) Typeface.BOLD else Typeface.NORMAL)
            }
            val item = vistasTab[dest.id]
            item?.background = if (activo) {
                cristal.obtenerPlaca(lila, Color.TRANSPARENT, dp(22).toFloat(), 0)
            } else null
            if (activo) {
                if (animarCambio && presupuesto.animacionesCompositor && ic != null) {
                    ic.scaleX = 0.88f
                    ic.scaleY = 0.88f
                    ic.animate().scaleX(1f).scaleY(1f).setDuration(170L).setInterpolator(interpolador).start()
                }
                chipActivoIcono.setImageResource(dest.iconoRes)
                chipActivoIcono.setColorFilter(acento)
                chipActivoLabel.text = dest.etiqueta
            }
        }
    }

    fun alturaReservaPx(): Int {
        val estimadoBarraPx = dp(if (controlColapso.colapsado) 56 else if (miniVisible) 134 else 64)
        val medido = if (controlColapso.colapsado) {
            filaRecogida.measuredHeight
        } else {
            bloqueExpandido.measuredHeight
        }
        val barraFinal = if (medido > 0) medido else estimadoBarraPx
        return barraFinal + dp(20) + insetInferiorPx // 8 dp guardia + 12 dp aire sobre el dock
    }

    fun alCambiarReserva(cb: (Int) -> Unit) {
        alCambiarAlturaReserva = cb
        ultimaReservaNotificadaPx = alturaReservaPx()
        cb(ultimaReservaNotificadaPx)
    }

    private fun notificarAlturaReserva() {
        val nueva = alturaReservaPx()
        if (nueva != ultimaReservaNotificadaPx) {
            ultimaReservaNotificadaPx = nueva
            alCambiarAlturaReserva?.invoke(nueva)
        }
    }

    fun expandir() {
        if (controlColapso.expandir()) animarEstado(false)
    }

    fun colapsar() {
        if (controlColapso.colapsar()) animarEstado(true)
    }

    private fun animarEstado(colapsado: Boolean) {
        val entra = if (colapsado) filaRecogida else bloqueExpandido
        val sale = if (colapsado) bloqueExpandido else filaRecogida
        notificarAlturaReserva()
        if (!presupuesto.animacionesCompositor) {
            sale.visibility = View.GONE
            sale.alpha = 0f
            sale.translationY = dp(18).toFloat()
            entra.visibility = View.VISIBLE
            entra.alpha = 1f
            entra.translationY = 0f
            entra.scaleX = 1f
            entra.scaleY = 1f
            return
        }
        entra.visibility = View.VISIBLE
        entra.alpha = 0f
        entra.translationY = dp(14).toFloat()
        entra.scaleX = 0.96f
        entra.scaleY = 0.96f
        sale.animate().cancel()
        entra.animate().cancel()
        sale.animate()
            .alpha(0f)
            .translationY(dp(16).toFloat())
            .scaleX(0.96f)
            .scaleY(0.96f)
            .setDuration(150L)
            .setInterpolator(interpolador)
            .withEndAction { sale.visibility = View.GONE }
            .start()
        entra.animate()
            .alpha(1f)
            .translationY(0f)
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(180L)
            .setInterpolator(interpolador)
            .start()
    }

    fun acoplarScrollView(sv: ScrollView) {
        ultimoScrollY = sv.scrollY
        sv.setOnScrollChangeListener { _, _, scrollY, _, oldScrollY ->
            val dy = (scrollY - oldScrollY).toFloat()
            if (dy != 0f) cristal.relojScroll.marcarMovimiento(android.os.SystemClock.uptimeMillis())
            if (controlColapso.alDesplazar(dy, scrollY <= dp(6))) {
                animarEstado(controlColapso.colapsado)
            }
            ultimoScrollY = scrollY
        }
    }

    fun acoplarListView(lv: AbsListView) {
        ultimoPrimerItemList = 0
        ultimoTopList = 0
        lv.setOnScrollListener(object : AbsListView.OnScrollListener {
            override fun onScrollStateChanged(view: AbsListView?, scrollState: Int) {
                if (scrollState != AbsListView.OnScrollListener.SCROLL_STATE_IDLE) {
                    cristal.relojScroll.marcarMovimiento(android.os.SystemClock.uptimeMillis())
                }
            }

            override fun onScroll(
                view: AbsListView?,
                firstVisibleItem: Int,
                visibleItemCount: Int,
                totalItemCount: Int
            ) {
                val primero = view?.getChildAt(0) ?: return
                val top = primero.top
                val enInicio = firstVisibleItem == 0 && top >= 0
                val dy = when {
                    firstVisibleItem > ultimoPrimerItemList -> dp(24).toFloat()
                    firstVisibleItem < ultimoPrimerItemList -> -dp(24).toFloat()
                    else -> (ultimoTopList - top).toFloat()
                }
                ultimoPrimerItemList = firstVisibleItem
                ultimoTopList = top
                if (dy != 0f) cristal.relojScroll.marcarMovimiento(android.os.SystemClock.uptimeMillis())
                if (controlColapso.alDesplazar(dy, enInicio)) {
                    animarEstado(controlColapso.colapsado)
                }
            }
        })
    }
}
