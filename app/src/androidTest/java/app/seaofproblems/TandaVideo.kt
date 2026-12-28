package app.seaofproblems

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Test
import android.os.SystemClock
import android.util.Log
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import app.seaofproblems.data.Http

/** Prueba explícita con -e casos id:altura,... Sin pantalla, historial ni cambios del volumen del sistema. */
class TandaVideo {
    @Test fun reproducir() {
        val argumentos = InstrumentationRegistry.getArguments().getString("casos") ?: return
        val casos = argumentos.split(",").take(30)
        val instrumento = InstrumentationRegistry.getInstrumentation()
        val ctx = instrumento.targetContext
        lateinit var player: ExoPlayer
        val salida = android.media.ImageReader.newInstance(640, 360, android.graphics.ImageFormat.PRIVATE, 3)
        instrumento.runOnMainSync {
            salida.setOnImageAvailableListener({ it.acquireLatestImage()?.close() }, null)
            player = ExoPlayer.Builder(ctx).setMediaSourceFactory(Http.fabricaMedios(ctx)).build()
            player.volume = 0f
            player.setVideoSurface(salida.surface)
        }
        try {
            for ((i, caso) in casos.withIndex()) {
                val id = caso.substringBefore(":")
                val techo = caso.substringAfter(":").toInt()
                val ruta = RelevoVideo(id, probarMovil = true)
                val inicio = SystemClock.elapsedRealtime()
                Log.i("SopTanda", "caso=$i techo=$techo")
                try {
                    var res = ruta.abrir(ctx, techo, 0, { true }, {})
                    var pos = 0L
                    var alto = 0
                    var cuadros = 0
                    var fin = false
                    var causa = "plazo"
                    while (res.ok && !fin && SystemClock.elapsedRealtime()-inicio < 240000) {
                        ruta.activar()
                        val item = MediaItem.Builder().setUri(requireNotNull(res.uri)).setMimeType(res.mimeType).build()
                        Log.i("SopTanda", "caso=$i ruta=${ruta.paso} desde=$pos")
                        instrumento.runOnMainSync {
                            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                                .setMaxVideoSize(Int.MAX_VALUE, techo).setForceHighestSupportedBitrate(true)
                                .setPreferredAudioLanguage("es").build()
                            player.setMediaItem(item, pos)
                            player.prepare()
                            player.play()
                        }
                        var error = false
                        var caducada = false
                        val limite = SystemClock.elapsedRealtime()+180000
                        while (!fin && !error && SystemClock.elapsedRealtime()<limite) {
                            Thread.sleep(1000)
                            instrumento.runOnMainSync {
                                pos = player.currentPosition
                                alto = player.videoFormat?.height ?: alto
                                cuadros = player.videoDecoderCounters?.renderedOutputBufferCount ?: cuadros
                                if (pos >= 125000 || player.playbackState == Player.STATE_ENDED) {
                                    fin = true
                                    causa = if (pos >= 125000) "objetivo" else "fin"
                                }
                                player.playerError?.let {
                                    error = true
                                    caducada = FalloFuente.clase(it) == FalloFuente.URL_CADUCADA
                                    causa = "error_${it.errorCode}_${FalloFuente.httpDe(it)}"
                                    Log.i("SopTanda", "caso=$i pos=$pos $causa")
                                }
                            }
                        }
                        if (!error) break
                        res = ruta.siguiente(ctx, techo, 0, caducada, { true }, {}) ?: break
                    }
                    Log.i("SopTanda", "resultado=$i pos=$pos alto=$alto cuadros=$cuadros causa=${if(res.ok) causa else res.status} ruta=${ruta.paso}")
                    if (i == 0) {
                        instrumento.runOnMainSync { player.pause() }
                        Log.i("SopTanda", "pausa")
                        Thread.sleep(15000)
                    }
                } catch (e: Exception) { Log.i("SopTanda", "resultado=$i fallo=${e.javaClass.simpleName}") }
                finally { instrumento.runOnMainSync { player.stop(); player.clearMediaItems() } }
            }
        } finally {
            instrumento.runOnMainSync { player.release(); salida.close() }

        }
    }
}
