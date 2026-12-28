package app.seaofproblems

import android.os.Handler
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer

/** Conserva posición y selección. Solo suspende la pista de vídeo que estaba activa. */
internal class PausaUhd(private val player: ExoPlayer) : Player.Listener {
    private val handler = Handler(player.applicationLooper)
    private var suspendida = false
    private val soltar = Runnable {
        if (!player.playWhenReady && player.playbackState == Player.STATE_READY &&
            (player.videoFormat?.height ?: 0) >= 2160 && !player.isCurrentMediaItemLive &&
            player.audioFormat != null && C.TRACK_TYPE_VIDEO !in player.trackSelectionParameters.disabledTrackTypes) {
            suspendida = true
            video(false)
        }
    }

    init { player.addListener(this) }

    private fun video(activo: Boolean) {
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, !activo).build()
    }

    private fun restaurar(reanudar: Boolean = false) {
        handler.removeCallbacks(soltar)
        if (suspendida) {
            suspendida = false
            val posicion = player.currentPosition
            video(true)
            // Volver a preparar ambas pistas en el mismo punto antes de avanzar el audio.
            if (reanudar) player.seekTo(posicion)
        }
    }

    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
        restaurar(playWhenReady)
        if (!playWhenReady && (player.videoFormat?.height ?: 0) >= 2160)
            handler.postDelayed(soltar, 15_000L)
    }

    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) = restaurar()

    fun cerrar() {
        handler.removeCallbacks(soltar)
        player.removeListener(this)
    }
}
