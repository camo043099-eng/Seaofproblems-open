package app.seaofproblems

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Test
import androidx.media3.datasource.*
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import java.util.concurrent.atomic.AtomicBoolean
import android.os.SystemClock
import android.util.Log
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import app.seaofproblems.data.Http

/** Prueba explícita con -e casos id:altura,... Sin pantalla, historial ni cambios del volumen del sistema. */
class TandaVideo {
    @Test fun diagnosticar() {
        val id = InstrumentationRegistry.getArguments().getString("diagnostico") ?: return
        require(id.matches(Regex("[a-zA-Z0-9_-]{11}")))
        val traza = TrazaSesion()
        val instrumento = InstrumentationRegistry.getInstrumentation()
        instrumento.runOnMainSync {
            val compatible = androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.MULTI_PROFILE)
            Log.i("SopTanda", "perfilDisponible=$compatible")
            if (compatible) {
                val w = android.webkit.WebView(instrumento.targetContext)
                try {
                    androidx.webkit.WebViewCompat.setProfile(w, "sop_mweb_anonimo")
                    Log.i("SopTanda", "perfilAsignado=true")
                } finally { w.destroy() }
            }
        }
        val ok = runCatching { PoTokenPropio.parMovil(id, traza) }.isSuccess
        Log.i("SopTanda", "token=$ok pasos=${traza.resumen()}")
        check(ok)
    }

    @Test fun reproducir() {
        val argumentos = InstrumentationRegistry.getArguments().getString("casos") ?: return
        val perfil = InstrumentationRegistry.getArguments().getString("perfil") == "true"
        val cargaOpen = InstrumentationRegistry.getArguments().getString("cargaOpen") == "true"
        val casos = argumentos.split(",").take(30)
        val instrumento = InstrumentationRegistry.getInstrumentation()
        val ctx = instrumento.targetContext
        val probar = InstrumentationRegistry.getArguments().getString("rechazo") == "true"
        require(!probar || casos.size == 1)
        val cortar = AtomicBoolean()
        val lanzado = AtomicBoolean()
        val simulada = DataSource.Factory {
            val base = DefaultDataSource.Factory(ctx, androidx.media3.datasource.okhttp.OkHttpDataSource.Factory(Http.cliente)).createDataSource()
            object : DataSource by base {
                override fun open(spec: DataSpec): Long {
                    if (spec.uri.scheme == "https" && cortar.get()) {
                        lanzado.set(true)
                        Log.i("SopTanda", "403 simulado")
                        throw HttpDataSource.InvalidResponseCodeException(403, "prueba", null, emptyMap(), spec, ByteArray(0))
                    }
                    return base.open(spec)
                }
            }
        }
        lateinit var player: ExoPlayer
        val uhd = casos.any { it.endsWith(":2160") }
        val opciones = InstrumentationRegistry.getArguments()
        val medirPausa = opciones.getString("medirPausa") == "true"
        val pantalla = if (opciones.getString("visible") == "true")
            instrumento.startActivitySync(android.content.Intent(ctx, PantallaTanda::class.java)
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) as PantallaTanda else null
        var ahorro: PausaUhd? = null
        var cuadro = 0L
        val salida = if (pantalla != null) null else android.media.ImageReader.newInstance(if (uhd) 3840 else 640, if (uhd) 2160 else 360, android.graphics.ImageFormat.PRIVATE, 3)
        instrumento.runOnMainSync {
            salida?.setOnImageAvailableListener({ it.acquireLatestImage()?.close() }, null)
            player = ExoPlayer.Builder(ctx).apply {
                if (cargaOpen && !probar) setLoadControl(Http.controlCarga())
                if (probar) setLoadControl(androidx.media3.exoplayer.DefaultLoadControl.Builder()
                    .setBufferDurationsMs(3000, 6000, 1000, 2000).build())
            }.setMediaSourceFactory(if(probar) DefaultMediaSourceFactory(simulada) else Http.fabricaMedios(ctx)).build()
            if (medirPausa) ahorro = PausaUhd(player)
            if (perfil) player.addListener(object : Player.Listener {
                override fun onRenderedFirstFrame() {
                    cuadro = SystemClock.elapsedRealtime()
                    Log.i("SopPerfil", "cuadroMs=$cuadro pos=${player.currentPosition}")
                }
                override fun onPlaybackStateChanged(playbackState: Int) {
                    Log.i("SopPerfil", "estado=$playbackState pos=${player.currentPosition} buffer=${player.totalBufferedDuration}")
                }
            })
            player.volume = 0f
            if (pantalla != null) pantalla.visor.player = player else player.setVideoSurface(salida!!.surface)
        }
        try {
            for ((i, caso) in casos.withIndex()) {
                val id = caso.substringBefore(":")
                val techo = caso.substringAfter(":").toInt()
                val ruta = RelevoVideo(id, probarMovil = !probar)
                val inicio = SystemClock.elapsedRealtime()
                val cpu = android.os.Process.getElapsedCpuTime()
                var suma = 0L
                var muestras = 0
                var ocultas = 0
                var pausado = false
                Log.i("SopTanda", "caso=$i techo=$techo inicioMs=$inicio")
                try {
                    var res = ruta.abrir(ctx, techo, 0, { true }) { segundos ->
                        if (perfil) Log.i("SopPerfil", "cuenta=$segundos")
                    }
                    var pos = 0L
                    var alto = 0
                    var ancho = 0
                    var minuto = false
                    var cuadros = 0
                    var corte = -1L
                    var fin = false
                    var causa = "plazo"
                    while (res.ok && !fin && SystemClock.elapsedRealtime()-inicio < 240000) {
                        ruta.activar()
                        val item = MediaItem.Builder().setUri(requireNotNull(res.uri)).setMimeType(res.mimeType).build()
                        Log.i("SopTanda", "caso=$i ruta=${ruta.paso} desde=$pos")
                        instrumento.runOnMainSync {
                            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                                .setViewportSize(Int.MAX_VALUE, Int.MAX_VALUE, false)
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
                            if (perfil && (muestras == 0 || SystemClock.elapsedRealtime()-inicio >= muestras*10000L)) {
                                suma += android.os.Debug.getPss()
                                muestras++
                            }
                            if (medirPausa && !pausado && pos >= 30000) {
                                pausado = true
                                instrumento.runOnMainSync { player.pause() }
                                repeat(9) { j ->
                                    Thread.sleep(5000)
                                    val memoria = android.os.Debug.getPss()
                                    instrumento.runOnMainSync {
                                        Log.i("SopPerfil", "pausaS=${5*(j+1)} pssKiB=$memoria pos=${player.currentPosition} video=${player.videoFormat?.height}")
                                    }
                                }
                                val volver = SystemClock.elapsedRealtime()
                                instrumento.runOnMainSync { player.play() }
                                Thread.sleep(6000)
                                instrumento.runOnMainSync {
                                    Log.i("SopPerfil", "vueltaMs=${cuadro-volver} pos=${player.currentPosition} alto=${player.videoFormat?.height}")
                                    check(cuadro >= volver && player.currentPosition in (pos+1)..(pos+8000) && player.videoFormat?.height == 2160)
                                }
                            }
                            instrumento.runOnMainSync {
                                pos = player.currentPosition
                                if (pantalla != null && !pantalla.hasWindowFocus()) ocultas++
                                if (probar && pos >= 59000 && corte < 0) cortar.set(true)
                                if (corte > 0 && player.isPlaying && pos >= corte + 1000) {
                                    Log.i("SopTanda", "reanudado=$pos corte=$corte alto=${player.videoFormat?.height}")
                                    check(pos < corte + 5000)
                                    corte = 0
                                }
                                ancho = player.videoFormat?.width ?: ancho
                                alto = player.videoFormat?.height ?: alto
                                cuadros = player.videoDecoderCounters?.renderedOutputBufferCount ?: cuadros
                                if (!minuto && pos >= 61000) {
                                    minuto = true
                                    Log.i("SopTanda", "minuto=$i pos=$pos video=${ancho}x$alto cuadros=$cuadros ruta=${ruta.paso}")
                                }
                                if (pos >= (if (medirPausa) 45000 else 126000) || player.playbackState == Player.STATE_ENDED) {
                                    fin = true
                                    causa = if (pos >= (if (medirPausa) 45000 else 126000)) "objetivo" else "fin"
                                }
                                player.playerError?.let {
                                    error = true
                                    caducada = FalloFuente.clase(it) == FalloFuente.URL_CADUCADA
                                    if (caducada && probar) {
                                        corte = pos
                                        cortar.set(false)
                                    }
                                    causa = "error_${it.errorCode}_${FalloFuente.httpDe(it)}"
                                    Log.i("SopTanda", "caso=$i pos=$pos $causa")
                                }
                            }
                        }
                        if (!error) break
                        res = ruta.siguiente(ctx, techo, 0, caducada, { true }, {}) ?: break
                    }
                    if (perfil) Log.i("SopPerfil", "caso=$i cpuMs=${android.os.Process.getElapsedCpuTime()-cpu} relojMs=${SystemClock.elapsedRealtime()-inicio} pssKiB=${suma/maxOf(1,muestras)} muestras=$muestras ocultas=$ocultas")
                    Log.i("SopTanda", "resultado=$i pos=$pos ancho=$ancho alto=$alto cuadros=$cuadros causa=${if(res.ok) causa else res.status} ruta=${ruta.paso}")
                    if (probar) check(lanzado.get() && corte == 0L && pos >= 125000 && cuadros > 0 && alto in 1..techo)
                    if (!medirPausa && !probar && i == 0 && InstrumentationRegistry.getArguments().getString("pausa") != "no") {
                        instrumento.runOnMainSync { player.pause() }
                        Log.i("SopTanda", "pausa")
                        Thread.sleep(if (perfil) 45000 else 15000)
                    }
                } catch (e: Exception) { if (probar || medirPausa) throw e else Log.i("SopTanda", "resultado=$i fallo=${e.javaClass.simpleName}") }
                finally { instrumento.runOnMainSync { player.stop(); player.clearMediaItems() } }
            }
        } finally {
            instrumento.runOnMainSync { ahorro?.cerrar(); pantalla?.visor?.player = null; player.release(); salida?.close(); pantalla?.finish() }

        }
    }
}
