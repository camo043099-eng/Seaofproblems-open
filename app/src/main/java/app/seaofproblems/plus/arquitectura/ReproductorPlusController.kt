package app.seaofproblems.plus.arquitectura

import android.content.ComponentName
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import app.seaofproblems.ReproductorService
import app.seaofproblems.plus.AnalizadorFlacLab
import app.seaofproblems.plus.ColaLabBus
import app.seaofproblems.plus.EstadoAutenticidad
import app.seaofproblems.plus.PistaAudioFuente
import app.seaofproblems.plus.ProveedorFlacLocalLab
import com.google.common.util.concurrent.ListenableFuture
import java.util.Locale

/** Modo de repetición de la cola local de SOP Open. */
enum class ModoRepetirPlus {
    NINGUNO,
    TODO,
    UNA
}

/** Estado observable inmutable de la reproducción real en Fish (`ReproductorService`). */
data class EstadoReproduccionPlus(
    val pistaActual: PistaAudioFuente? = null,
    val cola: List<PistaAudioFuente> = emptyList(),
    val indiceActual: Int = -1,
    val sonando: Boolean = false,
    val cargando: Boolean = false,
    val posicionMs: Long = 0L,
    val duracionMs: Long = 0L,
    val aleatorio: Boolean = false,
    val repetir: ModoRepetirPlus = ModoRepetirPlus.NINGUNO,
    val modoDosEnUno: ModoVistaDosEnUno = ModoVistaDosEnUno.SOLO_MUSICA,
    val avisoError: String? = null,
    val formatoEntradaTexto: String? = null
)

/** Lógica pura de cola y tiempo (100 % probable en JVM). */
object QueueHelperPlus {
    fun formatearTiempo(ms: Long): String {
        val totalSeg = (ms.coerceAtLeast(0L) / 1000L)
        val horas = totalSeg / 3600L
        val mins = (totalSeg % 3600L) / 60L
        val segs = totalSeg % 60L
        return if (horas > 0L) String.format(Locale.US, "%d:%02d:%02d", horas, mins, segs)
        else String.format(Locale.US, "%d:%02d", mins, segs)
    }

    fun indiceSalto(actual: Int, delta: Int, tamano: Int, repetir: ModoRepetirPlus): Int? {
        if (tamano <= 0) return null
        val cur = actual.coerceIn(0, tamano - 1)
        val sig = cur + delta
        if (sig in 0 until tamano) return sig
        return if (repetir == ModoRepetirPlus.TODO) {
            ((sig % tamano) + tamano) % tamano
        } else null
    }

    fun fraccionProgreso(posicionMs: Long, duracionMs: Long): Float {
        if (duracionMs <= 0L) return 0f
        return (posicionMs.toFloat() / duracionMs.toFloat()).coerceIn(0f, 1f)
    }
}

/**
 * Puente propio y perezoso entre `SopPlusActivity` y Fish (`ReproductorService`) vía `MediaController`:
 *  - No enlaza mientras solo se navega (respetando [EnlaceServicioPerezoso]).
 *  - Solo actualiza el reloj de posición cada 500 ms mientras `sonando && uiVisible` (cero CPU en fondo).
 *  - Conserva la cola completa y el estado en primer/segundo plano y con pantalla apagada.
 */
@UnstableApi
class ReproductorPlusController(
    context: Context,
    private val enlacePerezoso: EnlaceServicioPerezoso,
    private val alCambiarEstado: (EstadoReproduccionPlus) -> Unit
) {
    private val appCtx = context.applicationContext
    private val ui = Handler(Looper.getMainLooper())
    private var futuro: ListenableFuture<MediaController>? = null
    private var controller: MediaController? = null
    private var uiVisible = false
    private var liberado = false
    private var accionPendiente: ((MediaController) -> Unit)? = null

    var estado: EstadoReproduccionPlus = EstadoReproduccionPlus()
        private set

    private val tickPos = object : Runnable {
        override fun run() {
            val c = controller ?: return
            if (!uiVisible || !c.isPlaying) return
            actualizarDesdeController(c)
            ui.postDelayed(this, 500L)
        }
    }

    private val listenerPlayer = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            controller?.let { actualizarDesdeController(it) }
            reprogramarTick()
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            controller?.let { actualizarDesdeController(it) }
            reprogramarTick()
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            controller?.let { actualizarDesdeController(it) }
        }

        override fun onTracksChanged(tracks: androidx.media3.common.Tracks) {
            controller?.let { actualizarDesdeController(it) }
        }

        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int
        ) {
            controller?.let { actualizarDesdeController(it) }
        }

        override fun onPlayerError(error: PlaybackException) {
            val msg = when {
                error.errorCode == PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND ->
                    "No se encontró el archivo. Puede haberse movido o quitado."
                error.errorCode == PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED ->
                    "Este aparato no puede decodificar este formato de audio."
                else -> "No se pudo reproducir esta pista. Prueba con la siguiente."
            }
            estado = estado.copy(sonando = false, cargando = false, avisoError = msg)
            alCambiarEstado(estado)
            detenerTick()
        }
    }

    fun alEntrarPrimerPlano() {
        uiVisible = true
        // Si Fish ya está sonando en segundo plano, enlazar para mostrar el estado real en el dock
        if (controller == null && ReproductorService.audioFormatActual() != null) {
            asegurarConexion {}
        } else {
            controller?.let { actualizarDesdeController(it) }
            reprogramarTick()
        }
    }

    fun alSalirPrimerPlano() {
        uiVisible = false
        detenerTick()
    }

    fun asegurarConexion(alListo: (MediaController) -> Unit) {
        controller?.let {
            alListo(it)
            return
        }
        accionPendiente = alListo
        if (!enlacePerezoso.solicitarEnlace { iniciarEnlace() }) {
            // Ya hay un enlace en curso; accionPendiente se ejecutará al completar.
        }
    }

    private fun iniciarEnlace() {
        try {
            val token = SessionToken(appCtx, ComponentName(appCtx, ReproductorService::class.java))
            val f = MediaController.Builder(appCtx, token).buildAsync()
            futuro = f
            f.addListener({
                if (liberado || futuro !== f) return@addListener
                val c = try { f.get() } catch (_: Throwable) { null }
                if (c == null) {
                    enlacePerezoso.marcarDesenlazado()
                    estado = estado.copy(avisoError = "No se pudo conectar con el motor de audio.")
                    alCambiarEstado(estado)
                    return@addListener
                }
                controller = c
                c.addListener(listenerPlayer)
                actualizarDesdeController(c)
                val pend = accionPendiente
                accionPendiente = null
                pend?.invoke(c)
                reprogramarTick()
            }, ContextCompat.getMainExecutor(appCtx))
        } catch (_: Throwable) {
            enlacePerezoso.marcarDesenlazado()
        }
    }

    fun reproducirCola(pista: PistaAudioFuente, colaCompleta: List<PistaAudioFuente>) {
        val validas = colaCompleta.filter {
            it.calidadPrincipal()?.verificada == true && it.veredicto.estado != EstadoAutenticidad.ARCHIVO_DANADO
        }.ifEmpty { listOf(pista) }
        val idx = validas.indexOfFirst { it.id == pista.id }.coerceAtLeast(0)
        // Actualiza también ColaLabBus para que cualquier consulta del laboratorio conozca metadatos reales
        ColaLabBus.publicar(validas[idx], validas) { ProveedorFlacLocalLab.convertirAItemLista(it) }
        estado = estado.copy(
            pistaActual = validas[idx],
            cola = validas,
            indiceActual = idx,
            cargando = true,
            avisoError = null,
            posicionMs = 0L,
            duracionMs = validas[idx].duracionMs ?: 0L
        )
        alCambiarEstado(estado)
        asegurarConexion { c ->
            val items = validas.map { construirMediaItem(it) }
            c.shuffleModeEnabled = estado.aleatorio
            c.repeatMode = when (estado.repetir) {
                ModoRepetirPlus.NINGUNO -> Player.REPEAT_MODE_OFF
                ModoRepetirPlus.TODO -> Player.REPEAT_MODE_ALL
                ModoRepetirPlus.UNA -> Player.REPEAT_MODE_ONE
            }
            c.setMediaItems(items, idx, 0L)
            c.prepare()
            c.play()
        }
    }

    fun playPause() {
        val c = controller
        if (c == null || c.mediaItemCount == 0) {
            val p = estado.pistaActual ?: return
            reproducirCola(p, estado.cola.ifEmpty { listOf(p) })
            return
        }
        if (c.isPlaying) c.pause() else c.play()
    }

    fun siguiente() {
        val c = controller
        if (c != null && c.mediaItemCount > 0) {
            if (c.hasNextMediaItem()) {
                c.seekToNextMediaItem()
                c.play()
            } else if (estado.cola.isNotEmpty()) {
                val dest = QueueHelperPlus.indiceSalto(estado.indiceActual, +1, estado.cola.size, estado.repetir)
                if (dest != null) reproducirCola(estado.cola[dest], estado.cola)
            }
            return
        }
        val dest = QueueHelperPlus.indiceSalto(estado.indiceActual, +1, estado.cola.size, estado.repetir) ?: return
        val next = estado.cola[dest]
        estado = estado.copy(pistaActual = next, indiceActual = dest, posicionMs = 0L, duracionMs = next.duracionMs ?: 0L)
        alCambiarEstado(estado)
    }

    fun anterior() {
        val c = controller
        if (c != null && c.mediaItemCount > 0) {
            if (c.currentPosition > 4_000L && !c.hasPreviousMediaItem()) {
                c.seekTo(0L)
            } else if (c.hasPreviousMediaItem()) {
                c.seekToPreviousMediaItem()
                c.play()
            } else {
                c.seekTo(0L)
            }
            return
        }
        val dest = QueueHelperPlus.indiceSalto(estado.indiceActual, -1, estado.cola.size, estado.repetir) ?: return
        val prev = estado.cola[dest]
        estado = estado.copy(pistaActual = prev, indiceActual = dest, posicionMs = 0L, duracionMs = prev.duracionMs ?: 0L)
        alCambiarEstado(estado)
    }

    fun saltarAIndice(idx: Int) {
        if (idx !in estado.cola.indices) return
        val c = controller
        if (c != null && idx < c.mediaItemCount) {
            c.seekTo(idx, 0L)
            c.play()
        } else {
            reproducirCola(estado.cola[idx], estado.cola)
        }
    }

    fun tieneColaEnMotor(): Boolean = (controller?.mediaItemCount ?: 0) > 0

    fun limpiarAviso() {
        if (estado.avisoError != null) {
            estado = estado.copy(avisoError = null)
            alCambiarEstado(estado)
        }
    }

    fun irAPosicion(ms: Long) {
        val dur = estado.duracionMs.coerceAtLeast(0L)
        val destino = if (dur > 0L) ms.coerceIn(0L, dur) else ms.coerceAtLeast(0L)
        controller?.seekTo(destino)
        estado = estado.copy(posicionMs = destino)
        alCambiarEstado(estado)
    }

    fun alternarAleatorio() {
        val nuevo = !estado.aleatorio
        controller?.shuffleModeEnabled = nuevo
        estado = estado.copy(aleatorio = nuevo)
        alCambiarEstado(estado)
    }

    fun ciclarRepetir() {
        val nuevo = when (estado.repetir) {
            ModoRepetirPlus.NINGUNO -> ModoRepetirPlus.TODO
            ModoRepetirPlus.TODO -> ModoRepetirPlus.UNA
            ModoRepetirPlus.UNA -> ModoRepetirPlus.NINGUNO
        }
        controller?.repeatMode = when (nuevo) {
            ModoRepetirPlus.NINGUNO -> Player.REPEAT_MODE_OFF
            ModoRepetirPlus.TODO -> Player.REPEAT_MODE_ALL
            ModoRepetirPlus.UNA -> Player.REPEAT_MODE_ONE
        }
        estado = estado.copy(repetir = nuevo)
        alCambiarEstado(estado)
    }

    fun aplicarModoDosEnUno(objetivo: ModoVistaDosEnUno): String? {
        val pista = estado.pistaActual
        val plan = ModoDosEnUnoControl.planificarCambio(
            itemId = pista?.id ?: "lab",
            objetivo = objetivo,
            posicionActualMs = controller?.currentPosition ?: estado.posicionMs,
            tienePistaVideo = false,
            esSoloLocal = true
        )
        controller?.let { ModoDosEnUnoControl.aplicarEnReproductor(it, plan) }
        estado = estado.copy(modoDosEnUno = plan.modoFinal)
        alCambiarEstado(estado)
        return plan.avisoUsuario
    }

    fun prepararVistaSinReproducir(pista: PistaAudioFuente, cola: List<PistaAudioFuente>) {
        if (estado.sonando && estado.pistaActual != null) return
        val idx = cola.indexOfFirst { it.id == pista.id }.coerceAtLeast(0)
        estado = estado.copy(
            pistaActual = pista,
            cola = cola,
            indiceActual = idx,
            duracionMs = pista.duracionMs ?: 0L
        )
        alCambiarEstado(estado)
    }

    private fun construirMediaItem(p: PistaAudioFuente): MediaItem {
        val extras = Bundle().apply {
            putBoolean("esMusica", true)
            putBoolean("esLocal", true)
            putString("sopPlusId", p.id)
        }
        val meta = MediaMetadata.Builder()
            .setTitle(p.tituloVisible())
            .setArtist(p.artistaVisible())
            .setAlbumTitle(p.album.orEmpty())
            .apply {
                p.caratulaUri?.takeIf { it.isNotBlank() }?.let { setArtworkUri(Uri.parse(it)) }
            }
            .setExtras(extras)
            .build()
        return MediaItem.Builder()
            .setUri(Uri.parse(p.uri))
            .setMediaId(p.uri)
            .setMediaMetadata(meta)
            .build()
    }

    private fun actualizarDesdeController(c: MediaController) {
        val mediaId = c.currentMediaItem?.mediaId
        val pista = estado.cola.firstOrNull { it.uri == mediaId }
            ?: mediaId?.let { ColaLabBus.pistaPorUri(it) }
            ?: estado.pistaActual
        val idx = if (pista != null) estado.cola.indexOfFirst { it.id == pista.id }.takeIf { it >= 0 } ?: c.currentMediaItemIndex else c.currentMediaItemIndex
        val dur = c.duration.takeIf { it > 0L } ?: pista?.duracionMs ?: estado.duracionMs
        val pos = c.currentPosition.coerceAtLeast(0L)
        val af = ReproductorService.audioFormatActual()
        val entradaTxt = af?.let {
            val sr = if (it.sampleRate > 0) AnalizadorFlacLab.formatearFrecuencia(it.sampleRate) else "—"
            "Entrada del motor: ${it.sampleMimeType ?: "audio"} · $sr · Salida sin confirmar"
        }
        estado = estado.copy(
            pistaActual = pista,
            indiceActual = idx,
            sonando = c.isPlaying,
            cargando = c.playbackState == Player.STATE_BUFFERING,
            posicionMs = pos,
            duracionMs = dur,
            formatoEntradaTexto = entradaTxt,
            avisoError = if (c.isPlaying) null else estado.avisoError
        )
        alCambiarEstado(estado)
    }

    private fun reprogramarTick() {
        ui.removeCallbacks(tickPos)
        if (uiVisible && controller?.isPlaying == true) {
            ui.postDelayed(tickPos, 500L)
        }
    }

    private fun detenerTick() {
        ui.removeCallbacks(tickPos)
    }

    fun liberar() {
        liberado = true
        uiVisible = false
        detenerTick()
        accionPendiente = null
        controller?.removeListener(listenerPlayer)
        futuro?.let { try { MediaController.releaseFuture(it) } catch (_: Throwable) {} }
        controller = null
        futuro = null
        enlacePerezoso.marcarDesenlazado()
    }
}
