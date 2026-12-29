package app.seaofproblems

import android.app.PendingIntent
import android.content.Intent
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture

@UnstableApi
class ReproductorService : MediaLibraryService() {

    private var player: ExoPlayer? = null
    private val muestrasVideo = android.os.Handler(android.os.Looper.getMainLooper())
    private var pausaUhd: PausaUhd? = null
    private var mediaSession: MediaLibrarySession? = null
    @Volatile private var esShortActual = false

    companion object {
        @Volatile private var sesionViva: MediaLibrarySession? = null
        @Volatile private var exoVivo: ExoPlayer? = null
        fun audioSessionIdActual(): Int = try { exoVivo?.audioSessionId ?: 0 } catch (_: Throwable) { 0 }
        fun audioFormatActual(): androidx.media3.common.Format? = try { exoVivo?.audioFormat } catch (_: Throwable) { null }
        fun fijarSalidaPreferida(ctx: android.content.Context, deviceId: Int): Boolean {
            val p = exoVivo ?: return false
            return try {
                val dev = if (deviceId > 0) Edicion.buscarSalidaAudio(ctx, deviceId) else null
                p.setPreferredAudioDevice(dev)
                true
            } catch (_: Throwable) { false }
        }
        /** Pieza 4: «siguiente» pulsado en la notificación/pantalla de bloqueo cuando la pista no tiene siguiente en la línea de tiempo del reproductor
         *  (la app lleva su propia cola): lo registra MainActivity y avanza por la cola de la app, igual que la barra del video. */
        @Volatile var alSiguiente: (() -> Unit)? = null
        /** Al cambiar de perfil en el teléfono: el carro vuelve a pedir la biblioteca (la del perfil nuevo). */
        fun refrescarBiblioteca() { try { sesionViva?.notifyChildrenChanged(BibliotecaCarro.RAIZ, 5, null) } catch (_: Throwable) {} }
        
        fun pausarSiSuena() { try { sesionViva?.player?.let { if (it.playWhenReady) it.pause() } } catch (_: Throwable) {} }
        private var jugadorBase: androidx.media3.common.Player? = null
        fun detenerBase() {
            try {
                val base = jugadorBase ?: sesionViva?.player?.takeIf { it is ExoPlayer }
                base?.let {
                    it.stop()
                    it.clearMediaItems()
                }
            } catch (_: Throwable) {}
        }
        fun usarReproductorExterno(p: androidx.media3.common.Player?) {
            try {
                val s = sesionViva ?: return
                if (jugadorBase == null) jugadorBase = s.player
                if (p != null) {
                    // Detiene síncronamente el ExoPlayer base antes de ceder la sesión al reproductor externo,
                    // evitando que un stop() asíncrono por MediaController llegue cuando s.player ya cambió.
                    jugadorBase?.let {
                        it.stop()
                        it.clearMediaItems()
                    }
                }
                s.player = p ?: jugadorBase ?: return
            } catch (_: Throwable) {}
        }
    }

    // La misma sesión que ya obedecía a la pantalla de bloqueo, los auriculares y Bluetooth ahora también sirve la biblioteca al carro
    private val respuestas = object : MediaLibrarySession.Callback {
        override fun onGetLibraryRoot(session: MediaLibrarySession, browser: MediaSession.ControllerInfo, params: LibraryParams?): ListenableFuture<LibraryResult<androidx.media3.common.MediaItem>> =
            Futures.immediateFuture(LibraryResult.ofItem(BibliotecaCarro.raiz(), params))

        override fun onGetChildren(session: MediaLibrarySession, browser: MediaSession.ControllerInfo, parentId: String, page: Int, pageSize: Int, params: LibraryParams?): ListenableFuture<LibraryResult<ImmutableList<androidx.media3.common.MediaItem>>> {
            val todos = BibliotecaCarro.hijos(this@ReproductorService, parentId)
            val desde = (page * pageSize).coerceAtMost(todos.size)
            val hasta = (desde + pageSize).coerceAtMost(todos.size)
            return Futures.immediateFuture(LibraryResult.ofItemList(ImmutableList.copyOf(todos.subList(desde, if (pageSize <= 0) todos.size else hasta)), params))
        }

        override fun onGetItem(session: MediaLibrarySession, browser: MediaSession.ControllerInfo, mediaId: String): ListenableFuture<LibraryResult<androidx.media3.common.MediaItem>> {
            val it = BibliotecaCarro.item(this@ReproductorService, mediaId)
            return Futures.immediateFuture(if (it != null) LibraryResult.ofItem(it, null) else LibraryResult.ofError(LibraryResult.RESULT_ERROR_BAD_VALUE))
        }

        override fun onSetMediaItems(mediaSession: MediaSession, controller: MediaSession.ControllerInfo, mediaItems: MutableList<androidx.media3.common.MediaItem>, startIndex: Int, startPositionMs: Long): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            esShortActual = mediaItems.firstOrNull()?.mediaMetadata?.extras?.getBoolean("esShort", false) == true
            // Lo que pone la app (ya trae su fuente) pasa tal cual; lo que pide el carro (solo un identificador) se arma como cola de su sección
            val deCarro = mediaItems.firstOrNull()?.takeIf { it.localConfiguration == null && it.mediaId.startsWith("c:") }
            if (deCarro != null) {
                val cola = BibliotecaCarro.colaPara(this@ReproductorService, deCarro.mediaId)
                if (cola != null) return Futures.immediateFuture(MediaSession.MediaItemsWithStartPosition(cola.first, cola.second, startPositionMs))
            }
            return super.onSetMediaItems(mediaSession, controller, mediaItems, startIndex, startPositionMs)
        }
    }

    override fun onCreate() {
        super.onCreate()
        Ecualizador.cargarSonidoAvanzado(TvFlujo.prefsPerfil(this, "ajustes"))   

        // El ecualizador (portado de Onda) va dentro de la cadena de audio: sigue a cada pista sin depender del audioSessionId
        val fabricaRenderers = object : DefaultRenderersFactory(this) {
            override fun buildAudioSink(context: android.content.Context, enableFloatOutput: Boolean, enableAudioOutputPlaybackParams: Boolean): AudioSink =
                DefaultAudioSink.Builder(context)
                    .setEnableFloatOutput(enableFloatOutput)
                    .setEnableAudioOutputPlaybackParameters(enableAudioOutputPlaybackParams)
                    .setAudioProcessors(arrayOf(Ecualizador.procesador, RetardadorAudioProcesador(), MedidorNivel.instancia))
                    .build()
        }
        val bandwidthMeter = DefaultBandwidthMeter.Builder(this)
            .setInitialBitrateEstimate(8_000_000L)
            .build()
        val baseCarga = app.seaofproblems.data.Http.controlCarga()
        val carga = object : androidx.media3.exoplayer.LoadControl {
            override fun onPrepared(playerId: androidx.media3.exoplayer.analytics.PlayerId) = baseCarga.onPrepared(playerId)
            override fun onTracksSelected(
                parameters: androidx.media3.exoplayer.LoadControl.Parameters,
                trackGroups: androidx.media3.exoplayer.source.TrackGroupArray,
                trackSelections: Array<androidx.media3.exoplayer.trackselection.ExoTrackSelection>
            ) = baseCarga.onTracksSelected(parameters, trackGroups, trackSelections)
            override fun onStopped(playerId: androidx.media3.exoplayer.analytics.PlayerId) = baseCarga.onStopped(playerId)
            override fun onReleased(playerId: androidx.media3.exoplayer.analytics.PlayerId) = baseCarga.onReleased(playerId)
            override fun getAllocator(playerId: androidx.media3.exoplayer.analytics.PlayerId) = baseCarga.getAllocator(playerId)
            override fun getBackBufferDurationUs(playerId: androidx.media3.exoplayer.analytics.PlayerId) = baseCarga.getBackBufferDurationUs(playerId)
            override fun retainBackBufferFromKeyframe(playerId: androidx.media3.exoplayer.analytics.PlayerId) = baseCarga.retainBackBufferFromKeyframe(playerId)
            override fun shouldContinueLoading(parameters: androidx.media3.exoplayer.LoadControl.Parameters) = baseCarga.shouldContinueLoading(parameters)
            override fun shouldContinuePreloading(
                playerId: androidx.media3.exoplayer.analytics.PlayerId,
                timeline: androidx.media3.common.Timeline,
                mediaPeriodId: androidx.media3.exoplayer.source.MediaSource.MediaPeriodId,
                bufferedDurationUs: Long
            ) = baseCarga.shouldContinuePreloading(playerId, timeline, mediaPeriodId, bufferedDurationUs)
            override fun shouldStartPlayback(parameters: androidx.media3.exoplayer.LoadControl.Parameters): Boolean {
                if (esShortActual && !parameters.rebuffering) {
                    val minUs = if (parameters.playbackSpeed > 1f) 300_000L else 250_000L
                    if (parameters.bufferedDurationUs >= minUs) return true
                }
                return baseCarga.shouldStartPlayback(parameters)
            }
        }
        val exoPlayer = ExoPlayer.Builder(this, fabricaRenderers)
            .setTrackSelector(DecodificadorAprendido.Selector(this))
            .setMediaSourceFactory(app.seaofproblems.data.Http.fabricaMedios(this, BibliotecaCarro::resolver))
            .setBandwidthMeter(bandwidthMeter)
            .setLoadControl(carga)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                    .build(),
                true
            )
            .setHandleAudioBecomingNoisy(true)
            .setSeekBackIncrementMs(10_000L)
            .setSeekForwardIncrementMs(10_000L)
            .build()
        player = exoPlayer
        pausaUhd = PausaUhd(exoPlayer)
        if (BuildConfig.DEBUG) exoPlayer.addListener(object : androidx.media3.common.Player.Listener {
            private fun medir(evento: String) {
                val f = exoPlayer.videoFormat
                android.util.Log.i("SopVideo", "$evento pos=${exoPlayer.currentPosition} video=${f?.width}x${f?.height} cuadros=${exoPlayer.videoDecoderCounters?.renderedOutputBufferCount}")
            }
            private val muestra = object : Runnable {
                override fun run() {
                    if (!exoPlayer.isPlaying || exoPlayer.videoFormat == null) return
                    medir("avance")
                    muestrasVideo.postDelayed(this, 10_000L)
                }
            }
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                muestrasVideo.removeCallbacks(muestra)
                if (isPlaying) muestrasVideo.postDelayed(muestra, 10_000L)
            }
            override fun onPlaybackStateChanged(playbackState: Int) = medir("estado=$playbackState")
            override fun onRenderedFirstFrame() = medir("cuadro")
            override fun onPositionDiscontinuity(
                oldPosition: androidx.media3.common.Player.PositionInfo,
                newPosition: androidx.media3.common.Player.PositionInfo,
                reason: Int
            ) {
                if (exoPlayer.videoFormat != null || exoPlayer.videoSize.height > 0)
                    medir("salto motivo=$reason antes=${oldPosition.positionMs} despues=${newPosition.positionMs}")
            }
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) = medir("play=$playWhenReady")
            override fun onVideoSizeChanged(videoSize: androidx.media3.common.VideoSize) = medir("alto=${videoSize.height}")
        })
        exoVivo = exoPlayer
        // Como en Onda: si el AudioTrack no acepta audio flotante, se pasa a 16 bits dentro de la sesión (no se guarda)
        var pistaSinOpusId: String? = null
        exoPlayer.addListener(object : androidx.media3.common.Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                if (state == androidx.media3.common.Player.STATE_IDLE && exoPlayer.mediaItemCount == 0) esShortActual = false
            }
            override fun onMediaItemTransition(mediaItem: androidx.media3.common.MediaItem?, reason: Int) {
                if (pistaSinOpusId != null && mediaItem?.mediaId != pistaSinOpusId &&
                    !android.os.Build.MODEL.equals("RMX3231", ignoreCase = true)) {
                    pistaSinOpusId = null
                    exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters.buildUpon()
                        .setPreferredAudioMimeTypes().build()
                }
                esShortActual = mediaItem?.mediaMetadata?.extras?.getBoolean("esShort", false) == true
                Ecualizador.fijarRg(mediaItem)
                try {
                    val mime = mediaItem?.localConfiguration?.mimeType.orEmpty().lowercase()
                    val uriStr = mediaItem?.localConfiguration?.uri?.toString().orEmpty().lowercase()
                    val lossless = mime.contains("flac") || uriStr.endsWith(".flac") || mime.contains("wav") || uriStr.endsWith(".wav")
                    val kbps = (exoPlayer.audioFormat?.bitrate ?: 0).let { if (it > 0) it / 1000 else 0 }
                    Ecualizador.procesador.fijarFuenteLossless(lossless, kbps)
                } catch (_: Throwable) {}
            }
            override fun onMediaMetadataChanged(mediaMetadata: androidx.media3.common.MediaMetadata) { Ecualizador.fijarRg(exoPlayer.currentMediaItem) }
            override fun onTracksChanged(tracks: androidx.media3.common.Tracks) {
                try {
                    val af = exoPlayer.audioFormat
                    if (af != null) {
                        val kbps = if (af.bitrate > 0) af.bitrate / 1000 else EqAvanzado.bitrateActualKbps
                        val mime = af.sampleMimeType.orEmpty().lowercase()
                        val lossless = mime.contains("flac") || mime.contains("raw")
                        Ecualizador.procesador.fijarFuenteLossless(lossless, kbps)
                    }
                } catch (_: Throwable) {}
            }
            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                // E-014/E-015: una pista que el decodificador rechaza aunque figuraba soportada se deja fuera solo a ella y se
                // vuelve a preparar en el mismo segundo; el selector elige otra del mismo grupo. Una segunda vez ya no se reintenta.
                try {
                    val rechazada = DecodificadorAprendido.aprender(error)
                    val id = exoPlayer.currentMediaItem?.mediaId
                    if (rechazada != null && id != null) {
                        if (rechazada.sampleMimeType == androidx.media3.common.MimeTypes.AUDIO_OPUS) {
                            val alternativa = exoPlayer.currentTracks.groups.any { grupo ->
                                (0 until grupo.length).any { i ->
                                    val formato = grupo.getTrackFormat(i)
                                    grupo.isTrackSupported(i) && !DecodificadorAprendido.rechazada(formato) &&
                                        formato.sampleMimeType in listOf(androidx.media3.common.MimeTypes.AUDIO_AAC,
                                            androidx.media3.common.MimeTypes.AUDIO_MPEG)
                                }
                            }
                            if (!alternativa) {
                                DecodificadorAprendido.cambiarFuenteOpus(id)
                                return
                            }
                            pistaSinOpusId = id
                            exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters.buildUpon()
                                .clearOverridesOfType(androidx.media3.common.C.TRACK_TYPE_AUDIO)
                                .setPreferredAudioMimeTypes(androidx.media3.common.MimeTypes.AUDIO_AAC,
                                    androidx.media3.common.MimeTypes.AUDIO_MPEG).build()
                        }
                        DecodificadorAprendido.marcarRecuperando(id)
                        RegistroLocal.registrar("reproductor", RuntimeException("Pista rechazada por el decodificador · " +
                            DecodificadorAprendido.describir(rechazada) + " · " + error.errorCodeName + " · se prueba otra pista"), "Reproductor")
                        exoPlayer.prepare()
                        return
                    }
                } catch (_: Throwable) {}
                val c = error.cause
                if (!EqProcesador.salida16 && (c is AudioSink.InitializationException || c is AudioSink.ConfigurationException)) {
                    EqProcesador.salida16 = true
                    // Quien escucha el fallo (la TV, el teléfono) no cambia de ruta: el mismo video vuelve a sonar aquí, en 16 bits
                    exoPlayer.currentMediaItem?.mediaId?.let { DecodificadorAprendido.marcarRecuperando(it, "la salida de audio no aceptó el formato: pasa a 16 bits") }
                    exoPlayer.prepare()
                    exoPlayer.play()
                }
            }
        })

        val abrirApp = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        // «Anterior» como en el teléfono de SOP: con una cola (la del carro) siempre va a la canción previa, sin importar cuánto lleva la actual;
        // sin previa (o con una sola pista) queda el comportamiento de siempre
        val paraSesion = object : androidx.media3.common.ForwardingPlayer(exoPlayer) {
            private fun hayPrevia() = mediaItemCount > 1 && currentMediaItemIndex > 0
            override fun seekToPrevious() { if (hayPrevia()) seekTo(currentMediaItemIndex - 1, C.TIME_UNSET) else super.seekToPrevious() }
            override fun seekToPreviousMediaItem() { if (hayPrevia()) seekTo(currentMediaItemIndex - 1, C.TIME_UNSET) else super.seekToPreviousMediaItem() }

            // Sin esto la notificación se quedaba sin «siguiente» (un hueco): el reproductor solo ve UNA pista, la cola es de la app
            private fun hayCola() = mediaItemCount > 1 && currentMediaItemIndex < mediaItemCount - 1
            private fun delegar() = !hayCola() && alSiguiente != null
            private fun delegarSeguro() { try { alSiguiente?.invoke() } catch (_: Throwable) { alSiguiente = null } }
            override fun getAvailableCommands(): androidx.media3.common.Player.Commands =
                super.getAvailableCommands().buildUpon()
                    .add(androidx.media3.common.Player.COMMAND_SEEK_TO_NEXT).add(androidx.media3.common.Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM).build()
            override fun isCommandAvailable(command: Int): Boolean =
                command == androidx.media3.common.Player.COMMAND_SEEK_TO_NEXT || command == androidx.media3.common.Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM || super.isCommandAvailable(command)
            override fun hasNextMediaItem() = hayCola() || alSiguiente != null || super.hasNextMediaItem()
            override fun seekToNext() { if (delegar()) delegarSeguro() else super.seekToNext() }
            override fun seekToNextMediaItem() { if (delegar()) delegarSeguro() else super.seekToNextMediaItem() }
        }
        mediaSession = MediaLibrarySession.Builder(this, paraSesion, respuestas)
            .setSessionActivity(abrirApp)
            .build()
        sesionViva = mediaSession

        // Notificación persistente de reproducción (título/artista/álbum/carátula y controles salen de la
        // MediaMetadata; Media3 la mantiene en primer plano y en pantalla de bloqueo mientras suena).
        setMediaNotificationProvider(DefaultMediaNotificationProvider(this).apply {
            setSmallIcon(R.drawable.ic_op_reproducir)
        })
        CuentaGoogle.alIniciarServicioEspejo(applicationContext)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? = mediaSession

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Salir de SOP (inicio, recientes o pantalla apagada) no corta la música: el servicio en primer
        // plano sigue con su notificación y su cola. En TV además queda la tarjeta «Ahora suena».
        val extras = player?.currentMediaItem?.mediaMetadata?.extras
        val esLocal = extras?.getBoolean("esLocal", false) == true ||
            player?.currentMediaItem?.mediaId?.startsWith("content://com.android.externalstorage.documents/") == true
        // Música (y en especial la local) no muere al quitar la tarea: queda el servicio en primer plano
        // con su notificación, aunque esté en pausa o cargando. Solo se apaga si ya terminó o no hay pista.
        // Ojo: esto solo funciona con stopWithTask="false" en el manifiesto; con "true" el sistema
        // detiene el servicio al quitar la tarea sin importar lo que se haga aquí.
        val musicaFondo = player?.currentMediaItem != null &&
            player?.playbackState != androidx.media3.common.Player.STATE_ENDED &&
            player?.playbackState != androidx.media3.common.Player.STATE_IDLE &&
            (esLocal || extras?.getBoolean("esMusica", false) == true)
        if (musicaFondo) {
            // La cola local ya vive en la línea de tiempo; no depender de la actividad cerrada para avanzar
            // (su lambda moriría con ella). Sin siguiente en la línea, «siguiente» simplemente no hace nada.
            if (esLocal) alSiguiente = null
            return
        }
        player?.stop()
        player?.clearMediaItems()
        alSiguiente = null
        try { if (WidgetMusica.disponibleTv(this)) WidgetMusica.limpiarMusicaTv(this) } catch (_: Throwable) {}
        stopSelf()
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        CuentaGoogle.alDetenerServicioEspejo()
        alSiguiente = null
        try { if (WidgetMusica.disponibleTv(this)) WidgetMusica.limpiarMusicaTv(this) } catch (_: Throwable) {}
        try { if (false) Edicion.cerrarSesionAudio(this) } catch (_: Throwable) {}
        sesionViva = null
        exoVivo = null
        mediaSession?.release()
        mediaSession = null
        muestrasVideo.removeCallbacksAndMessages(null)
        pausaUhd?.cerrar()
        pausaUhd = null
        player?.release()
        player = null
        super.onDestroy()
    }
}
