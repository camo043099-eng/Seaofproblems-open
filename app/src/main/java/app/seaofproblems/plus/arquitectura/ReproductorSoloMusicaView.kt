package app.seaofproblems.plus.arquitectura

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import app.seaofproblems.Letras
import app.seaofproblems.R
import app.seaofproblems.plus.AnalizadorFlacLab
import app.seaofproblems.plus.PistaAudioFuente
import java.util.concurrent.ExecutorService

/**
 * Reproductor **Solo Música** fresco propio de SOP Open (100 % Kotlin + Views, sin Compose):
 *  - Portada protagonista grande sin marco duro con fondo precocinado 56×56 + velo claro pastel (WCAG legible).
 *  - Todos los botones ≥ 48 dp (regla familiar `sop-diseno`).
 *  - Arrastrar hacia abajo cierra suavemente; `BACK` cierra primero la letra/capa y después el reproductor.
 *  - Muestra etiqueta técnica honesta (`FLAC · 16 bits · 44,1 kHz` / `Salida sin confirmar`),
 *    conmutador honesto `Solo Música` / `Video`, tarjeta de letra incrustada sin créditos y accesos a `Cola`,
 *    `Ecualizador` y `Detalle`.
 */
class ReproductorSoloMusicaView(
    context: Context,
    private val cristal: CristalCasa,
    private val cargador: CargadorImagenesCasa,
    private val hiloFondo: ExecutorService,
    private val presupuesto: () -> PresupuestoVisual,
    private val alCerrar: () -> Unit,
    private val alPlayPause: () -> Unit,
    private val alSiguiente: () -> Unit,
    private val alAnterior: () -> Unit,
    private val alBuscarPos: (Long) -> Unit,
    private val alAlternarAleatorio: () -> Unit,
    private val alCiclarRepetir: () -> Unit,
    private val alCambiarModoDosEnUno: (ModoVistaDosEnUno) -> Unit,
    private val alAbrirCola: () -> Unit,
    private val alAbrirEcualizador: () -> Unit,
    private val alAbrirDetalle: (PistaAudioFuente) -> Unit
) : FrameLayout(context) {

    private val d = resources.displayMetrics.density
    private val layoutRaiz = LinearLayout(context)
    private val topBar = LinearLayout(context)
    private val fondoCapa = View(context)
    private val scroll = ScrollView(context)
    private val cont = LinearLayout(context)
    private val cajaPortada = FrameLayout(context)
    private val ivSinPortada = ImageView(context)
    private val ivPortada = ImageView(context)
    private val tvTitulo = TextView(context)
    private val tvArtista = TextView(context)
    private val tvBadge = TextView(context)
    private val tvError = TextView(context)
    private val tvAvisoModo = TextView(context)
    private val seek = SeekBar(context)
    private val tvPos = TextView(context)
    private val tvDur = TextView(context)
    private val btnAleatorio = ImageView(context)
    private val btnAnterior = ImageView(context)
    private val btnPlay = ImageView(context)
    private val btnSiguiente = ImageView(context)
    private val btnRepetir = ImageView(context)
    private val pillSoloMusica = TextView(context)
    private val pillVideo = TextView(context)
    private val cardLetra = LinearLayout(context)
    private val tvLetraTexto = TextView(context)
    private val tvMotor = TextView(context)

    private var pistaMostrada: PistaAudioFuente? = null
    private var claveFondoAplicado: String? = null
    private var arrastrandoBarra = false
    private var letraAbierta = false
    private var enVueloPortada = false
    private var insetTopPx = 0
    private var insetBottomPx = 0

    init {
        isClickable = true
        isFocusable = true
        fondoCapa.background = fondoClaroBase()
        addView(fondoCapa, LayoutParams(-1, -1))

        layoutRaiz.orientation = LinearLayout.VERTICAL
        cont.apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(20), dp(4), dp(20), dp(20))
        }

        // Cabecera fija fuera del ScrollView: nunca se mete debajo de la barra de estado al leer letra
        topBar.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(6))
        }
        val btnMin = ImageView(context).apply {
            setImageResource(R.drawable.ic_mus_abajo)
            setColorFilter(col(R.color.mar_texto))
            setPadding(dp(12), dp(12), dp(12), dp(12))
            contentDescription = "Minimizar reproductor"
            background = cristal.obtenerPlaca(col(R.color.mar_superficie), col(R.color.mar_borde), dp(24).toFloat(), maxOf(1, dp(1)))
            setOnClickListener { alCerrar() }
        }
        TransicionesCasa.instalarPulsoTactil(btnMin, presupuesto)
        topBar.addView(btnMin, LinearLayout.LayoutParams(dp(48), dp(48)))
        topBar.addView(TextView(context).apply {
            text = "Solo Música"
            textSize = 15f
            gravity = Gravity.CENTER
            setTypeface(null, Typeface.BOLD)
            setTextColor(col(R.color.mar_texto))
        }, LinearLayout.LayoutParams(0, -2, 1f))
        val btnDet = ImageView(context).apply {
            setImageResource(R.drawable.ic_op_ojo)
            setColorFilter(col(R.color.mar_texto))
            setPadding(dp(12), dp(12), dp(12), dp(12))
            contentDescription = "Detalles de audio"
            background = cristal.obtenerPlaca(col(R.color.mar_superficie), col(R.color.mar_borde), dp(24).toFloat(), maxOf(1, dp(1)))
            setOnClickListener { pistaMostrada?.let(alAbrirDetalle) }
        }
        TransicionesCasa.instalarPulsoTactil(btnDet, presupuesto)
        topBar.addView(btnDet, LinearLayout.LayoutParams(dp(48), dp(48)))
        layoutRaiz.addView(topBar, LinearLayout.LayoutParams(-1, -2))

        // Portada protagonista grande (proporcionada para que todo el reproductor quepa en una sola vista)
        val lado = minOf(dp(256), (resources.displayMetrics.widthPixels * 0.64f).toInt())
        cajaPortada.apply {
            background = cristal.obtenerPlaca(col(R.color.pastel_lila), Color.TRANSPARENT, dp(26).toFloat(), 0)
            elevation = dp(8).toFloat()
            clipToOutline = true
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(v: View, o: Outline) {
                    o.setRoundRect(0, 0, v.width, v.height, dp(26).toFloat())
                }
            }
        }
        ivSinPortada.apply {
            setImageResource(R.drawable.ic_nav_musica)
            setColorFilter(col(R.color.mar_acento))
        }
        ivPortada.scaleType = ImageView.ScaleType.CENTER_CROP
        cajaPortada.addView(ivSinPortada, LayoutParams(dp(64), dp(64), Gravity.CENTER))
        cajaPortada.addView(ivPortada, LayoutParams(-1, -1))
        cont.addView(cajaPortada, LinearLayout.LayoutParams(lado, lado).apply {
            topMargin = dp(12)
            bottomMargin = dp(14)
        })

        // Título, artista y etiqueta técnica honesta
        tvTitulo.apply {
            textSize = 23f
            gravity = Gravity.CENTER
            setTypeface(null, Typeface.BOLD)
            setTextColor(col(R.color.mar_texto))
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        tvArtista.apply {
            textSize = 15.5f
            gravity = Gravity.CENTER
            setTextColor(col(R.color.mar_texto_suave))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        tvBadge.apply {
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setTextColor(col(R.color.mar_acento))
            setPadding(dp(12), dp(5), dp(12), dp(5))
            background = cristal.obtenerPlaca(col(R.color.pastel_lila), col(R.color.mar_borde), dp(14).toFloat(), maxOf(1, dp(1)))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        cont.addView(tvTitulo, LinearLayout.LayoutParams(-1, -2))
        cont.addView(tvArtista, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })
        cont.addView(tvBadge, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(10) })

        // Error honesto si el motor reporta problema
        tvError.apply {
            textSize = 13f
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#8A241A"))
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = cristal.obtenerPlaca(Color.parseColor("#FDE8E5"), Color.parseColor("#E9BEB8"), dp(12).toFloat(), maxOf(1, dp(1)))
            visibility = View.GONE
        }
        cont.addView(tvError, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })

        // Conmutador 2 en 1 honesto: Solo Música <-> Video
        val filaModo = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(4), dp(4), dp(4), dp(4))
            background = cristal.obtenerPlaca(col(R.color.mar_superficie), col(R.color.mar_borde), dp(26).toFloat(), maxOf(1, dp(1)))
        }
        pillSoloMusica.apply {
            text = "Solo Música"
            textSize = 13f
            gravity = Gravity.CENTER
            minimumHeight = dp(48)
            setPadding(dp(18), 0, dp(18), 0)
            setTypeface(null, Typeface.BOLD)
            setOnClickListener { alCambiarModoDosEnUno(ModoVistaDosEnUno.SOLO_MUSICA) }
        }
        pillVideo.apply {
            text = "Video"
            textSize = 13f
            gravity = Gravity.CENTER
            minimumHeight = dp(48)
            setPadding(dp(18), 0, dp(18), 0)
            setTypeface(null, Typeface.BOLD)
            setOnClickListener { alCambiarModoDosEnUno(ModoVistaDosEnUno.VIDEO) }
        }
        TransicionesCasa.instalarPulsoTactil(pillSoloMusica, presupuesto)
        TransicionesCasa.instalarPulsoTactil(pillVideo, presupuesto)
        filaModo.addView(pillSoloMusica, LinearLayout.LayoutParams(0, dp(48), 1f))
        filaModo.addView(pillVideo, LinearLayout.LayoutParams(0, dp(48), 1f))
        cont.addView(filaModo, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })

        // Aviso informativo honesto (p. ej. pista local sin video), tono claro no alarmante
        tvAvisoModo.apply {
            textSize = 12f
            gravity = Gravity.CENTER
            setTextColor(col(R.color.mar_acento))
            setPadding(dp(10), dp(5), dp(10), dp(5))
            background = cristal.obtenerPlaca(col(R.color.pastel_lila), col(R.color.mar_borde), dp(12).toFloat(), maxOf(1, dp(1)))
            visibility = View.GONE
        }
        cont.addView(tvAvisoModo, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })

        // Barra de progreso real interactiva
        seek.apply {
            max = 1000
            progressTintList = android.content.res.ColorStateList.valueOf(col(R.color.mar_acento))
            thumbTintList = android.content.res.ColorStateList.valueOf(col(R.color.mar_acento))
            progressBackgroundTintList = android.content.res.ColorStateList.valueOf(col(R.color.mar_borde))
            minimumHeight = dp(48)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (fromUser) {
                        val dur = (pistaMostrada?.duracionMs ?: 0L).coerceAtLeast(duracionActualMs)
                        tvPos.text = QueueHelperPlus.formatearTiempo(dur * progress / 1000L)
                    }
                }
                override fun onStartTrackingTouch(sb: SeekBar?) { arrastrandoBarra = true }
                override fun onStopTrackingTouch(sb: SeekBar?) {
                    arrastrandoBarra = false
                    val dur = duracionActualMs.coerceAtLeast(pistaMostrada?.duracionMs ?: 0L)
                    if (dur > 0L && sb != null) alBuscarPos(dur * sb.progress / 1000L)
                }
            })
        }
        cont.addView(seek, LinearLayout.LayoutParams(-1, dp(48)).apply { topMargin = dp(8) })

        val filaTiempos = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        tvPos.apply {
            text = "0:00"
            textSize = 12.5f
            setTextColor(col(R.color.mar_texto_suave))
        }
        tvDur.apply {
            text = "0:00"
            textSize = 12.5f
            gravity = Gravity.END
            setTextColor(col(R.color.mar_texto_suave))
        }
        filaTiempos.addView(tvPos, LinearLayout.LayoutParams(0, -2, 1f))
        filaTiempos.addView(tvDur, LinearLayout.LayoutParams(0, -2, 1f))
        cont.addView(filaTiempos, LinearLayout.LayoutParams(-1, -2))

        // Controles principales (>= 48 dp todos)
        val filaControles = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        fun confIcon(iv: ImageView, res: Int, desc: String, padDp: Int, click: () -> Unit) {
            iv.setImageResource(res)
            iv.setPadding(dp(padDp), dp(padDp), dp(padDp), dp(padDp))
            iv.contentDescription = desc
            iv.setOnClickListener { click() }
            TransicionesCasa.instalarPulsoTactil(iv, presupuesto)
        }
        confIcon(btnAleatorio, R.drawable.ic_op_aleatorio, "Aleatorio", 12, alAlternarAleatorio)
        confIcon(btnAnterior, R.drawable.ic_mus_prev, "Anterior", 12, alAnterior)
        confIcon(btnPlay, R.drawable.ic_mus_play, "Reproducir o pausar", 20, alPlayPause)
        confIcon(btnSiguiente, R.drawable.ic_mus_next, "Siguiente", 12, alSiguiente)
        confIcon(btnRepetir, R.drawable.ic_op_bucle, "Repetir", 12, alCiclarRepetir)

        btnAnterior.setColorFilter(col(R.color.mar_texto))
        btnSiguiente.setColorFilter(col(R.color.mar_texto))
        btnPlay.setColorFilter(col(R.color.mar_sobre_acento))
        btnPlay.background = cristal.obtenerPlaca(col(R.color.mar_acento), Color.TRANSPARENT, dp(36).toFloat(), 0)
        btnPlay.elevation = dp(4).toFloat()

        filaControles.addView(btnAleatorio, LinearLayout.LayoutParams(dp(48), dp(48)))
        filaControles.addView(btnAnterior, LinearLayout.LayoutParams(dp(52), dp(52)).apply { marginStart = dp(8) })
        filaControles.addView(btnPlay, LinearLayout.LayoutParams(dp(68), dp(68)).apply { marginStart = dp(12); marginEnd = dp(12) })
        filaControles.addView(btnSiguiente, LinearLayout.LayoutParams(dp(52), dp(52)).apply { marginEnd = dp(8) })
        filaControles.addView(btnRepetir, LinearLayout.LayoutParams(dp(48), dp(48)))
        cont.addView(filaControles, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })

        // Acciones inferiores >= 48 dp: Letra, Cola, Ecualizador
        val filaAcc = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        fun chipAccion(texto: String, ic: Int, click: () -> Unit): LinearLayout {
            val b = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                minimumHeight = dp(48)
                setPadding(dp(12), dp(8), dp(12), dp(8))
                background = cristal.obtenerPlaca(col(R.color.mar_superficie), col(R.color.mar_borde), dp(16).toFloat(), maxOf(1, dp(1)))
                isClickable = true
                isFocusable = true
                setOnClickListener { click() }
                addView(ImageView(context).apply {
                    setImageResource(ic)
                    setColorFilter(col(R.color.mar_acento))
                }, LinearLayout.LayoutParams(dp(18), dp(18)).apply { marginEnd = dp(6) })
                addView(TextView(context).apply {
                    text = texto
                    textSize = 13f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(col(R.color.mar_texto))
                    maxLines = 1
                })
            }
            TransicionesCasa.instalarPulsoTactil(b, presupuesto)
            return b
        }
        filaAcc.addView(chipAccion("Letra", R.drawable.ic_op_cc) {
            letraAbierta = !letraAbierta
            actualizarVisibilidadLetra()
        }, LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginEnd = dp(8) })
        filaAcc.addView(chipAccion("Cola", R.drawable.ic_op_cola, alAbrirCola),
            LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginEnd = dp(8) })
        filaAcc.addView(chipAccion("Sonido", R.drawable.ic_op_ecualizador, alAbrirEcualizador),
            LinearLayout.LayoutParams(0, dp(48), 1f))
        cont.addView(filaAcc, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(14) })

        // Tarjeta de letra incrustada (separada debajo de portada y controles, sin créditos)
        cardLetra.apply {
            orientation = LinearLayout.VERTICAL
            background = cristal.obtenerPlaca(col(R.color.mar_superficie), col(R.color.mar_borde), dp(20).toFloat(), maxOf(1, dp(1)))
            setPadding(dp(18), dp(16), dp(18), dp(16))
            visibility = View.GONE
            addView(TextView(context).apply {
                text = "Letra incrustada"
                textSize = 15f
                setTypeface(null, Typeface.BOLD)
                setTextColor(col(R.color.mar_texto))
                setPadding(0, 0, 0, dp(8))
            })
        }
        tvLetraTexto.apply {
            textSize = 15f
            setTextColor(col(R.color.mar_texto))
            setLineSpacing(dp(5).toFloat(), 1f)
        }
        cardLetra.addView(tvLetraTexto)
        cont.addView(cardLetra, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(16) })

        // Etiqueta técnica honesta del motor
        tvMotor.apply {
            textSize = 11.5f
            gravity = Gravity.CENTER
            setTextColor(col(R.color.mar_texto_suave))
            setPadding(0, dp(10), 0, 0)
        }
        cont.addView(tvMotor, LinearLayout.LayoutParams(-1, -2))

        scroll.apply {
            isFillViewport = true
            clipToPadding = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(cont)
        }
        instalarArrastreCierre()
        layoutRaiz.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        addView(layoutRaiz, LayoutParams(-1, -1))
    }

    private var duracionActualMs = 0L

    private fun dp(v: Int): Int = (v * d).toInt()
    private fun col(res: Int): Int = ContextCompat.getColor(context, res)

    private fun fondoClaroBase(): GradientDrawable = GradientDrawable(
        GradientDrawable.Orientation.TOP_BOTTOM,
        intArrayOf(
            col(R.color.amanecer_cielo),
            col(R.color.amanecer_lila),
            col(R.color.amanecer_rosa),
            col(R.color.amanecer_durazno)
        )
    )

    fun aplicarInsets(topPx: Int, bottomPx: Int) {
        insetTopPx = topPx
        insetBottomPx = bottomPx
        topBar.setPadding(dp(20), dp(8) + topPx, dp(20), dp(6))
        cont.setPadding(dp(20), dp(4), dp(20), dp(18) + bottomPx)
    }

    fun rectPortada(): RectSimple? = GeometriaVuelo.rectDeVistaEn(cajaPortada, this)

    fun radioPortadaPx(): Float = dp(26).toFloat()

    /** Oculta brevemente la portada real mientras vuela su copia desde la fila o miniplayer. */
    fun prepararParaVuelo(ocultarPortada: Boolean) {
        enVueloPortada = ocultarPortada
        cajaPortada.alpha = if (ocultarPortada) 0f else 1f
        if (ocultarPortada) {
            fondoCapa.background = fondoClaroBase()
            claveFondoAplicado = null
        }
    }

    fun finalizarVueloPortada() {
        enVueloPortada = false
        cajaPortada.alpha = 1f
        prepararFondoDiferido()
    }

    fun mostrarAvisoModo(texto: String?) {
        tvAvisoModo.text = texto.orEmpty()
        tvAvisoModo.visibility = if (texto.isNullOrBlank()) View.GONE else View.VISIBLE
    }

    /** Devuelve true si cerró primero la capa de letra (orden predecible de BACK). */
    fun manejarBackInterno(): Boolean {
        if (letraAbierta) {
            letraAbierta = false
            actualizarVisibilidadLetra()
            return true
        }
        return false
    }

    fun actualizar(estado: EstadoReproduccionPlus) {
        val pista = estado.pistaActual
        val cambioPista = pista?.id != pistaMostrada?.id
        pistaMostrada = pista
        duracionActualMs = estado.duracionMs

        tvTitulo.text = pista?.tituloVisible() ?: "Sin pista activa"
        tvArtista.text = listOfNotNull(
            pista?.artistaVisible()?.takeIf { it.isNotBlank() },
            pista?.album?.takeIf { it.isNotBlank() }
        ).joinToString(" · ")

        val cal = pista?.calidadPrincipal()
        val spec = listOfNotNull(
            cal?.codec,
            cal?.bitsPorMuestra?.let { "$it bits" },
            cal?.frecuenciaHz?.let { AnalizadorFlacLab.formatearFrecuencia(it) }
        ).joinToString(" · ")
        tvBadge.text = if (spec.isNotBlank()) spec else "Audio local"
        tvBadge.visibility = if (pista != null) View.VISIBLE else View.GONE

        tvError.text = estado.avisoError.orEmpty()
        tvError.visibility = if (estado.avisoError.isNullOrBlank()) View.GONE else View.VISIBLE

        btnPlay.setImageResource(if (estado.sonando) R.drawable.ic_mus_pause else R.drawable.ic_mus_play)
        btnAleatorio.setColorFilter(col(if (estado.aleatorio) R.color.mar_acento else R.color.mar_texto_suave))
        val colorRep = when (estado.repetir) {
            ModoRepetirPlus.NINGUNO -> col(R.color.mar_texto_suave)
            ModoRepetirPlus.TODO, ModoRepetirPlus.UNA -> col(R.color.mar_acento)
        }
        btnRepetir.setColorFilter(colorRep)
        btnRepetir.alpha = if (estado.repetir == ModoRepetirPlus.UNA) 1f else if (estado.repetir == ModoRepetirPlus.TODO) 0.9f else 0.7f
        btnRepetir.contentDescription = when (estado.repetir) {
            ModoRepetirPlus.NINGUNO -> "Repetir desactivado"
            ModoRepetirPlus.TODO -> "Repetir toda la cola"
            ModoRepetirPlus.UNA -> "Repetir esta canción"
        }

        val esVideo = estado.modoDosEnUno == ModoVistaDosEnUno.VIDEO
        pintarPillModo(pillSoloMusica, activo = !esVideo)
        pintarPillModo(pillVideo, activo = esVideo)

        if (!arrastrandoBarra) {
            tvPos.text = QueueHelperPlus.formatearTiempo(estado.posicionMs)
            tvDur.text = QueueHelperPlus.formatearTiempo(estado.duracionMs)
            seek.progress = (QueueHelperPlus.fraccionProgreso(estado.posicionMs, estado.duracionMs) * 1000f).toInt()
        }

        tvMotor.text = estado.formatoEntradaTexto ?: "Salida sin confirmar"

        if (cambioPista) {
            tvAvisoModo.visibility = View.GONE
            cargarPortada(pista, prepararFondo = !enVueloPortada)
            actualizarTextoLetra(pista)
        }
    }

    /** Precarga el fondo solo cuando concluye el vuelo de portada para cero tirón en apertura. */
    fun prepararFondoDiferido() {
        val pista = pistaMostrada ?: return
        val drawable = ivPortada.drawable as? BitmapDrawable ?: return
        val bmp = drawable.bitmap ?: return
        if (!bmp.isRecycled && claveFondoAplicado != pista.id) {
            construirFondoDesdeBitmap(pista.id, bmp)
        }
    }

    private fun pintarPillModo(tv: TextView, activo: Boolean) {
        if (activo) {
            tv.background = cristal.obtenerPlaca(col(R.color.pastel_lila), col(R.color.mar_acento), dp(22).toFloat(), maxOf(1, dp(1)))
            tv.setTextColor(col(R.color.mar_acento))
        } else {
            tv.background = null
            tv.setTextColor(col(R.color.mar_texto_suave))
        }
    }

    private fun cargarPortada(pista: PistaAudioFuente?, prepararFondo: Boolean) {
        cargador.cancelar(ivPortada)
        val uri = pista?.caratulaUri
        if (uri.isNullOrBlank()) {
            ivPortada.setImageBitmap(null)
            ivSinPortada.visibility = View.VISIBLE
            fondoCapa.background = fondoClaroBase()
            claveFondoAplicado = null
            return
        }
        ivSinPortada.visibility = View.VISIBLE
        cargador.cargar(ivPortada, uri, RolImagen.PORTADA, opaca = true) { bmp ->
            if (bmp == null || pistaMostrada?.id != pista.id) return@cargar
            ivSinPortada.visibility = View.GONE
            if (prepararFondo && !enVueloPortada && alpha >= 0.99f) {
                construirFondoDesdeBitmap(pista.id, bmp)
            }
        }
    }

    private fun construirFondoDesdeBitmap(id: String, bmp: Bitmap) {
        claveFondoAplicado = id
        hiloFondo.execute {
            val blur = try { cristal.fondoMusicaPrecocinado(id, bmp) } catch (_: Throwable) { null } ?: return@execute
            val base = col(R.color.mar_fondo)
            val n = 12
            val px = try {
                IntArray(n * n) { i ->
                    bmp.getPixel((2 * (i % n) + 1) * bmp.width / (2 * n), (2 * (i / n) + 1) * bmp.height / (2 * n))
                }
            } catch (_: Throwable) { intArrayOf() }
            val dom = ColorAmbienteCasa.dominanteConGuardaNeutra(px)
            val tinte = if (dom != null) ColorUtils.blendARGB(base, dom, 0.20f) else base
            val velo = ColorUtils.setAlphaComponent(tinte, 204) // ~80 % velo claro para contraste WCAG
            post {
                if (pistaMostrada?.id == id) {
                    val bd = BitmapDrawable(resources, blur).apply { isFilterBitmap = true }
                    fondoCapa.background = LayerDrawable(arrayOf(bd, ColorDrawable(velo)))
                }
            }
        }
    }

    private fun actualizarTextoLetra(pista: PistaAudioFuente?) {
        val cruda = pista?.letraIncrustada?.trim()?.takeIf { it.isNotBlank() && !it.equals("null", ignoreCase = true) }
        if (cruda == null) {
            tvLetraTexto.text = "Este archivo no trae letra incrustada."
            return
        }
        val limpia = try {
            Letras.quitarCreditos(cruda, listOfNotNull(pista.titulo), pista.artista.orEmpty())
        } catch (_: Throwable) { cruda }
        val textoPlano = limpia.lines()
            .map { it.replace(Regex("""\[\d{1,3}:\d{2}(?:[.:]\d{1,3})?]"""), "").replace(Regex("""<\d{1,3}:\d{2}(?:[.:]\d{1,3})?>"""), "").trim() }
            .filter { it.isNotBlank() }
            .joinToString("\n")
        tvLetraTexto.text = textoPlano.ifBlank { "No hay líneas cantadas válidas en este archivo." }
    }

    private fun actualizarVisibilidadLetra() {
        cardLetra.visibility = if (letraAbierta) View.VISIBLE else View.GONE
        if (letraAbierta) {
            scroll.post { scroll.smoothScrollTo(0, cardLetra.top) }
        }
    }

    @android.annotation.SuppressLint("ClickableViewAccessibility")
    private fun instalarArrastreCierre() {
        val slop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
        var y0 = 0f
        var arrastrando = false
        scroll.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    y0 = ev.rawY
                    arrastrando = false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dy = ev.rawY - y0
                    if (!arrastrando && scroll.scrollY == 0 && dy > slop * 1.6f) {
                        arrastrando = true
                    }
                    if (arrastrando && dy > 0f) {
                        translationY = dy * 0.72f
                        alpha = (1f - (dy / (height.coerceAtLeast(1) * 1.1f))).coerceIn(0.65f, 1f)
                        return@setOnTouchListener true
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (arrastrando) {
                        val dy = ev.rawY - y0
                        arrastrando = false
                        if (dy > dp(120) && ev.actionMasked == MotionEvent.ACTION_UP) {
                            alCerrar()
                        } else if (presupuesto().animacionesCompositor) {
                            animate().translationY(0f).alpha(1f).setDuration(180L).start()
                        } else {
                            translationY = 0f
                            alpha = 1f
                        }
                        return@setOnTouchListener true
                    }
                }
            }
            false
        }
    }
}
