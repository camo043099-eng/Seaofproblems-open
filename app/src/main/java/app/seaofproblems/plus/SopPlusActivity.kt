package app.seaofproblems.plus

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.media3.common.util.UnstableApi
import app.seaofproblems.BuildConfig
import app.seaofproblems.DialogoCasa
import app.seaofproblems.Ecualizador
import app.seaofproblems.MainActivity
import app.seaofproblems.R
import app.seaofproblems.ReproductorService
import app.seaofproblems.plus.arquitectura.ArchivoSwrPortada
import app.seaofproblems.plus.arquitectura.CargadorImagenesCasa
import app.seaofproblems.plus.arquitectura.ColorAmbienteCasa
import app.seaofproblems.plus.arquitectura.CristalCasa
import app.seaofproblems.plus.arquitectura.DestinoDock
import app.seaofproblems.plus.arquitectura.DockFlotanteView
import app.seaofproblems.plus.arquitectura.EnlaceServicioPerezoso
import app.seaofproblems.plus.arquitectura.EscaleraImagenes
import app.seaofproblems.plus.arquitectura.EstadoReproduccionPlus
import app.seaofproblems.plus.arquitectura.EstadoSwr
import app.seaofproblems.plus.arquitectura.GeometriaVuelo
import app.seaofproblems.plus.arquitectura.ModoDosEnUnoControl
import app.seaofproblems.plus.arquitectura.ModoVistaDosEnUno
import app.seaofproblems.plus.arquitectura.MonitorRendimiento
import app.seaofproblems.plus.arquitectura.NivelRendimiento
import app.seaofproblems.plus.arquitectura.PoliticaRendimiento
import app.seaofproblems.plus.arquitectura.PreferenciaManualModo
import app.seaofproblems.plus.arquitectura.PreferenciasManualesLru
import app.seaofproblems.plus.arquitectura.PresupuestoVisual
import app.seaofproblems.plus.arquitectura.PulsarBarrasVista
import app.seaofproblems.plus.arquitectura.QueueHelperPlus
import app.seaofproblems.plus.arquitectura.RectSimple
import app.seaofproblems.plus.arquitectura.ReproductorPlusController
import app.seaofproblems.plus.arquitectura.ReproductorSoloMusicaView
import app.seaofproblems.plus.arquitectura.RolImagen
import app.seaofproblems.plus.arquitectura.TipoTransicion
import app.seaofproblems.plus.arquitectura.TransicionesCasa
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Pantallas de la biblioteca personal **SOP Open** (interfaz fresca clara aprobada, sin negro AMOLED,
 * sin blur pesado, solo iconos vectoriales y DialogoCasa).
 *
 * Pantallas incluidas:
 *  1) Entrada SOP Open (aislamiento, puerta de fuente de audio, resumen y acciones).
 *  2) Biblioteca FLAC local (búsqueda, filtros honestos, reciclado de vistas con ViewHolder, caché de portadas).
 *  3) Detalle y selector de calidad (portada protagonista con tinte ambiente precalculado, veredicto anti-FLAC falso,
 *     análisis de espectro FFT bajo demanda, selector honesto, letra incrustada, reproducir en Música / ecualizador).
 */
@UnstableApi
class SopPlusActivity : AppCompatActivity() {
    companion object {
        const val EXTRA_DETALLE_ID = "sop_plus_detalle_id"
        const val ACTION_SOP_PLUS_REPRODUCIR = "app.seaofproblems.plus.REPRODUCIR"
        const val ACTION_SOP_PLUS_ECUALIZADOR = "app.seaofproblems.plus.ECUALIZADOR"
        private const val PANTALLA_ENTRADA = "entrada"
        private const val PANTALLA_BIBLIOTECA = "biblioteca"
        private const val PANTALLA_DETALLE = "detalle"
        private const val PANTALLA_SISTEMA = "sistema"
        private const val PREFS_LAB_ARQ = "sop_plus_lab_arq"
    }

    private val hiloFondo = Executors.newSingleThreadExecutor { r -> Thread(r, "sop-plus-io").apply { isDaemon = true } }
    private val ui = Handler(Looper.getMainLooper())

    private lateinit var monitorRendimiento: MonitorRendimiento
    private lateinit var cargadorImagenes: CargadorImagenesCasa
    private val cristalCasa = CristalCasa()
    private lateinit var swrPortada: ArchivoSwrPortada
    private val enlacePerezoso = EnlaceServicioPerezoso()
    private val prefsModoManual = PreferenciasManualesLru(500)
    private lateinit var dockFlotante: DockFlotanteView
    private lateinit var contenedorContenido: FrameLayout
    private lateinit var reproductorPlus: ReproductorPlusController
    private lateinit var capaReproductor: FrameLayout
    private lateinit var reproductorView: ReproductorSoloMusicaView
    private lateinit var capaCola: FrameLayout
    private lateinit var hojaCola: LinearLayout
    private lateinit var tvColaSubtitulo: TextView
    private lateinit var listaColaView: ListView
    private var adaptadorCola: AdaptadorColaLab? = null
    private lateinit var capaVuelo: FrameLayout

    private lateinit var raiz: FrameLayout
    private var pantallaActual = PANTALLA_ENTRADA
    private var ultimoTabPintado: String? = null
    private var filtroActual = 0 // 0=Todos, 1=Formato FLAC, 2=Hi-Res, 3=Avisos
    private var consultaActual = ""
    private var pistaDetalleId: String? = null
    private var pistaActivaDockId: String? = null
    private var modoDosEnUnoActual: ModoVistaDosEnUno = ModoVistaDosEnUno.SOLO_MUSICA
    private var ultimoAvisoModoSistema: String? = null
    private var forzarAhorroLab: Boolean = false
    private var pistasCache: List<PistaAudioFuente> = emptyList()
    private var ocupado = false
    private var estadoBanner: String? = null
    private var bannerDesdeSwr = false
    private var analizandoEspectro = false
    private var mostrarEvidencia = false
    private var calidadElegidaPorPista = HashMap<String, String>()
    private var vistaScrollActiva: View? = null
    private var basePaddingBottomPx: Int = 0
    private var ultimoInsetBottomPx: Int = 0
    private var reproductorAbierto = false
    private var colaAbierta = false
    private var ultimoEstadoRepro = EstadoReproduccionPlus()
    private var listaBibliotecaActual: ListView? = null
    private var adaptadorBibliotecaActual: AdaptadorBibliotecaLab? = null
    private var ultimaMiniPistaId: String? = null
    private var ultimaMiniVisible: Boolean = false
    private var ultimaMiniSonando: Boolean = false
    private var ultimoMiniModo: String = ""

    // Selectores SAF propios (sin permisos extra ni servicios externos)
    private val selectorCarpeta = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri == null) return@registerForActivityResult
        ejecutarEnFondo("Escaneando carpeta…") {
            val err = ProveedorFlacLocalLab.agregarCarpeta(this, uri)
            if (err != null) return@ejecutarEnFondo err
            val res = ProveedorFlacLocalLab.escanear(this)
            pistasCache = ProveedorFlacLocalLab.listar(this)
            "Carpeta agregada · ${res.total} archivos (${res.flacReales} Formato FLAC, ${res.avisos} avisos)"
        }
    }

    private val selectorArchivos = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNullOrEmpty()) return@registerForActivityResult
        ejecutarEnFondo("Analizando archivos…") {
            var ok = 0
            var falsos = 0
            var ultimoId: String? = null
            for (u in uris) {
                val p = ProveedorFlacLocalLab.analizarYGuardarUri(this, u)
                if (p != null) {
                    ok++
                    ultimoId = p.id
                    if (!p.veredicto.esFlacReal || p.veredicto.estado == EstadoAutenticidad.POSIBLE_TRANSCODIFICADO || p.veredicto.estado == EstadoAutenticidad.ARCHIVO_DANADO) {
                        falsos++
                    }
                }
            }
            pistasCache = ProveedorFlacLocalLab.listar(this)
            if (uris.size == 1 && ultimoId != null) {
                ui.post {
                    if (!isFinishing && !isDestroyed) {
                        pistaDetalleId = ultimoId
                        pantallaActual = PANTALLA_DETALLE
                        mostrarEvidencia = false
                        pintar()
                    }
                }
            }
            if (ok == 0) "No se pudo leer ningún archivo."
            else if (falsos > 0) "Analizados $ok · $falsos con aviso o no-FLAC."
            else "Analizados $ok archivos reales."
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        RegistroFuentesAudio.asegurarBase()
        enableEdgeToEdge()
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = true
            isAppearanceLightNavigationBars = true
        }

        forzarAhorroLab = getSharedPreferences(PREFS_LAB_ARQ, MODE_PRIVATE).getBoolean("forzar_ahorro", false)
        monitorRendimiento = MonitorRendimiento(this)
        cargadorImagenes = CargadorImagenesCasa(this, monitorRendimiento)
        swrPortada = ArchivoSwrPortada(this, appVersionCode = BuildConfig.VERSION_CODE)
        reproductorPlus = ReproductorPlusController(this, enlacePerezoso) { estado ->
            actualizarUiReproduccion(estado)
        }

        raiz = FrameLayout(this).apply {
            background = fondoFresco()
        }
        contenedorContenido = FrameLayout(this)
        raiz.addView(contenedorContenido, FrameLayout.LayoutParams(-1, -1))

        val destinosDock = listOf(
            DestinoDock(PANTALLA_ENTRADA, "Inicio", R.drawable.ic_nav_inicio),
            DestinoDock(PANTALLA_BIBLIOTECA, "FLAC", R.drawable.ic_op_biblioteca),
            DestinoDock(PANTALLA_SISTEMA, "Sistema", R.drawable.ic_op_rendimiento)
        )
        dockFlotante = DockFlotanteView(
            context = this,
            destinos = destinosDock,
            cristal = cristalCasa,
            alSeleccionar = { destId ->
                pantallaActual = destId
                dockFlotante.expandir()
                pintar(TipoTransicion.PESTANA)
            },
            alAbrirMini = {
                val p = pistaParaDock()
                if (p != null) {
                    val origenRect = dockFlotante.obtenerRectPortadaMini(raiz)
                    val bmp = (dockFlotante.vistaPortadaMini().drawable as? BitmapDrawable)?.bitmap
                    abrirEnReproductorPrincipal(p, pistasFiltradas())
                }
            },
            alPlayPauseMini = {
                if (reproductorPlus.tieneColaEnMotor()) {
                    reproductorPlus.playPause()
                } else {
                    val p = pistaParaDock()
                    if (p != null) {
                        val cola = pistasFiltradas().ifEmpty { listOf(p) }
                        abrirEnReproductorPrincipal(p, cola)
                    }
                }
            },
            alSiguienteMini = {
                if (reproductorPlus.tieneColaEnMotor()) reproductorPlus.siguiente()
                else saltarPistaDock(+1)
            },
            alAnteriorMini = {
                if (reproductorPlus.tieneColaEnMotor()) reproductorPlus.anterior()
                else saltarPistaDock(-1)
            }
        )
        raiz.addView(dockFlotante, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        dockFlotante.alCambiarReserva { reservaPx ->
            aplicarReservaInferior(reservaPx)
        }

        construirCapaReproductor()
        raiz.addView(capaReproductor, FrameLayout.LayoutParams(-1, -1))

        construirCapaCola()
        raiz.addView(capaCola, FrameLayout.LayoutParams(-1, -1))

        capaVuelo = FrameLayout(this).apply {
            visibility = View.GONE
            isClickable = false
            isFocusable = false
        }
        raiz.addView(capaVuelo, FrameLayout.LayoutParams(-1, -1))

        ViewCompat.setOnApplyWindowInsetsListener(raiz) { v, ins ->
            val b = ins.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(b.left, 0, b.right, 0)
            contenedorContenido.setPadding(0, b.top, 0, 0)
            ultimoInsetBottomPx = b.bottom
            dockFlotante.aplicarInsets(b.bottom)
            reproductorView.aplicarInsets(b.top, b.bottom)
            hojaCola.setPadding(dp(16), dp(14), dp(16), dp(14) + maxOf(b.bottom, dp(12)))
            ins
        }
        setContentView(raiz)

        monitorRendimiento.iniciar {
            val pres = presupuestoLab()
            cargadorImagenes.aplicarPresupuesto(pres)
            dockFlotante.aplicarPresupuesto(pres)
            actualizarIndicadoresListaVisible()
            if (pantallaActual == PANTALLA_SISTEMA) pintar()
        }
        val presInicial = presupuestoLab()
        cargadorImagenes.aplicarPresupuesto(presInicial)
        dockFlotante.aplicarPresupuesto(presInicial)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    colaAbierta -> cerrarHojaCola()
                    reproductorAbierto -> {
                        if (!reproductorView.manejarBackInterno()) cerrarReproductorSoloMusica()
                    }
                    pantallaActual == PANTALLA_DETALLE -> {
                        pantallaActual = PANTALLA_BIBLIOTECA
                        dockFlotante.expandir()
                        pintar(TipoTransicion.VOLVER)
                    }
                    pantallaActual == PANTALLA_BIBLIOTECA || pantallaActual == PANTALLA_SISTEMA -> {
                        pantallaActual = PANTALLA_ENTRADA
                        dockFlotante.expandir()
                        pintar(TipoTransicion.VOLVER)
                    }
                    else -> finish()
                }
            }
        })

        pistaDetalleId = intent?.getStringExtra(EXTRA_DETALLE_ID)
        if (!pistaDetalleId.isNullOrBlank()) pantallaActual = PANTALLA_DETALLE

        // Pintado inmediato SWR (sin bloqueo ni pantalla vacía) antes del refresco de disco
        val swr = swrPortada.leer("lab")
        if (swr.estado == EstadoSwr.FRESCO || swr.estado == EstadoSwr.OBSOLETO_UTIL) {
            estadoBanner = swr.datos?.let { raw ->
                try {
                    val obj = JSONObject(raw)
                    val total = obj.optInt("total", -1)
                    val flac = obj.optInt("flacReales", -1)
                    if (total >= 0 && flac >= 0) "$total archivos en la biblioteca ($flac Formato FLAC)"
                    else obj.optString("resumen").takeIf { it.isNotBlank() }?.replace("en laboratorio", "en la biblioteca")
                } catch (_: Throwable) { null }
            }
            bannerDesdeSwr = !estadoBanner.isNullOrBlank()
        }

        pintar()
        cargarListaInicial()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val id = intent.getStringExtra(EXTRA_DETALLE_ID)
        if (!id.isNullOrBlank()) {
            pistaDetalleId = id
            pantallaActual = PANTALLA_DETALLE
            mostrarEvidencia = false
            cargarListaInicial()
        }
    }

    override fun onStart() {
        super.onStart()
        if (::reproductorPlus.isInitialized) reproductorPlus.alEntrarPrimerPlano()
    }

    override fun onStop() {
        if (::reproductorPlus.isInitialized) reproductorPlus.alSalirPrimerPlano()
        super.onStop()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (::cargadorImagenes.isInitialized) cargadorImagenes.recortarMemoria(level)
        if (level >= PoliticaRendimiento.TRIM_BACKGROUND) cristalCasa.limpiar()
    }

    override fun onDestroy() {
        ui.removeCallbacksAndMessages(null)
        hiloFondo.shutdownNow()
        if (::reproductorPlus.isInitialized) reproductorPlus.liberar()
        if (::monitorRendimiento.isInitialized) monitorRendimiento.detener()
        if (::cargadorImagenes.isInitialized) cargadorImagenes.liberar()
        cristalCasa.limpiar()
        super.onDestroy()
    }

    private fun presupuestoLab(): PresupuestoVisual {
        val base = monitorRendimiento.presupuestoActual
        if (!forzarAhorroLab) return base
        return PoliticaRendimiento.presupuestoPara(NivelRendimiento.AHORRO, Runtime.getRuntime().maxMemory())
    }

    private fun aplicarReservaInferior(reservaPx: Int) {
        val v = vistaScrollActiva ?: return
        val extra = basePaddingBottomPx + reservaPx
        v.setPadding(v.paddingLeft, v.paddingTop, v.paddingRight, extra)
    }

    private fun pistaParaDock(): PistaAudioFuente? {
        ultimoEstadoRepro.pistaActual?.let { return it }
        if (pistasCache.isEmpty()) return null
        return pistasCache.firstOrNull { it.id == pistaActivaDockId }
            ?: pistasCache.firstOrNull { it.id == pistaDetalleId }
            ?: pistasCache.firstOrNull()
    }

    private fun saltarPistaDock(delta: Int) {
        if (pistasCache.isEmpty()) return
        val actual = pistaParaDock() ?: return
        val idx = pistasCache.indexOfFirst { it.id == actual.id }.coerceAtLeast(0)
        val sig = pistasCache[(idx + delta + pistasCache.size) % pistasCache.size]
        pistaActivaDockId = sig.id
        reproductorPlus.prepararVistaSinReproducir(sig, pistasCache)
        if (pantallaActual == PANTALLA_DETALLE && !reproductorAbierto) {
            pistaDetalleId = sig.id
            mostrarEvidencia = false
            pintar()
        } else {
            actualizarMiniDock()
        }
    }

    private fun actualizarMiniDock() {
        if (!::dockFlotante.isInitialized) return
        val p = pistaParaDock()
        val sonando = ultimoEstadoRepro.sonando
        val modoTxt = if (modoDosEnUnoActual == ModoVistaDosEnUno.VIDEO) "Video" else "Solo Música"
        val visible = p != null && reproductorPlus.tieneColaEnMotor() && ultimoEstadoRepro.pistaActual?.id == p.id && pantallaActual != PANTALLA_DETALLE && !reproductorAbierto
        val progreso = QueueHelperPlus.fraccionProgreso(ultimoEstadoRepro.posicionMs, ultimoEstadoRepro.duracionMs)
        val cambioEstructural = p?.id != ultimaMiniPistaId ||
            visible != ultimaMiniVisible ||
            sonando != ultimaMiniSonando ||
            modoTxt != ultimoMiniModo
        if (!cambioEstructural) {
            dockFlotante.fijarProgresoMini(progreso)
            return
        }
        val cambioPortada = p?.id != ultimaMiniPistaId
        ultimaMiniPistaId = p?.id
        ultimaMiniVisible = visible
        ultimaMiniSonando = sonando
        ultimoMiniModo = modoTxt
        dockFlotante.actualizarMini(
            visible = visible,
            titulo = p?.tituloVisible().orEmpty(),
            subtitulo = p?.artistaVisible().orEmpty(),
            sonando = sonando,
            modoEtiqueta = modoTxt,
            progreso = progreso
        )
        if (cambioPortada) {
            if (p != null && !p.caratulaUri.isNullOrBlank()) {
                cargadorImagenes.cargar(dockFlotante.vistaPortadaMini(), p.caratulaUri, RolImagen.MINI, opaca = true)
            } else {
                cargadorImagenes.cancelar(dockFlotante.vistaPortadaMini())
                dockFlotante.vistaPortadaMini().setImageBitmap(null)
            }
        }
    }

    private fun actualizarUiReproduccion(estado: EstadoReproduccionPlus) {
        val cambioPista = estado.pistaActual?.id != ultimoEstadoRepro.pistaActual?.id
        val cambioSonando = estado.sonando != ultimoEstadoRepro.sonando
        ultimoEstadoRepro = estado
        estado.pistaActual?.let { pistaActivaDockId = it.id }
        modoDosEnUnoActual = estado.modoDosEnUno
        actualizarMiniDock()
        if (reproductorAbierto) {
            reproductorView.actualizar(estado)
        }
        if (colaAbierta && (cambioPista || cambioSonando || estado.cola.size != adaptadorCola?.count)) {
            adaptadorCola?.actualizar(estado.cola, estado.indiceActual, estado.sonando)
            tvColaSubtitulo.text = "${estado.cola.size} pistas · Fish"
        }
        if (cambioPista || cambioSonando) {
            actualizarIndicadoresListaVisible()
        }
    }

    private fun construirCapaReproductor() {
        reproductorView = ReproductorSoloMusicaView(
            context = this,
            cristal = cristalCasa,
            cargador = cargadorImagenes,
            hiloFondo = hiloFondo,
            presupuesto = { presupuestoLab() },
            alCerrar = { cerrarReproductorSoloMusica() },
            alPlayPause = { reproductorPlus.playPause() },
            alSiguiente = { reproductorPlus.siguiente() },
            alAnterior = { reproductorPlus.anterior() },
            alBuscarPos = { posMs -> reproductorPlus.irAPosicion(posMs) },
            alAlternarAleatorio = { reproductorPlus.alternarAleatorio() },
            alCiclarRepetir = { reproductorPlus.ciclarRepetir() },
            alCambiarModoDosEnUno = { objetivo ->
                val aviso = reproductorPlus.aplicarModoDosEnUno(objetivo)
                ultimoEstadoRepro.pistaActual?.id?.let { id ->
                    prefsModoManual.fijar(
                        id,
                        if (objetivo == ModoVistaDosEnUno.VIDEO) PreferenciaManualModo.FORZAR_VIDEO
                        else PreferenciaManualModo.FORZAR_MUSICA
                    )
                }
                reproductorView.mostrarAvisoModo(aviso)
            },
            alAbrirCola = { abrirHojaCola() },
            alAbrirEcualizador = { abrirEcualizadorSop() },
            alAbrirDetalle = { pista ->
                cerrarReproductorSoloMusica(inmediato = true)
                pistaDetalleId = pista.id
                pantallaActual = PANTALLA_DETALLE
                mostrarEvidencia = false
                pintar(TipoTransicion.ENTRAR_DETALLE)
            }
        )
        capaReproductor = FrameLayout(this).apply {
            visibility = View.GONE
            isClickable = true
            isFocusable = true
            addView(reproductorView, FrameLayout.LayoutParams(-1, -1))
        }
    }

    private fun abrirReproductorSoloMusica(
        pista: PistaAudioFuente,
        origenRect: RectSimple?,
        bitmapOrigen: Bitmap?
    ) {
        if (ultimoEstadoRepro.pistaActual == null) {
            reproductorPlus.prepararVistaSinReproducir(pista, pistasFiltradas().ifEmpty { listOf(pista) })
        }
        reproductorAbierto = true
        dockFlotante.visibility = View.INVISIBLE
        val estadoVista = if (ultimoEstadoRepro.pistaActual?.id == pista.id) ultimoEstadoRepro else {
            ultimoEstadoRepro.copy(pistaActual = pista, duracionMs = pista.duracionMs ?: 0L)
        }
        reproductorView.actualizar(estadoVista)
        reproductorView.translationY = 0f
        reproductorView.alpha = 1f
        capaReproductor.animate().cancel()
        capaReproductor.visibility = View.VISIBLE
        val pres = presupuestoLab()
        val puedeVolar = pres.animacionesCompositor && origenRect != null && bitmapOrigen != null && !bitmapOrigen.isRecycled
        if (puedeVolar) {
            reproductorView.prepararParaVuelo(true)
            capaReproductor.alpha = 0f
            capaReproductor.translationY = 0f
            capaReproductor.animate().alpha(1f).setDuration(190L).withEndAction {
                if (reproductorAbierto) contenedorContenido.visibility = View.INVISIBLE
            }.start()
            capaReproductor.post {
                if (!reproductorAbierto || isFinishing || isDestroyed) return@post
                val destRect = reproductorView.rectPortada()
                if (destRect == null) {
                    reproductorView.finalizarVueloPortada()
                    return@post
                }
                TransicionesCasa.ejecutarVueloPortada(
                    overlay = capaVuelo,
                    origen = origenRect,
                    destino = destRect,
                    bitmap = bitmapOrigen,
                    radioDestinoPx = reproductorView.radioPortadaPx(),
                    presupuesto = pres
                ) {
                    if (!isFinishing && !isDestroyed) reproductorView.finalizarVueloPortada()
                }
            }
        } else if (pres.animacionesCompositor) {
            reproductorView.prepararParaVuelo(false)
            capaReproductor.alpha = 0f
            capaReproductor.translationY = dp(36).toFloat()
            capaReproductor.animate().alpha(1f).translationY(0f).setDuration(220L).withEndAction {
                if (reproductorAbierto) contenedorContenido.visibility = View.INVISIBLE
            }.start()
        } else {
            reproductorView.prepararParaVuelo(false)
            capaReproductor.alpha = 1f
            capaReproductor.translationY = 0f
            contenedorContenido.visibility = View.INVISIBLE
        }
    }

    private fun cerrarReproductorSoloMusica(inmediato: Boolean = false) {
        if (!reproductorAbierto) return
        reproductorAbierto = false
        contenedorContenido.visibility = View.VISIBLE
        capaVuelo.removeAllViews()
        capaVuelo.visibility = View.GONE
        reproductorView.finalizarVueloPortada()
        val finalizar = {
            capaReproductor.visibility = View.GONE
            capaReproductor.alpha = 1f
            capaReproductor.translationY = 0f
            reproductorView.translationY = 0f
            reproductorView.alpha = 1f
            dockFlotante.visibility = View.VISIBLE
            actualizarMiniDock()
            aplicarReservaInferior(dockFlotante.alturaReservaPx())
        }
        if (inmediato || !presupuestoLab().animacionesCompositor) {
            capaReproductor.animate().cancel()
            finalizar()
        } else {
            capaReproductor.animate().cancel()
            capaReproductor.animate()
                .alpha(0f)
                .translationY(dp(44).toFloat())
                .setDuration(190L)
                .withEndAction { if (!reproductorAbierto) finalizar() }
                .start()
        }
    }

    private fun construirCapaCola() {
        capaCola = FrameLayout(this).apply {
            visibility = View.GONE
            setBackgroundColor(Color.parseColor("#66202A3A"))
            isClickable = true
            setOnClickListener { cerrarHojaCola() }
        }
        hojaCola = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = cristalCasa.obtenerPlaca(col(R.color.mar_superficie), col(R.color.mar_borde), dp(24).toFloat(), maxOf(1, dp(1)))
            setPadding(dp(16), dp(14), dp(16), dp(20))
            isClickable = true
            isFocusable = true
        }
        val cab = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(10))
        }
        tvColaSubtitulo = TextView(this).apply {
            textSize = 12.5f
            setTextColor(col(R.color.mar_texto_suave))
        }
        cab.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(context).apply {
                text = "Cola de reproducción"
                textSize = 17f
                setTypeface(null, Typeface.BOLD)
                setTextColor(col(R.color.mar_texto))
            })
            addView(tvColaSubtitulo)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        val btnCerrarCola = ImageView(this).apply {
            setImageResource(R.drawable.ic_op_x)
            setColorFilter(col(R.color.mar_texto))
            setPadding(dp(12), dp(12), dp(12), dp(12))
            contentDescription = "Cerrar cola"
            background = pildora(col(R.color.pastel_lila), col(R.color.mar_borde), radioDp = 24)
            setOnClickListener { cerrarHojaCola() }
        }
        TransicionesCasa.instalarPulsoTactil(btnCerrarCola) { presupuestoLab() }
        cab.addView(btnCerrarCola, LinearLayout.LayoutParams(dp(48), dp(48)))
        hojaCola.addView(cab)

        adaptadorCola = AdaptadorColaLab(emptyList(), -1, false)
        listaColaView = ListView(this).apply {
            divider = null
            dividerHeight = 0
            adapter = adaptadorCola
        }
        hojaCola.addView(listaColaView, LinearLayout.LayoutParams(-1, (resources.displayMetrics.heightPixels * 0.56f).toInt()))
        capaCola.addView(hojaCola, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
    }

    private fun abrirHojaCola(colaExplicita: List<PistaAudioFuente>? = null) {
        val lista = ultimoEstadoRepro.cola.ifEmpty {
            colaExplicita?.ifEmpty { null } ?: pistasFiltradas().ifEmpty { pistasCache }
        }
        val idx = ultimoEstadoRepro.indiceActual.takeIf { it in lista.indices }
            ?: lista.indexOfFirst { it.id == pistaParaDock()?.id }.coerceAtLeast(0)
        adaptadorCola?.actualizar(lista, idx, ultimoEstadoRepro.sonando)
        tvColaSubtitulo.text = "${lista.size} pistas · Solo Música"
        colaAbierta = true
        hojaCola.setPadding(dp(16), dp(14), dp(16), dp(14) + maxOf(ultimoInsetBottomPx, dp(12)))
        capaCola.visibility = View.VISIBLE
        if (presupuestoLab().animacionesCompositor) {
            hojaCola.translationY = dp(60).toFloat()
            hojaCola.alpha = 0f
            hojaCola.animate().translationY(0f).alpha(1f).setDuration(200L).start()
        } else {
            hojaCola.translationY = 0f
            hojaCola.alpha = 1f
        }
        listaColaView.post { listaColaView.setSelection((idx - 1).coerceAtLeast(0)) }
    }

    private fun cerrarHojaCola() {
        if (!colaAbierta) return
        colaAbierta = false
        if (!presupuestoLab().animacionesCompositor) {
            capaCola.visibility = View.GONE
            return
        }
        hojaCola.animate().translationY(dp(48).toFloat()).alpha(0f).setDuration(160L).withEndAction {
            if (!colaAbierta) capaCola.visibility = View.GONE
        }.start()
    }

    private inner class AdaptadorColaLab(
        private var datos: List<PistaAudioFuente>,
        private var indiceActivo: Int,
        private var sonando: Boolean
    ) : BaseAdapter() {
        fun actualizar(nuevos: List<PistaAudioFuente>, idx: Int, son: Boolean) {
            datos = nuevos
            indiceActivo = idx
            sonando = son
            notifyDataSetChanged()
        }

        override fun getCount(): Int = datos.size
        override fun getItem(position: Int): PistaAudioFuente = datos[position]
        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val vh: ColaVH
            val v: View
            if (convertView == null) {
                val fila = LinearLayout(this@SopPlusActivity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    minimumHeight = dp(56)
                    setPadding(dp(12), dp(8), dp(12), dp(8))
                }
                val pulsar = PulsarBarrasVista(this@SopPlusActivity).apply {
                    fijarColor(col(R.color.mar_acento))
                }
                val tvNum = TextView(this@SopPlusActivity).apply {
                    textSize = 12.5f
                    gravity = Gravity.CENTER
                    setTextColor(col(R.color.mar_texto_suave))
                }
                val marcoNum = FrameLayout(this@SopPlusActivity).apply {
                    addView(tvNum, FrameLayout.LayoutParams(-1, -1))
                    addView(pulsar, FrameLayout.LayoutParams(dp(14), dp(14), Gravity.CENTER))
                }
                val tvTit = TextView(this@SopPlusActivity).apply {
                    textSize = 14.5f
                    setTypeface(null, Typeface.BOLD)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                }
                val tvArt = TextView(this@SopPlusActivity).apply {
                    textSize = 12.5f
                    setTextColor(col(R.color.mar_texto_suave))
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                }
                val textos = LinearLayout(this@SopPlusActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(tvTit)
                    addView(tvArt)
                }
                val tvDur = TextView(this@SopPlusActivity).apply {
                    textSize = 12f
                    setTextColor(col(R.color.mar_texto_suave))
                }
                fila.addView(marcoNum, LinearLayout.LayoutParams(dp(28), dp(28)).apply { marginEnd = dp(10) })
                fila.addView(textos, LinearLayout.LayoutParams(0, -2, 1f))
                fila.addView(tvDur, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(8) })
                val wrap = FrameLayout(this@SopPlusActivity).apply {
                    setPadding(0, dp(2), 0, dp(2))
                    addView(fila, FrameLayout.LayoutParams(-1, -2))
                }
                vh = ColaVH(fila, tvNum, pulsar, tvTit, tvArt, tvDur)
                wrap.tag = vh
                v = wrap
            } else {
                v = convertView
                vh = v.tag as ColaVH
            }
            val p = datos[position]
            val activo = position == indiceActivo
            vh.fila.background = if (activo) pildora(col(R.color.pastel_lila), col(R.color.mar_acento), radioDp = 14) else null
            vh.tvTit.text = p.tituloVisible()
            vh.tvTit.setTextColor(col(if (activo) R.color.mar_acento else R.color.mar_texto))
            vh.tvArt.text = p.artistaVisible()
            vh.tvDur.text = p.duracionMs?.let { AnalizadorFlacLab.formatearDuracion(it) }.orEmpty()
            vh.tvNum.text = "${position + 1}"
            vh.tvNum.visibility = if (activo) View.INVISIBLE else View.VISIBLE
            vh.pulsar.visibility = if (activo) View.VISIBLE else View.GONE
            vh.pulsar.fijarActivo(activo && sonando, presupuestoLab().animacionesCompositor)
            vh.fila.setOnClickListener {
                val baseCola = datos
                cerrarHojaCola()
                abrirEnReproductorPrincipal(p, baseCola)
            }
            return v
        }
    }

    private class ColaVH(
        val fila: LinearLayout,
        val tvNum: TextView,
        val pulsar: PulsarBarrasVista,
        val tvTit: TextView,
        val tvArt: TextView,
        val tvDur: TextView
    )

    // ---------- Utilidades de diseño fresco SOP (sin AMOLED, sin blur pesado) ----------

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
    private fun col(id: Int): Int = ContextCompat.getColor(this, id)

    private fun fondoFresco(): GradientDrawable = GradientDrawable(
        GradientDrawable.Orientation.TOP_BOTTOM,
        intArrayOf(
            col(R.color.amanecer_cielo),
            col(R.color.amanecer_lila),
            col(R.color.amanecer_rosa),
            col(R.color.amanecer_durazno)
        )
    )

    private fun tarjeta(fondo: Int = col(R.color.mar_superficie), radioDp: Int = 18, borde: Int = col(R.color.mar_borde)): GradientDrawable =
        cristalCasa.obtenerPlaca(fondo, borde, dp(radioDp).toFloat(), maxOf(1, dp(1)))

    private fun pildora(fondo: Int, borde: Int = Color.TRANSPARENT, radioDp: Int = 20): GradientDrawable =
        cristalCasa.obtenerPlaca(fondo, borde, dp(radioDp).toFloat(), if (borde != Color.TRANSPARENT) maxOf(1, dp(1)) else 0)

    private fun botonPrimario(texto: String, iconoRes: Int? = null, alTocar: () -> Unit): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            minimumHeight = dp(48)
            setPadding(dp(16), dp(10), dp(16), dp(10))
            background = pildora(col(R.color.mar_acento), radioDp = 14)
            isClickable = true
            isFocusable = true
            setOnClickListener { alTocar() }
            if (iconoRes != null) {
                addView(ImageView(context).apply {
                    setImageResource(iconoRes)
                    setColorFilter(col(R.color.mar_sobre_acento))
                }, LinearLayout.LayoutParams(dp(18), dp(18)).apply { marginEnd = dp(8) })
            }
            addView(TextView(context).apply {
                text = texto
                textSize = 14.5f
                setTypeface(null, Typeface.BOLD)
                setTextColor(col(R.color.mar_sobre_acento))
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            })
            TransicionesCasa.instalarPulsoTactil(this) { presupuestoLab() }
        }

    private fun botonSecundario(texto: String, iconoRes: Int? = null, alTocar: () -> Unit): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            minimumHeight = dp(48)
            setPadding(dp(10), dp(8), dp(10), dp(8))
            background = tarjeta(col(R.color.mar_superficie), radioDp = 14, borde = col(R.color.mar_borde))
            isClickable = true
            isFocusable = true
            setOnClickListener { alTocar() }
            if (iconoRes != null) {
                addView(ImageView(context).apply {
                    setImageResource(iconoRes)
                    setColorFilter(col(R.color.mar_acento))
                }, LinearLayout.LayoutParams(dp(16), dp(16)).apply { marginEnd = dp(6) })
            }
            addView(TextView(context).apply {
                text = texto
                textSize = 13.5f
                setTypeface(null, Typeface.BOLD)
                setTextColor(col(R.color.mar_texto))
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            })
            TransicionesCasa.instalarPulsoTactil(this) { presupuestoLab() }
        }

    private fun cabecera(titulo: String, subtitulo: String? = null, alVolver: () -> Unit): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(10), dp(16), dp(8))
            addView(ImageView(context).apply {
                setImageResource(R.drawable.ic_op_chevron_izq)
                setColorFilter(col(R.color.mar_texto))
                setPadding(dp(10), dp(10), dp(10), dp(10))
                contentDescription = "Volver"
                background = pildora(col(R.color.mar_superficie), col(R.color.mar_borde), radioDp = 22)
                setOnClickListener { alVolver() }
            }, LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginEnd = dp(12) })
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(TextView(context).apply {
                    text = titulo
                    textSize = 22f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(col(R.color.mar_texto))
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                })
                if (!subtitulo.isNullOrBlank()) {
                    addView(TextView(context).apply {
                        text = subtitulo
                        textSize = 12.5f
                        setTextColor(col(R.color.mar_texto_suave))
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                    })
                }
            }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(TextView(context).apply {
                text = "SOP"
                textSize = 11f
                setTypeface(null, Typeface.BOLD)
                setTextColor(col(R.color.mar_acento))
                setPadding(dp(10), dp(5), dp(10), dp(5))
                background = pildora(col(R.color.pastel_menta), col(R.color.mar_borde), radioDp = 12)
            })
        }

    // ---------- Carga y navegación ----------

    private fun cargarListaInicial() {
        ocupado = true
        hiloFondo.execute {
            val l = try { ProveedorFlacLocalLab.listar(this) } catch (_: Throwable) { emptyList() }
            val gen = swrPortada.almacen.generacionActual()
            val flacReales = l.count { it.veredicto.esFlacReal }
            val resumenActual = "${l.size} archivos en la biblioteca ($flacReales Formato FLAC)"
            val payload = JSONObject()
                .put("total", l.size)
                .put("flacReales", flacReales)
                .put("resumen", resumenActual)
                .toString()
            swrPortada.guardar(gen, "lab", payload)
            ui.post {
                if (isFinishing || isDestroyed) return@post
                pistasCache = l
                ocupado = false
                if (bannerDesdeSwr || estadoBanner.isNullOrBlank()) {
                    estadoBanner = resumenActual
                    bannerDesdeSwr = false
                }
                pintar()
            }
        }
    }

    private fun ejecutarEnFondo(mensajeInicio: String, tarea: () -> String) {
        ocupado = true
        bannerDesdeSwr = false
        estadoBanner = mensajeInicio
        pintar()
        hiloFondo.execute {
            val msg = try { tarea() } catch (t: Throwable) { "Ocurrió un error: ${t.message ?: "no se pudo completar"}" }
            ui.post {
                if (isFinishing || isDestroyed) return@post
                ocupado = false
                bannerDesdeSwr = false
                estadoBanner = msg
                pintar()
            }
        }
    }

    private fun pintar(transicion: TipoTransicion? = null) {
        vistaScrollActiva = null
        listaBibliotecaActual = null
        adaptadorBibliotecaActual = null
        basePaddingBottomPx = 0
        contenedorContenido.removeAllViews()
        val vista = when (pantallaActual) {
            PANTALLA_BIBLIOTECA -> construirBiblioteca()
            PANTALLA_DETALLE -> construirDetalle()
            PANTALLA_SISTEMA -> construirSistema()
            else -> construirEntrada()
        }
        contenedorContenido.addView(vista, FrameLayout.LayoutParams(-1, -1))
        val tipoAnim = transicion ?: if (ultimoTabPintado != null && ultimoTabPintado != pantallaActual) TipoTransicion.PESTANA else null
        ultimoTabPintado = pantallaActual
        if (tipoAnim != null) {
            TransicionesCasa.animarEntrada(vista, tipoAnim, presupuestoLab())
        }
        val tabDock = if (pantallaActual == PANTALLA_DETALLE) PANTALLA_BIBLIOTECA else pantallaActual
        dockFlotante.fijarDestinoActivo(tabDock)
        dockFlotante.aplicarPresupuesto(presupuestoLab())
        actualizarMiniDock()
        aplicarReservaInferior(dockFlotante.alturaReservaPx())
    }

    // ---------- Pantalla 1: Entrada SOP Open ----------

    private fun construirEntrada(): View {
        val cont = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(4), dp(16), dp(24))
        }
        val flacReales = pistasCache.count { it.veredicto.esFlacReal }
        val hiRes = pistasCache.count { it.veredicto.estado == EstadoAutenticidad.VERIFICADO_HIRES }
        val avisos = pistasCache.count {
            it.veredicto.estado == EstadoAutenticidad.FALSO_CONTENEDOR ||
                it.veredicto.estado == EstadoAutenticidad.POSIBLE_TRANSCODIFICADO ||
                it.veredicto.estado == EstadoAutenticidad.ARCHIVO_DANADO
        }

        // Tarjeta protagonista de bienvenida de la biblioteca
        val hero = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = tarjeta(col(R.color.mar_superficie), radioDp = 22)
            setPadding(dp(18), dp(18), dp(18), dp(18))
        }
        val filaMarca = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        filaMarca.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_nav_musica)
            setColorFilter(col(R.color.mar_acento))
            setPadding(dp(11), dp(11), dp(11), dp(11))
            background = pildora(col(R.color.pastel_lila), col(R.color.mar_borde), radioDp = 16)
        }, LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginEnd = dp(14) })
        filaMarca.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(context).apply {
                text = "SOP Open"
                textSize = 18f
                setTypeface(null, Typeface.BOLD)
                setTextColor(col(R.color.mar_texto))
            })
            addView(TextView(context).apply {
                text = "Video y música en una sola sesión"
                textSize = 13.5f
                setTextColor(col(R.color.mar_texto_suave))
            })
        }, LinearLayout.LayoutParams(0, -2, 1f))
        hero.addView(filaMarca)
        hero.addView(TextView(this).apply {
            text = "Explora videos o escucha canciones con la pantalla apagada."
            textSize = 14f
            setTextColor(col(R.color.mar_texto_suave))
            setLineSpacing(dp(2).toFloat(), 1f)
            setPadding(0, dp(12), 0, dp(14))
        })
        fun abrirSeccion(musica: Boolean) {
            startActivity(Intent(this, MainActivity::class.java).apply {
                action = "app.seaofproblems.plus.SECCION"
                putExtra("musica", musica)
                addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            })
        }
        hero.addView(botonPrimario("Solo Música", R.drawable.ic_nav_musica) { abrirSeccion(true) })
        hero.addView(botonSecundario("Video", R.drawable.ic_op_video) { abrirSeccion(false) },
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        hero.addView(botonSecundario("Extensiones de audio", R.drawable.ic_op_agregar) { FuenteRemota.abrir(this) },
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8); bottomMargin = dp(8) })
        hero.addView(botonSecundario("Biblioteca del teléfono (${pistasCache.size})", R.drawable.ic_op_biblioteca) {
            pantallaActual = PANTALLA_BIBLIOTECA
            pintar()
        }, LinearLayout.LayoutParams(-1, -2))
        val filaAcc = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        filaAcc.addView(botonSecundario("Archivos", R.drawable.ic_op_agregar) {
            selectorArchivos.launch(arrayOf("*/*"))
        }.apply { contentDescription = "Elegir archivos locales" }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(8) })
        filaAcc.addView(botonSecundario("Carpeta", R.drawable.ic_op_carpeta) {
            selectorCarpeta.launch(null)
        }.apply { contentDescription = "Agregar carpeta local" }, LinearLayout.LayoutParams(0, -2, 1f))
        hero.addView(filaAcc, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
        cont.addView(hero)

        if (!estadoBanner.isNullOrBlank()) {
            cont.addView(avisoLinea(estadoBanner!!, ocupado), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
        }

        // Métricas reales
        val grid = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun chipMetrica(num: String, lbl: String, fondo: Int) = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = tarjeta(fondo, radioDp = 16)
            setPadding(dp(8), dp(12), dp(8), dp(12))
            addView(TextView(context).apply {
                text = num
                textSize = 20f
                setTypeface(null, Typeface.BOLD)
                setTextColor(col(R.color.mar_texto))
            })
            addView(TextView(context).apply {
                text = lbl
                textSize = 11.5f
                setTextColor(col(R.color.mar_texto_suave))
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            })
        }
        grid.addView(chipMetrica(flacReales.toString(), "Formato FLAC", col(R.color.pastel_menta)), LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(8) })
        grid.addView(chipMetrica(hiRes.toString(), "Hi-Res", col(R.color.pastel_lila)), LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(8) })
        grid.addView(chipMetrica(avisos.toString(), "Avisos", col(R.color.pastel_durazno)), LinearLayout.LayoutParams(0, -2, 1f))
        cont.addView(grid, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })

        // Tarjeta de puerta de fuente de audio
        val puerta = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = tarjeta(col(R.color.mar_superficie), radioDp = 18)
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        puerta.addView(TextView(this).apply {
            text = "Puerta de fuente de audio"
            textSize = 15.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(col(R.color.mar_texto))
        })
        for (prov in RegistroFuentesAudio.todos()) {
            puerta.addView(TextView(this).apply {
                text = prov.nombreVisible
                textSize = 14f
                setTypeface(null, Typeface.BOLD)
                setTextColor(col(R.color.mar_acento))
                setPadding(0, dp(8), 0, dp(2))
            })
            puerta.addView(TextView(this).apply {
                text = prov.descripcionHonesta
                textSize = 13f
                setTextColor(col(R.color.mar_texto_suave))
            })
        }
        cont.addView(puerta, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })

        // Tarjeta de aislamiento real
        val aislamiento = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = tarjeta(col(R.color.mar_vidrio), radioDp = 18)
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        aislamiento.addView(TextView(this).apply {
            text = "Aislamiento verificado"
            textSize = 15.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(col(R.color.mar_texto))
        })
        listOf(
            "Elige qué archivos y carpetas quieres abrir",
            "Descargas con extensión instalada por ti",
            "El análisis comprueba el formato del archivo",
            "La frecuencia y los bits no garantizan el origen sin pérdida"
        ).forEach { linea ->
            aislamiento.addView(TextView(this).apply {
                text = linea
                textSize = 13f
                setTextColor(col(R.color.mar_texto_suave))
                setPadding(0, dp(5), 0, 0)
            })
        }
        cont.addView(aislamiento, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })

        // Carpetas agregadas
        val carpetas = ProveedorFlacLocalLab.carpetas(this)
        if (carpetas.isNotEmpty()) {
            val cCard = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = tarjeta(col(R.color.mar_superficie), radioDp = 18)
                setPadding(dp(16), dp(14), dp(16), dp(10))
            }
            cCard.addView(TextView(this).apply {
                text = "Carpetas de la biblioteca (${carpetas.size})"
                textSize = 15f
                setTypeface(null, Typeface.BOLD)
                setTextColor(col(R.color.mar_texto))
            })
            for (c in carpetas) {
                val fila = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, dp(8), 0, dp(4))
                }
                fila.addView(TextView(this).apply {
                    text = c.nombre
                    textSize = 14f
                    setTextColor(col(R.color.mar_texto))
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                }, LinearLayout.LayoutParams(0, -2, 1f))
                fila.addView(TextView(this).apply {
                    text = "Quitar"
                    textSize = 13f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(col(R.color.mar_acento))
                    setPadding(dp(10), dp(6), dp(10), dp(6))
                    setOnClickListener {
                        DialogoCasa(this@SopPlusActivity)
                            .setTitle("Quitar «${c.nombre}»")
                            .setMessage("Solo deja de aparecer en SOP Open. No borra ningún archivo del aparato.")
                            .setPositiveButton("Quitar") { _, _ ->
                                ejecutarEnFondo("Actualizando lista…") {
                                    ProveedorFlacLocalLab.quitarCarpeta(this@SopPlusActivity, c.uri)
                                    val r = ProveedorFlacLocalLab.escanear(this@SopPlusActivity)
                                    pistasCache = ProveedorFlacLocalLab.listar(this@SopPlusActivity)
                                    "Carpeta quitada · ${r.total} archivos restantes."
                                }
                            }
                            .setNegativeButton("Cancelar", null)
                            .show()
                    }
                })
                cCard.addView(fila)
            }
            cont.addView(cCard, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
        }

        val filaInf = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        filaInf.addView(botonSecundario("Reescanear", R.drawable.ic_op_recargar) {
            ejecutarEnFondo("Reescaneando archivos…") {
                val r = ProveedorFlacLocalLab.escanear(this)
                pistasCache = ProveedorFlacLocalLab.listar(this)
                "Listo · ${r.total} archivos (${r.flacReales} Formato FLAC, ${r.avisos} avisos)"
            }
        }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(8) })
        filaInf.addView(botonSecundario("Ecualizador", R.drawable.ic_op_ecualizador) {
            abrirEcualizadorSop()
        }, LinearLayout.LayoutParams(0, -2, 1f))
        cont.addView(filaInf, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })

        // Tarjeta de nivel de rendimiento y memoria activa
        val pres = presupuestoLab()
        val rCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = tarjeta(col(R.color.pastel_lila), radioDp = 18)
            setPadding(dp(16), dp(12), dp(16), dp(12))
            isClickable = true
            setOnClickListener {
                pantallaActual = PANTALLA_SISTEMA
                dockFlotante.expandir()
                pintar()
            }
        }
        rCard.addView(TextView(this).apply {
            text = "Modo ${pres.nivel.etiquetaVisible} · ${if (forzarAhorroLab) "manual" else "automático"}"
            textSize = 14.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(col(R.color.mar_acento))
        })
        rCard.addView(TextView(this).apply {
            text = PoliticaRendimiento.descripcionCorta(pres)
            textSize = 12.5f
            setTextColor(col(R.color.mar_texto))
            setPadding(0, dp(2), 0, 0)
        })
        cont.addView(rCard, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })

        val raizCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        raizCol.addView(cabecera("SOP Open", "Música, video y extensiones") { finish() })
        val svEntrada = ScrollView(this).apply {
            isFillViewport = true
            clipToPadding = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(cont)
        }
        vistaScrollActiva = svEntrada
        basePaddingBottomPx = dp(12)
        dockFlotante.acoplarScrollView(svEntrada)
        raizCol.addView(svEntrada, LinearLayout.LayoutParams(-1, 0, 1f))
        return raizCol
    }

    // ---------- Pantalla 2: Biblioteca FLAC local ----------

    private fun pistasFiltradas(): List<PistaAudioFuente> {
        val base = when (filtroActual) {
            1 -> pistasCache.filter { it.veredicto.esFlacReal }
            2 -> pistasCache.filter { it.veredicto.estado == EstadoAutenticidad.VERIFICADO_HIRES }
            3 -> pistasCache.filter {
                it.veredicto.estado == EstadoAutenticidad.FALSO_CONTENEDOR ||
                    it.veredicto.estado == EstadoAutenticidad.POSIBLE_TRANSCODIFICADO ||
                    it.veredicto.estado == EstadoAutenticidad.ARCHIVO_DANADO
            }
            else -> pistasCache
        }
        val q = consultaActual.trim().lowercase(Locale.ROOT)
        if (q.isEmpty()) return base
        return base.filter { p ->
            "${p.titulo.orEmpty()} ${p.artista.orEmpty()} ${p.album.orEmpty()} ${p.nombreArchivo} ${p.isrc.orEmpty()}"
                .lowercase(Locale.ROOT).contains(q)
        }
    }

    private fun construirBiblioteca(): View {
        val raizCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        raizCol.addView(cabecera("Biblioteca FLAC", "${pistasCache.size} en la biblioteca") {
            pantallaActual = PANTALLA_ENTRADA
            pintar()
        })

        // Buscador y acciones
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(2), dp(16), dp(8))
        }
        val buscador = EditText(this).apply {
            hint = "Buscar título, artista, álbum o archivo"
            setText(consultaActual)
            setSelection(text.length)
            setSingleLine(true)
            textSize = 14.5f
            setTextColor(col(R.color.mar_texto))
            setHintTextColor(col(R.color.mar_texto_suave))
            setPadding(dp(14), dp(10), dp(14), dp(10))
            background = tarjeta(col(R.color.mar_superficie), radioDp = 14)
        }
        top.addView(buscador, LinearLayout.LayoutParams(-1, -2))

        val chipsScroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        val chips = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(10), 0, dp(2))
        }
        val etiquetasFiltro = listOf("Todos", "Formato FLAC", "Hi-Res", "Avisos")
        etiquetasFiltro.forEachIndexed { idx, txt ->
            val activo = filtroActual == idx
            chips.addView(TextView(this).apply {
                text = txt
                textSize = 13f
                gravity = Gravity.CENTER
                minimumHeight = dp(48)
                setTypeface(null, Typeface.BOLD)
                setTextColor(col(if (activo) R.color.mar_sobre_acento else R.color.mar_texto))
                setPadding(dp(16), 0, dp(16), 0)
                background = pildora(
                    if (activo) col(R.color.mar_acento) else col(R.color.mar_superficie),
                    if (activo) Color.TRANSPARENT else col(R.color.mar_borde),
                    radioDp = 24
                )
                setOnClickListener {
                    if (filtroActual != idx) {
                        filtroActual = idx
                        pintar()
                    }
                }
                TransicionesCasa.instalarPulsoTactil(this) { presupuestoLab() }
            }, LinearLayout.LayoutParams(-2, dp(48)).apply { marginEnd = dp(8) })
        }
        chipsScroll.addView(chips)
        top.addView(chipsScroll)

        val filaBotones = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(8), 0, 0)
        }
        filaBotones.addView(botonSecundario("Archivos", R.drawable.ic_op_agregar) {
            selectorArchivos.launch(arrayOf("*/*"))
        }.apply { contentDescription = "Elegir archivos locales" }, LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginEnd = dp(8) })
        filaBotones.addView(botonSecundario("Carpeta", R.drawable.ic_op_carpeta) {
            selectorCarpeta.launch(null)
        }.apply { contentDescription = "Agregar carpeta local" }, LinearLayout.LayoutParams(0, dp(48), 1f))
        top.addView(filaBotones)

        if (!estadoBanner.isNullOrBlank()) {
            top.addView(avisoLinea(estadoBanner!!, ocupado), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        }
        raizCol.addView(top)

        val listaFiltrada = pistasFiltradas()
        val adapter = AdaptadorBibliotecaLab(listaFiltrada)
        val lv = ListView(this).apply {
            divider = null
            dividerHeight = 0
            clipToPadding = false
            setPadding(dp(16), dp(2), dp(16), dp(24))
            this.adapter = adapter
        }
        listaBibliotecaActual = lv
        adaptadorBibliotecaActual = adapter
        vistaScrollActiva = lv
        basePaddingBottomPx = dp(12)
        dockFlotante.acoplarListView(lv)
        val tvVacio = TextView(this).apply {
            text = if (pistasCache.isEmpty()) {
                "Todavía no hay archivos en SOP Open.\nPulsa «Elegir archivos» o «Agregar carpeta» para probar Formato FLAC o archivos mal etiquetados."
            } else {
                "Ningún archivo coincide con el filtro actual."
            }
            textSize = 14.5f
            gravity = Gravity.CENTER
            setTextColor(col(R.color.mar_texto_suave))
            setPadding(dp(24), dp(36), dp(24), dp(24))
            visibility = if (listaFiltrada.isEmpty()) View.VISIBLE else View.GONE
        }

        buscador.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                consultaActual = s?.toString().orEmpty()
                val nuevas = pistasFiltradas()
                adapter.actualizar(nuevas)
                tvVacio.visibility = if (nuevas.isEmpty()) View.VISIBLE else View.GONE
            }
        })

        raizCol.addView(FrameLayout(this).apply {
            addView(lv, FrameLayout.LayoutParams(-1, -1))
            addView(tvVacio, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))
        }, LinearLayout.LayoutParams(-1, 0, 1f))
        return raizCol
    }

    private inner class AdaptadorBibliotecaLab(private var datos: List<PistaAudioFuente>) : BaseAdapter() {
        private var clavesEstables: List<String> = EscaleraImagenes.clavesConOcurrencia(datos.map { it.id })

        fun actualizar(nuevos: List<PistaAudioFuente>) {
            datos = nuevos
            clavesEstables = EscaleraImagenes.clavesConOcurrencia(nuevos.map { it.id })
            notifyDataSetChanged()
        }

        override fun getCount(): Int = datos.size
        override fun getItem(position: Int): PistaAudioFuente = datos[position]
        override fun getItemId(position: Int): Long = clavesEstables.getOrNull(position)?.hashCode()?.toLong() ?: position.toLong()
        override fun hasStableIds(): Boolean = true

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val vh: ViewHolder
            val root: View
            if (convertView == null) {
                val card = LinearLayout(this@SopPlusActivity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    background = tarjeta(col(R.color.mar_superficie), radioDp = 16)
                    setPadding(dp(12), dp(12), dp(10), dp(12))
                }
                val marco = FrameLayout(this@SopPlusActivity).apply {
                    background = pildora(col(R.color.pastel_lila), radioDp = 12)
                    clipToOutline = true
                    outlineProvider = object : ViewOutlineProvider() {
                        override fun getOutline(v: View, o: Outline) {
                            o.setRoundRect(0, 0, v.width, v.height, dp(12).toFloat())
                        }
                    }
                }
                val ivIcono = ImageView(this@SopPlusActivity).apply {
                    setImageResource(R.drawable.ic_nav_musica)
                    setColorFilter(col(R.color.mar_texto_suave))
                }
                val ivPortada = ImageView(this@SopPlusActivity).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP
                }
                marco.addView(ivIcono, FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER))
                marco.addView(ivPortada, FrameLayout.LayoutParams(-1, -1))
                card.addView(marco, LinearLayout.LayoutParams(dp(56), dp(56)).apply { marginEnd = dp(12) })

                val textos = LinearLayout(this@SopPlusActivity).apply { orientation = LinearLayout.VERTICAL }
                val filaTitulo = LinearLayout(this@SopPlusActivity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                val pulsarFila = PulsarBarrasVista(this@SopPlusActivity).apply {
                    fijarColor(col(R.color.mar_acento))
                    visibility = View.GONE
                }
                val tvTitulo = TextView(this@SopPlusActivity).apply {
                    textSize = 15.5f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(col(R.color.mar_texto))
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                }
                filaTitulo.addView(pulsarFila, LinearLayout.LayoutParams(dp(12), dp(12)).apply { marginEnd = dp(6) })
                filaTitulo.addView(tvTitulo, LinearLayout.LayoutParams(0, -2, 1f))
                val filaSub = LinearLayout(this@SopPlusActivity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                val tvSub = TextView(this@SopPlusActivity).apply {
                    textSize = 13f
                    setTextColor(col(R.color.mar_texto_suave))
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                }
                val tvDur = TextView(this@SopPlusActivity).apply {
                    textSize = 12.5f
                    setTextColor(col(R.color.mar_texto_suave))
                    maxLines = 1
                }
                filaSub.addView(tvSub, LinearLayout.LayoutParams(0, -2, 1f))
                filaSub.addView(tvDur, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(6) })
                val tvBadge = TextView(this@SopPlusActivity).apply {
                    textSize = 11.5f
                    setTypeface(null, Typeface.BOLD)
                    setPadding(dp(8), dp(3), dp(8), dp(3))
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                }
                textos.addView(filaTitulo)
                textos.addView(filaSub, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(2) })
                textos.addView(tvBadge, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(5) })
                card.addView(textos, LinearLayout.LayoutParams(0, -2, 1f))

                val btnPlay = ImageView(this@SopPlusActivity).apply {
                    setImageResource(R.drawable.ic_mus_play)
                    setColorFilter(col(R.color.mar_acento))
                    setPadding(dp(11), dp(11), dp(11), dp(11))
                    contentDescription = "Reproducir"
                    background = pildora(col(R.color.pastel_lila), col(R.color.mar_borde), radioDp = 22)
                }
                TransicionesCasa.instalarPulsoTactil(btnPlay) { presupuestoLab() }
                card.addView(btnPlay, LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginStart = dp(8) })

                val wrap = FrameLayout(this@SopPlusActivity).apply {
                    setPadding(0, dp(4), 0, dp(6))
                    addView(card, FrameLayout.LayoutParams(-1, -2))
                }
                vh = ViewHolder(card, marco, ivPortada, ivIcono, pulsarFila, tvTitulo, tvSub, tvDur, tvBadge, btnPlay)
                wrap.tag = vh
                root = wrap
            } else {
                root = convertView
                vh = root.tag as ViewHolder
            }

            val p = datos[position]
            vh.pistaId = p.id
            vh.tvTitulo.text = p.tituloVisible()
            aplicarEstadoActivoFila(vh)
            vh.tvSub.text = p.artista?.takeIf { it.isNotBlank() } ?: "Sin artista"
            val dur = p.duracionMs?.let { AnalizadorFlacLab.formatearDuracion(it) }
            vh.tvDur.text = dur?.let { "· $it" }.orEmpty()
            vh.tvDur.visibility = if (dur.isNullOrBlank()) View.GONE else View.VISIBLE
            val (badgeTxt, badgeBg, badgeFg) = estiloEstado(p.veredicto, p.calidadPrincipal())
            vh.tvBadge.text = badgeTxt
            vh.tvBadge.setTextColor(badgeFg)
            vh.tvBadge.background = pildora(badgeBg, radioDp = 10)

            cargadorImagenes.cancelar(vh.ivPortada)
            vh.ivPortada.setImageBitmap(null)
            vh.ivPortada.tag = p.caratulaUri
            vh.ivIcono.visibility = View.VISIBLE
            if (!p.caratulaUri.isNullOrBlank()) {
                cargadorImagenes.cargar(vh.ivPortada, p.caratulaUri, RolImagen.FILA, opaca = true) { bmp ->
                    if (bmp != null && vh.ivPortada.tag == p.caratulaUri) {
                        vh.ivIcono.visibility = View.GONE
                    }
                }
            }

            vh.card.setOnClickListener {
                pistaActivaDockId = p.id
                pistaDetalleId = p.id
                pantallaActual = PANTALLA_DETALLE
                mostrarEvidencia = false
                pintar(TipoTransicion.ENTRAR_DETALLE)
            }
            val reproducible = p.calidadPrincipal()?.verificada == true && p.veredicto.estado != EstadoAutenticidad.ARCHIVO_DANADO
            vh.btnPlay.visibility = if (reproducible) View.VISIBLE else View.INVISIBLE
            vh.btnPlay.isEnabled = reproducible
            vh.btnPlay.setOnClickListener {
                if (reproducible) {
                    val rect = GeometriaVuelo.rectDeVistaEn(vh.marcoPortada, raiz)
                    val bmp = (vh.ivPortada.drawable as? BitmapDrawable)?.bitmap
                    reproducirEnSop(p, datos, rect, bmp)
                }
            }
            return root
        }
    }

    private fun aplicarEstadoActivoFila(vh: ViewHolder) {
        val esActiva = vh.pistaId != null && vh.pistaId == ultimoEstadoRepro.pistaActual?.id
        val sonando = esActiva && ultimoEstadoRepro.sonando
        vh.card.background = tarjeta(
            if (esActiva) col(R.color.pastel_lila) else col(R.color.mar_superficie),
            radioDp = 16,
            borde = if (esActiva) col(R.color.mar_acento) else col(R.color.mar_borde)
        )
        vh.tvTitulo.setTextColor(col(if (esActiva) R.color.mar_acento else R.color.mar_texto))
        vh.pulsarFila.visibility = if (sonando) View.VISIBLE else View.GONE
        vh.pulsarFila.fijarActivo(sonando, presupuestoLab().animacionesCompositor)
        vh.btnPlay.setImageResource(if (sonando) R.drawable.ic_mus_pause else R.drawable.ic_mus_play)
    }

    private fun actualizarIndicadoresListaVisible() {
        val lv = listaBibliotecaActual ?: return
        for (i in 0 until lv.childCount) {
            val vh = lv.getChildAt(i)?.tag as? ViewHolder ?: continue
            aplicarEstadoActivoFila(vh)
        }
    }

    private class ViewHolder(
        val card: View,
        val marcoPortada: FrameLayout,
        val ivPortada: ImageView,
        val ivIcono: ImageView,
        val pulsarFila: PulsarBarrasVista,
        val tvTitulo: TextView,
        val tvSub: TextView,
        val tvDur: TextView,
        val tvBadge: TextView,
        val btnPlay: ImageView,
        var pistaId: String? = null
    )

    // ---------- Pantalla 3: Detalle y selector de calidad ----------

    private fun construirDetalle(): View {
        val pista = pistasCache.firstOrNull { it.id == pistaDetalleId }
        val raizCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        raizCol.addView(cabecera("Detalle de audio", pista?.nombreArchivo ?: "No encontrada") {
            pantallaActual = PANTALLA_BIBLIOTECA
            pintar()
        })
        if (pista == null) {
            raizCol.addView(TextView(this).apply {
                text = "No se encontró esta pista en la biblioteca."
                textSize = 15f
                setTextColor(col(R.color.mar_texto_suave))
                setPadding(dp(20), dp(32), dp(20), dp(20))
            })
            return raizCol
        }

        val cont = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(6), dp(16), dp(28))
        }

        // Portada protagonista con tinte ambiente precalculado suave (sin AMOLED)
        val marcoHero = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            background = tarjeta(col(R.color.mar_superficie), radioDp = 24)
            setPadding(dp(18), dp(18), dp(18), dp(18))
        }
        val lado = minOf(dp(220), (resources.displayMetrics.widthPixels * 0.56f).toInt())
        val cajaPortada = FrameLayout(this).apply {
            background = pildora(col(R.color.pastel_lila), col(R.color.mar_borde), radioDp = 20)
            clipToOutline = true
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(v: View, o: Outline) {
                    o.setRoundRect(0, 0, v.width, v.height, dp(20).toFloat())
                }
            }
        }
        val ivSinPortada = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            addView(ImageView(context).apply {
                setImageResource(R.drawable.ic_nav_musica)
                setColorFilter(col(R.color.mar_texto_suave))
            }, LinearLayout.LayoutParams(dp(44), dp(44)))
            addView(TextView(context).apply {
                text = "Sin portada"
                textSize = 12f
                gravity = Gravity.CENTER
                maxLines = 1
                setTextColor(col(R.color.mar_texto_suave))
                setPadding(dp(8), dp(6), dp(8), 0)
            }, LinearLayout.LayoutParams(-1, -2))
        }
        val ivPortada = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        cajaPortada.addView(ivSinPortada, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER))
        cajaPortada.addView(ivPortada, FrameLayout.LayoutParams(-1, -1))
        if (!pista.caratulaUri.isNullOrBlank()) {
            cargadorImagenes.cargar(ivPortada, pista.caratulaUri, RolImagen.CABECERA, opaca = true) { bmp ->
                if (bmp == null || isFinishing || isDestroyed) return@cargar
                ivSinPortada.visibility = View.GONE
                aplicarTinteSuave(marcoHero, bmp)
            }
        }
        marcoHero.addView(cajaPortada, LinearLayout.LayoutParams(lado, lado))

        marcoHero.addView(TextView(this).apply {
            text = pista.tituloVisible()
            textSize = 21f
            gravity = Gravity.CENTER
            setTypeface(null, Typeface.BOLD)
            setTextColor(col(R.color.mar_texto))
            setPadding(0, dp(14), 0, dp(2))
        })
        marcoHero.addView(TextView(this).apply {
            text = pista.artistaVisible()
            textSize = 15f
            gravity = Gravity.CENTER
            setTextColor(col(R.color.mar_texto_suave))
        })
        marcoHero.addView(TextView(this).apply {
            text = listOfNotNull(
                pista.album?.takeIf { it.isNotBlank() } ?: "Sin álbum",
                pista.anio?.toString(),
                pista.duracionMs?.let { AnalizadorFlacLab.formatearDuracion(it) }
            ).joinToString(" · ")
            textSize = 13f
            gravity = Gravity.CENTER
            setTextColor(col(R.color.mar_texto_suave))
            setPadding(0, dp(4), 0, dp(12))
        })

        // Acciones de reproducción (anchas, legibles, nada cortado)
        val puedeRepro = pista.calidadPrincipal()?.verificada == true && pista.veredicto.estado != EstadoAutenticidad.ARCHIVO_DANADO
        if (puedeRepro) {
            val cola = pistasFiltradas().filter { it.calidadPrincipal()?.verificada == true }.ifEmpty { listOf(pista) }
            marcoHero.addView(botonPrimario("Reproducir en Solo Música", R.drawable.ic_mus_play) {
                val rect = GeometriaVuelo.rectDeVistaEn(cajaPortada, raiz)
                val bmp = (ivPortada.drawable as? BitmapDrawable)?.bitmap
                reproducirEnSop(pista, cola, rect, bmp)
            }, LinearLayout.LayoutParams(-1, -2))
            val filaSec = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            filaSec.addView(botonSecundario("Ecualizador", R.drawable.ic_op_ecualizador) {
                abrirEcualizadorSop()
            }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(8) })
            filaSec.addView(botonSecundario("Cola (${cola.size})", R.drawable.ic_op_cola) {
                abrirHojaCola(cola)
            }, LinearLayout.LayoutParams(0, -2, 1f))
            marcoHero.addView(filaSec, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        } else {
            marcoHero.addView(TextView(this).apply {
                text = "Reproducción bloqueada por seguridad: este archivo no es un audio válido."
                textSize = 13.5f
                gravity = Gravity.CENTER
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.parseColor("#8A241A"))
                setPadding(dp(12), dp(10), dp(12), dp(10))
                background = pildora(Color.parseColor("#FDE8E5"), Color.parseColor("#E9BEB8"), radioDp = 12)
            }, LinearLayout.LayoutParams(-1, -2))
        }
        cont.addView(marcoHero)

        // Tarjeta de veredicto anti-FLAC falso
        val (_, vBg, vFg) = estiloEstado(pista.veredicto, pista.calidadPrincipal())
        val vCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = tarjeta(vBg, radioDp = 18, borde = ColorUtils.blendARGB(vBg, vFg, 0.25f))
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        vCard.addView(TextView(this).apply {
            text = pista.veredicto.tituloAviso
            textSize = 15.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(vFg)
        })
        vCard.addView(TextView(this).apply {
            text = pista.veredicto.detalleAviso
            textSize = 13.5f
            setTextColor(col(R.color.mar_texto))
            setLineSpacing(dp(2).toFloat(), 1f)
            setPadding(0, dp(4), 0, dp(10))
        })
        val filaVer = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        if (puedeRepro) {
            filaVer.addView(botonSecundario(if (analizandoEspectro) "Analizando…" else "Espectro", R.drawable.ic_op_herramienta) {
                if (analizandoEspectro) return@botonSecundario
                analizandoEspectro = true
                pintar()
                hiloFondo.execute {
                    val act = try { ProveedorFlacLocalLab.ejecutarAnalisisEspectro(this, pista.id) } catch (_: Throwable) { null }
                    ui.post {
                        if (isFinishing || isDestroyed) return@post
                        analizandoEspectro = false
                        if (act != null) {
                            pistasCache = ProveedorFlacLocalLab.listar(this)
                            mostrarEvidencia = true
                            bannerDesdeSwr = false
                            estadoBanner = act.espectro?.resumen
                        }
                        pintar()
                    }
                }
            }.apply { contentDescription = "Analizar espectro del archivo" }, LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginEnd = dp(8) })
        }
        filaVer.addView(botonSecundario(if (mostrarEvidencia) "Ocultar" else "Evidencia", R.drawable.ic_op_ojo) {
            mostrarEvidencia = !mostrarEvidencia
            pintar()
        }.apply { contentDescription = "Ver u ocultar evidencia técnica" }, LinearLayout.LayoutParams(0, dp(48), 1f))
        vCard.addView(filaVer)

        if (mostrarEvidencia) {
            val evBox = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = pildora(col(R.color.mar_superficie), col(R.color.mar_borde), radioDp = 12)
                setPadding(dp(12), dp(10), dp(12), dp(10))
            }
            for (ev in pista.veredicto.evidencias) {
                evBox.addView(TextView(this).apply {
                    text = "• $ev"
                    textSize = 12.5f
                    setTextColor(col(R.color.mar_texto_suave))
                    setPadding(0, dp(2), 0, dp(2))
                })
            }
            vCard.addView(evBox, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
        }
        cont.addView(vCard, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })

        // Selector de calidad honesto (solo lo que existe de verdad)
        val qCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = tarjeta(col(R.color.mar_superficie), radioDp = 18)
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        qCard.addView(TextView(this).apply {
            text = "Selector de calidad real"
            textSize = 15.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(col(R.color.mar_texto))
        })
        qCard.addView(TextView(this).apply {
            text = "Se muestra el formato leído del archivo. Su origen puede ser desconocido."
            textSize = 12.5f
            setTextColor(col(R.color.mar_texto_suave))
            setPadding(0, dp(2), 0, dp(8))
        })
        val elegida = calidadElegidaPorPista[pista.id] ?: pista.calidadPrincipal()?.id
        for (cal in pista.calidadesDisponibles) {
            val sel = cal.id == elegida
            val opt = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = tarjeta(
                    if (sel) col(R.color.pastel_lila) else col(R.color.mar_vidrio),
                    radioDp = 14,
                    borde = if (sel) col(R.color.mar_acento) else col(R.color.mar_borde)
                )
                setPadding(dp(12), dp(10), dp(12), dp(10))
                setOnClickListener {
                    calidadElegidaPorPista[pista.id] = cal.id
                    pintar()
                }
            }
            opt.addView(TextView(this).apply {
                text = cal.etiqueta
                textSize = 14.5f
                setTypeface(null, Typeface.BOLD)
                setTextColor(col(R.color.mar_texto))
            })
            val detalles = listOfNotNull(
                "Códec: ${cal.codec}",
                "Contenedor: ${cal.contenedor}",
                cal.bitsPorMuestra?.let { "$it bits" },
                cal.frecuenciaHz?.let { AnalizadorFlacLab.formatearFrecuencia(it) },
                cal.canales?.let { AnalizadorFlacLab.nombreCanales(it) },
                cal.bitrateKbps?.let { "$it kbps real" },
                AnalizadorFlacLab.formatearTam(cal.tamBytes).takeIf { it != "—" }
            ).joinToString(" · ")
            opt.addView(TextView(this).apply {
                text = detalles
                textSize = 12.5f
                setTextColor(col(R.color.mar_texto_suave))
                setPadding(0, dp(3), 0, dp(2))
            })
            opt.addView(TextView(this).apply {
                text = cal.notaHonesta
                textSize = 12f
                setTextColor(col(R.color.mar_texto_suave))
            })
            qCard.addView(opt, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
        }

        // Cadena de salida viva (etiqueta honesta: audioFormat solo refleja la entrada del motor)
        val af = ReproductorService.audioFormatActual()
        if (af != null) {
            qCard.addView(TextView(this).apply {
                val sr = if (af.sampleRate > 0) AnalizadorFlacLab.formatearFrecuencia(af.sampleRate) else "—"
                val eqTxt = if (Ecualizador.encendido) (Ecualizador.preset ?: "Personalizado") else "Apagado"
                text = "Entrada del motor: ${af.sampleMimeType ?: "audio"} · $sr · Ecualizador: $eqTxt · Salida sin confirmar"
                textSize = 12f
                setTextColor(col(R.color.mar_acento))
                setPadding(0, dp(10), 0, 0)
            })
        }
        cont.addView(qCard, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })

        // Metadatos honestos
        val mCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = tarjeta(col(R.color.mar_superficie), radioDp = 18)
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        mCard.addView(TextView(this).apply {
            text = "Metadatos del archivo"
            textSize = 15.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(col(R.color.mar_texto))
            setPadding(0, 0, 0, dp(6))
        })
        fun filaMeta(etiqueta: String, valor: String?) {
            val f = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(3), 0, dp(3)) }
            f.addView(TextView(this).apply {
                text = etiqueta
                textSize = 13f
                setTextColor(col(R.color.mar_texto_suave))
            }, LinearLayout.LayoutParams(dp(108), -2))
            f.addView(TextView(this).apply {
                text = valor?.takeIf { it.isNotBlank() } ?: "No incluido"
                textSize = 13f
                setTextColor(col(if (valor.isNullOrBlank()) R.color.mar_texto_suave else R.color.mar_texto))
            }, LinearLayout.LayoutParams(0, -2, 1f))
            mCard.addView(f)
        }
        filaMeta("Archivo", pista.nombreArchivo)
        filaMeta("Título", pista.titulo)
        filaMeta("Artista", pista.artista)
        filaMeta("Álbum", pista.album)
        filaMeta("Año / Pista", listOfNotNull(pista.anio?.toString(), pista.pistaNumero?.let { "Pista $it" }).joinToString(" · ").ifBlank { null })
        filaMeta("ISRC", pista.isrc)
        filaMeta("ReplayGain", pista.rgTrackGainDb?.let { String.format(Locale.US, "%.2f dB", it) })
        filaMeta("Codificador", pista.encoder)
        filaMeta("MD5 audio", pista.md5Audio?.take(16)?.plus("…"))
        cont.addView(mCard, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })

        // Letra incrustada (estado vacío honesto si falta)
        val lCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = tarjeta(col(R.color.mar_superficie), radioDp = 18)
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        lCard.addView(TextView(this).apply {
            text = "Letra incrustada"
            textSize = 15.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(col(R.color.mar_texto))
            setPadding(0, 0, 0, dp(6))
        })
        val letraValida = pista.letraIncrustada?.trim()?.takeIf { it.isNotBlank() && !it.equals("null", ignoreCase = true) }
        lCard.addView(TextView(this).apply {
            text = letraValida ?: "Este archivo no trae letra incrustada. SOP Open no inventa ni descarga letras aquí."
            textSize = 13.5f
            setTextColor(col(if (letraValida == null) R.color.mar_texto_suave else R.color.mar_texto))
            setLineSpacing(dp(3).toFloat(), 1f)
            maxLines = 40
            ellipsize = TextUtils.TruncateAt.END
        })
        cont.addView(lCard, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })

        // Quitar de la biblioteca (sin borrar archivo del teléfono)
        cont.addView(botonSecundario("Quitar de la biblioteca", R.drawable.ic_op_x) {
            DialogoCasa(this)
                .setTitle("Quitar de SOP Open")
                .setMessage("La pista sale de la biblioteca. Tu archivo original no se borra ni se modifica.")
                .setPositiveButton("Quitar") { _, _ ->
                    ejecutarEnFondo("Quitando…") {
                        ProveedorFlacLocalLab.quitarPista(this, pista.id)
                        pistasCache = ProveedorFlacLocalLab.listar(this)
                        ui.post {
                            if (!isFinishing && !isDestroyed) {
                                pantallaActual = PANTALLA_BIBLIOTECA
                                pintar()
                            }
                        }
                        "Pista quitada de la biblioteca."
                    }
                }
                .setNegativeButton("Cancelar", null)
                .show()
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(14) })

        val svDet = ScrollView(this).apply {
            isFillViewport = true
            clipToPadding = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(cont)
        }
        vistaScrollActiva = svDet
        basePaddingBottomPx = dp(12)
        dockFlotante.acoplarScrollView(svDet)
        raizCol.addView(svDet, LinearLayout.LayoutParams(-1, 0, 1f))
        return raizCol
    }

    // ---------- Pantalla 4: Sistema y laboratorio de arquitectura ----------

    private fun construirSistema(): View {
        val pres = presupuestoLab()
        val est = monitorRendimiento.estadoActual
        val raizCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        raizCol.addView(cabecera("Sistema", "Datos de esta instalación") {
            pantallaActual = PANTALLA_ENTRADA
            dockFlotante.expandir()
            pintar()
        })

        val cont = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(6), dp(16), dp(24))
        }

        val pCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = tarjeta(col(R.color.mar_superficie), radioDp = 18)
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        pCard.addView(TextView(this).apply {
            text = "Rendimiento adaptativo: ${pres.nivel.etiquetaVisible}"
            textSize = 16f
            setTypeface(null, Typeface.BOLD)
            setTextColor(col(R.color.mar_texto))
        })
        listOf(
            "RAM total: ${est.ramTotalMb} MB · Heap máx: ${est.heapMaxMb} MB · Android API ${est.sdkInt}",
            "Ahorro de energía: ${if (est.ahorroEnergia) "Activo" else "No"} · Nivel térmico: ${est.nivelTermico}",
            if (pres.nivel == NivelRendimiento.AHORRO || pres.nivel == NivelRendimiento.TV) {
                "Cristal en dock: placas claras sólidas (sin blur ni sombras)"
            } else {
                "Cristal en dock: placas claras sólidas (sin traspaso de texto) · blur opcional en capas traseras"
            },
            "Imágenes: hasta ${pres.ladoMaxImagenPx} px · ${if (pres.usarRgb565) "RGB_565" else "ARGB_8888"} · caché ${(pres.topeCacheImagenesBytes / (1024 * 1024))} MB",
            "Hilos de imagen: ${pres.hilosImagen} · red máx ${pres.maxPeticionesImagen} (${pres.maxPeticionesPorHost}/host) · disco 64 MB",
            "Energía audio: local = WAKE_MODE_LOCAL · red = WAKE_MODE_NETWORK"
        ).forEach { linea ->
            pCard.addView(TextView(this).apply {
                text = linea
                textSize = 13f
                setTextColor(col(R.color.mar_texto_suave))
                setPadding(0, dp(4), 0, 0)
            })
        }
        pCard.addView(
            botonSecundario(
                if (forzarAhorroLab) "Volver a modo automático" else "Probar modo Ahorro (solo LAB)",
                R.drawable.ic_op_rendimiento
            ) {
                forzarAhorroLab = !forzarAhorroLab
                getSharedPreferences(PREFS_LAB_ARQ, MODE_PRIVATE).edit()
                    .putBoolean("forzar_ahorro", forzarAhorroLab)
                    .apply()
                val nuevo = presupuestoLab()
                cargadorImagenes.aplicarPresupuesto(nuevo)
                dockFlotante.aplicarPresupuesto(nuevo)
                pintar()
            },
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) }
        )
        cont.addView(pCard)

        val mCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = tarjeta(col(R.color.mar_superficie), radioDp = 18)
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        mCard.addView(TextView(this).apply {
            text = "Modo 2 en 1: Video / Solo Música"
            textSize = 16f
            setTypeface(null, Typeface.BOLD)
            setTextColor(col(R.color.mar_texto))
        })
        val pActiva = pistaParaDock()
        val plan = ModoDosEnUnoControl.planificarCambio(
            itemId = pActiva?.id ?: "demo",
            objetivo = modoDosEnUnoActual,
            posicionActualMs = 0L,
            tienePistaVideo = false,
            esSoloLocal = true
        )
        mCard.addView(TextView(this).apply {
            val textoPlan = "Estado elegido: ${if (modoDosEnUnoActual == ModoVistaDosEnUno.VIDEO) "Video" else "Solo Música"}\n" +
                "Pista de video: ${if (plan.desactivarPistaVideo) "desactivada (sin gasto extra)" else "activa"}\n" +
                "Techo en datos móviles: ${ModoDosEnUnoControl.techoAlturaRed(true, pres.nivel)}p · Wi-Fi: ${ModoDosEnUnoControl.techoAlturaRed(false, pres.nivel)}p\n" +
                "Preferencias manuales guardadas: ${prefsModoManual.tamano()} / 500" +
                ((ultimoAvisoModoSistema ?: plan.avisoUsuario)?.let { "\n$it" }.orEmpty())
            text = textoPlan
            textSize = 13f
            setTextColor(col(R.color.mar_texto_suave))
            setLineSpacing(dp(2).toFloat(), 1f)
            setPadding(0, dp(6), 0, dp(10))
        })
        val filaModo = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        filaModo.addView(botonSecundario("Solo Música", R.drawable.ic_nav_musica) {
            ultimoAvisoModoSistema = reproductorPlus.aplicarModoDosEnUno(ModoVistaDosEnUno.SOLO_MUSICA)
            pActiva?.id?.let { prefsModoManual.fijar(it, PreferenciaManualModo.FORZAR_MUSICA) }
            pintar()
        }, LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginEnd = dp(8) })
        filaModo.addView(botonSecundario("Video", R.drawable.ic_op_video) {
            ultimoAvisoModoSistema = reproductorPlus.aplicarModoDosEnUno(ModoVistaDosEnUno.VIDEO)
            pActiva?.id?.let { prefsModoManual.fijar(it, PreferenciaManualModo.FORZAR_VIDEO) }
            pintar()
        }, LinearLayout.LayoutParams(0, dp(48), 1f))
        mCard.addView(filaModo)
        cont.addView(mCard, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })

        val modoLab = app.seaofproblems.LabRutasClientes.modoActivo(this)
        val nVisitors = app.seaofproblems.LabRutasClientes.cantidadVisitorsGuardados(this)
        val rCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = tarjeta(col(R.color.mar_superficie), radioDp = 18)
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        rCard.addView(TextView(this).apply {
            text = "Laboratorio rutas 403"
            textSize = 16f
            setTypeface(null, Typeface.BOLD)
            setTextColor(col(R.color.mar_texto))
        })
        rCard.addView(TextView(this).apply {
            text = "Modo activo: ${modoLab.etiqueta}\n" +
                "visitantes aislados guardados: $nVisitors · TTL 30 días\n" +
                "Última prueba: ${app.seaofproblems.LabRutasClientes.ultimoResumen}\n" +
                "Experimental: no promete eliminar el 403. TV_SIMPLY solo se usa con PoToken válido."
            textSize = 12.5f
            setTextColor(col(R.color.mar_texto_suave))
            setLineSpacing(dp(2).toFloat(), 1f)
            setPadding(0, dp(6), 0, dp(10))
        })
        val modos = listOf(
            listOf(
                app.seaofproblems.LabRutasClientes.ModoLab.PRINCIPAL_VISIONOS,
                app.seaofproblems.LabRutasClientes.ModoLab.OFF,
                app.seaofproblems.LabRutasClientes.ModoLab.AUTO
            ),
            listOf(
                app.seaofproblems.LabRutasClientes.ModoLab.SOLO_VISIONOS_1_02,
                app.seaofproblems.LabRutasClientes.ModoLab.SOLO_TV_DASH,
                app.seaofproblems.LabRutasClientes.ModoLab.SOLO_TV_SABR
            ),
            listOf(
                app.seaofproblems.LabRutasClientes.ModoLab.SOLO_ANDROID_VR_DASH
            )
        )
        for (filaModos in modos) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
            }
            filaModos.forEachIndexed { idx, m ->
                val sel = m == modoLab
                val b = TextView(this).apply {
                    text = m.etiqueta
                    textSize = 12.5f
                    gravity = Gravity.CENTER
                    setTypeface(null, if (sel) Typeface.BOLD else Typeface.NORMAL)
                    setTextColor(col(if (sel) R.color.mar_acento else R.color.mar_texto))
                    background = pildora(
                        col(if (sel) R.color.pastel_menta else R.color.mar_fondo),
                        col(if (sel) R.color.mar_acento else R.color.mar_borde),
                        radioDp = 12
                    )
                    minimumHeight = dp(48)
                    setPadding(dp(6), dp(6), dp(6), dp(6))
                    setOnClickListener {
                        app.seaofproblems.LabRutasClientes.guardarModo(this@SopPlusActivity, m)
                        pintar()
                    }
                }
                row.addView(b, LinearLayout.LayoutParams(0, dp(48), 1f).apply {
                    if (idx < filaModos.lastIndex) marginEnd = dp(6)
                })
            }
            rCard.addView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
        }
        rCard.addView(botonSecundario("Rotar visitorData", R.drawable.ic_op_rendimiento) {
            app.seaofproblems.LabRutasClientes.rotarTodosVisitors(this)
            estadoBanner = "visitorData rotado para todos los clientes."
            pintar()
        }, LinearLayout.LayoutParams(-1, -2))
        cont.addView(rCard, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })

        val swrRes = swrPortada.leer("lab")
        val sCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = tarjeta(col(R.color.pastel_menta), radioDp = 18)
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        sCard.addView(TextView(this).apply {
            text = "Arranque y caché local"
            textSize = 15.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(col(R.color.mar_texto))
        })
        sCard.addView(TextView(this).apply {
            text = "Instantánea SWR: ${swrRes.estado.name} · gen ${swrPortada.almacen.generacionActual()}\n" +
                "Servicio de audio enlazado al explorar: ${if (enlacePerezoso.enlazado) "Sí" else "No (perezoso)"}\n" +
                "Dock flotante: botones ≥ 48 dp, franja de resguardo 8 dp y piso 15 dp."
            textSize = 13f
            setTextColor(col(R.color.mar_texto))
            setLineSpacing(dp(2).toFloat(), 1f)
            setPadding(0, dp(6), 0, dp(10))
        })
        sCard.addView(botonSecundario("Limpiar instantánea SWR", R.drawable.ic_op_x) {
            swrPortada.borrar()
            bannerDesdeSwr = false
            estadoBanner = "Instantánea SWR borrada."
            pintar()
        }, LinearLayout.LayoutParams(-1, -2))
        cont.addView(sCard, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })

        val svSis = ScrollView(this).apply {
            isFillViewport = true
            clipToPadding = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(cont)
        }
        vistaScrollActiva = svSis
        basePaddingBottomPx = dp(12)
        dockFlotante.acoplarScrollView(svSis)
        raizCol.addView(svSis, LinearLayout.LayoutParams(-1, 0, 1f))
        return raizCol
    }

    // ---------- Helpers UI y reproducción ----------

    private fun avisoLinea(texto: String, cargando: Boolean): View = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = pildora(col(R.color.pastel_crema), col(R.color.mar_borde), radioDp = 12)
        setPadding(dp(12), dp(8), dp(12), dp(8))
        if (cargando) {
            addView(ProgressBar(context).apply { isIndeterminate = true }, LinearLayout.LayoutParams(dp(18), dp(18)).apply { marginEnd = dp(10) })
        }
        addView(TextView(context).apply {
            text = texto
            textSize = 13f
            setTextColor(col(R.color.mar_texto))
        }, LinearLayout.LayoutParams(0, -2, 1f))
    }

    private fun estiloEstado(v: VeredictoAutenticidad, cal: CalidadAudioOption?): Triple<String, Int, Int> {
        val srTxt = cal?.frecuenciaHz?.let { AnalizadorFlacLab.formatearFrecuencia(it) }
        val bitsTxt = cal?.bitsPorMuestra?.let { "${it}b" }
        val spec = listOfNotNull(bitsTxt, srTxt).joinToString("/")
        return when (v.estado) {
            EstadoAutenticidad.VERIFICADO_HIRES -> Triple("${cal?.codec ?: "Audio"} · entrada${if (spec.isNotBlank()) " · $spec" else ""}", Color.parseColor("#DBF5F0"), Color.parseColor("#0E5448"))
            EstadoAutenticidad.VERIFICADO_LOSSLESS -> Triple("${cal?.codec ?: "FLAC"}${if (spec.isNotBlank()) " · $spec" else ""}", Color.parseColor("#E6EAFE"), Color.parseColor("#135AB8"))
            EstadoAutenticidad.VERIFICADO_CON_PERDIDA -> Triple("${cal?.codec ?: "Con pérdida"} · con pérdida", Color.parseColor("#FFF2D8"), Color.parseColor("#754B00"))
            EstadoAutenticidad.POSIBLE_TRANSCODIFICADO -> Triple("Aviso · revisar espectro", Color.parseColor("#FFE7DB"), Color.parseColor("#8A3800"))
            EstadoAutenticidad.FALSO_CONTENEDOR -> Triple("Aviso · no es Formato FLAC", Color.parseColor("#FDE8E5"), Color.parseColor("#8A241A"))
            EstadoAutenticidad.ARCHIVO_DANADO -> Triple("Archivo dañado", Color.parseColor("#FDE8E5"), Color.parseColor("#8A241A"))
            EstadoAutenticidad.NO_VERIFICADO -> Triple("Sin verificar", col(R.color.mar_borde), col(R.color.mar_texto_suave))
        }
    }

    private fun aplicarTinteSuave(vista: View, bmp: Bitmap) {
        hiloFondo.execute {
            val dominante = try {
                val n = 12
                val px = IntArray(n * n) { i ->
                    bmp.getPixel((2 * (i % n) + 1) * bmp.width / (2 * n), (2 * (i / n) + 1) * bmp.height / (2 * n))
                }
                ColorAmbienteCasa.dominanteConGuardaNeutra(px)
            } catch (_: Throwable) { null } ?: return@execute
            val base = col(R.color.mar_superficie)
            val tintado = ColorUtils.blendARGB(base, dominante, 0.14f)
            ui.post {
                if (!isFinishing && !isDestroyed) {
                    vista.background = GradientDrawable(
                        GradientDrawable.Orientation.TOP_BOTTOM,
                        intArrayOf(tintado, base)
                    ).apply {
                        cornerRadius = dp(24).toFloat()
                        setStroke(maxOf(1, dp(1)), col(R.color.mar_borde))
                    }
                }
            }
        }
    }

    private fun reproducirEnSop(
        pista: PistaAudioFuente,
        cola: List<PistaAudioFuente>,
        origenRect: RectSimple? = null,
        bitmapOrigen: Bitmap? = null
    ) {
        if (pista.calidadPrincipal()?.verificada != true || pista.veredicto.estado == EstadoAutenticidad.ARCHIVO_DANADO) {
            Toast.makeText(this, "Este archivo no es un audio válido y no se puede reproducir.", Toast.LENGTH_LONG).show()
            return
        }
        pistaActivaDockId = pista.id
        abrirEnReproductorPrincipal(pista, cola)
    }

    private fun abrirEnReproductorPrincipal(pista: PistaAudioFuente, cola: List<PistaAudioFuente>) {
        if (pista.calidadPrincipal()?.verificada != true || pista.veredicto.estado == EstadoAutenticidad.ARCHIVO_DANADO) {
            Toast.makeText(this, "Este archivo no es un audio válido y no se puede reproducir.", Toast.LENGTH_LONG).show()
            return
        }
        pistaActivaDockId = pista.id
        enlacePerezoso.solicitarEnlace {}
        val filtrada = cola.filter { it.calidadPrincipal()?.verificada == true && it.veredicto.estado != EstadoAutenticidad.ARCHIVO_DANADO }.ifEmpty { listOf(pista) }
        ColaLabBus.publicar(pista, filtrada) { ProveedorFlacLocalLab.convertirAItemLista(it) }
        val intent = Intent(this, MainActivity::class.java).apply {
            action = ACTION_SOP_PLUS_REPRODUCIR
            addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        startActivity(intent)
    }

    private fun abrirEcualizadorSop() {
        val intent = Intent(this, MainActivity::class.java).apply {
            action = ACTION_SOP_PLUS_ECUALIZADOR
            addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        startActivity(intent)
    }
}
