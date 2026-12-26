package app.seaofproblems

import android.content.ComponentName
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.media3.ui.PlayerView
import com.google.common.util.concurrent.ListenableFuture

/**
 * Pieza M, vista previa en las listas de Música: con el foco quieto ~2 s sobre una canción de una lista, álbum o mix,
 * SOP reproduce el video seleccionado de fondo (o solo audio si no hay video compatible), con su indicador sobre la miniatura.
 * OK la abre desde ese punto; al salir de la lista o abrir el reproductor suelta la superficie de inmediato.
 */
@androidx.annotation.OptIn(markerClass = [UnstableApi::class])
class TvPrevia(
    private val ctx: Context,
    private val vista: PlayerView?,
    private val alSonar: (String) -> Unit,
    private val alVideo: (Boolean) -> Unit,
    private val alParar: () -> Unit
) {
    private val app = ctx.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private var futuro: ListenableFuture<MediaController>? = null
    private var ctl: MediaController? = null
    private var pedido = 0
    private var cola: List<String> = emptyList()
    var idSonando: String? = null
        private set
    private var avisado = false
    private var conVideoActual = false
    private var k = 0L
    private var desde = 0L

    private val escucha = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            val id = idSonando ?: return
            if (isPlaying && !avisado) {
                avisado = true
                VigiaTvNueva.alReproductor(k, mapOf("listoMs" to (SystemClock.elapsedRealtime() - desde)))
                alSonar(id)
            }
        }
        override fun onRenderedFirstFrame() {
            if (idSonando != null && conVideoActual) alVideo(true)
        }
        override fun onPlaybackStateChanged(state: Int) {
            if (state == Player.STATE_ENDED && idSonando != null) siguiente()
        }
        override fun onPlayerError(error: PlaybackException) {
            if (idSonando == null) return
            VigiaTvNueva.alReproductor(k, mapOf("error" to error.errorCodeName))
            siguiente()
        }
    }

    fun poner(id: String, titulo: String, siguientes: List<String>) {
        if (!activa(app)) return
        if (id == idSonando) return
        cola = siguientes
        sonar(id, titulo)
    }

    fun segundosDe(id: String): Int {
        val c = ctl ?: return 0
        if (id != idSonando || c.currentMediaItem?.mediaId != TvFlujo.urlVideo(id)) return 0
        return (c.currentPosition / 1000L).toInt().coerceAtLeast(0)
    }

    fun parar() {
        pedido++
        val habia = idSonando != null
        idSonando = null
        conVideoActual = false
        cola = emptyList()
        futuro?.cancel(false); futuro = null
        vista?.player = null
        alVideo(false)
        ctl?.let { c ->
            c.removeListener(escucha)
            try { c.stop(); c.clearMediaItems() } catch (_: Throwable) { }
            try { c.release() } catch (_: Throwable) { }
        }
        ctl = null
        if (habia) alParar()
    }

    private fun siguiente() {
        val proxima = cola.firstOrNull()
        if (proxima == null) { parar(); return }
        cola = cola.drop(1)
        sonar(proxima, "")
    }

    private fun sonar(id: String, titulo: String) {
        val n = ++pedido
        idSonando = id
        avisado = false
        conVideoActual = false
        alVideo(false)
        k = System.currentTimeMillis()
        desde = SystemClock.elapsedRealtime()
        VigiaTvNueva.alReproduccion(k, "vista previa", titulo, id)
        conectar { c ->
            Thread({
                val r = try { TvFlujo.videoPrevia(app, id, titulo) } catch (e: Throwable) {
                    VigiaTvNueva.alReproductor(k, mapOf("error" to (e.message ?: e.javaClass.simpleName).take(80)))
                    null
                }
                main.post {
                    if (n != pedido || ctl !== c) return@post
                    if (r == null) { siguiente(); return@post }
                    conVideoActual = r.third
                    vista?.player = if (r.third) ReproductorSeguro.paraVista(c) else null
                    VigiaTvNueva.alReproductor(k, mapOf("ruta" to if (r.third) "video fondo" else "solo audio"))
                    if (titulo.isBlank()) VigiaTvNueva.alReproductor(k, mapOf("titulo" to r.second.titulo))
                    c.setMediaItem(r.first)
                    c.prepare()
                    c.play()
                }
            }, "tv-previa").start()
        }
    }

    private fun conectar(listo: (MediaController) -> Unit) {
        ctl?.let { listo(it); return }
        if (futuro != null) {
            val f = futuro ?: return
            f.addListener({ ctl?.let(listo) }, ContextCompat.getMainExecutor(app))
            return
        }
        val f = MediaController.Builder(app, SessionToken(app, ComponentName(app, ReproductorService::class.java))).buildAsync()
        futuro = f
        f.addListener({
            if (futuro !== f) { try { f.get().release() } catch (_: Throwable) { }; return@addListener }
            val c = try { f.get() } catch (_: Throwable) { null }
            futuro = null
            if (c == null) { idSonando = null; return@addListener }
            ctl = c
            c.stop(); c.clearMediaItems()
            c.repeatMode = Player.REPEAT_MODE_OFF; c.shuffleModeEnabled = false; c.volume = 1f
            c.playbackParameters = PlaybackParameters.DEFAULT
            c.addListener(escucha)
            listo(c)
        }, ContextCompat.getMainExecutor(app))
    }

    companion object {
        const val PREF = "vista_previa_listas"
        fun activa(ctx: Context) = TvFlujo.prefsPerfil(ctx, "ajustes").getBoolean(PREF, true)
    }
}
