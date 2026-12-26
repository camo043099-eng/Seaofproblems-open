package app.seaofproblems

import android.app.Activity
import androidx.media3.common.Player
import androidx.media3.ui.PlayerView
import java.io.File

/** Stub cuando ENSAYO_OFICIAL está apagado: cero bytes del ensayo en la compilación limpia. */
internal object EnsayoOficial {
    fun disponible(): Boolean = false
    fun semilla(url: String): String? = url
    fun actualizarDirecto(error: Throwable, codigo: Int, directo: Boolean, consumido: Boolean) = false
    fun activo(): Boolean = false
    fun debeUsar(
        url: String,
        esMusica: Boolean,
        esDirecto: Boolean,
        esShort: Boolean,
        esSoundCloud: Boolean
    ): Boolean = false

    fun abrir(
        activity: Activity,
        playerView: PlayerView,
        videoId: String,
        url: String,
        titulo: String,
        artista: String,
        miniaturaUrl: String?,
        duracionSeg: Long,
        inicioMs: Long,
        velocidad: Float,
        zoomCover: Boolean,
        calidadInicial: String?,
        carpetaDiag: File?,
        onSiguiente: () -> Unit,
        onAnterior: () -> Unit,
        onListo: () -> Unit,
        onEstadoCambio: (cargando: Boolean, reproduciendo: Boolean) -> Unit,
        onError: (String) -> Unit,
        onFin: () -> Unit
    ) = Unit

    fun cerrar(playerView: PlayerView?, playerBase: Player?) = Unit
    fun play() = Unit
    fun pause() = Unit
    fun alternarPlayPause() = Unit
    fun seekTo(ms: Long) = Unit
    fun setVelocidad(vel: Float) = Unit
    fun setZoomCover(cover: Boolean) = Unit
    fun posMs(): Long = 0L
    fun bufMs(): Long = 0L
    fun durMs(): Long = 0L
    fun reproduciendo(): Boolean = false
    fun playWhenReady(): Boolean = false
    fun recargar() = Unit
    fun calidades(): List<String> = emptyList()
    fun calidadActual(): String = ""
    fun calidadFijada(): String? = null
    fun fijarCalidad(nivel: String?) = Unit
    fun alturaDeNivel(nivel: String?): Int? = null
    fun nivelDesdeAltura(altura: Int): String? = null
    fun actualizarMetadatos(titulo: String, artista: String, miniaturaUrl: String?) = Unit
    fun etiquetaCalidad(nivel: String): String = nivel
    fun pistas(audio: Boolean, elegir: Int?, recibir: (List<Pair<String, Boolean>>) -> Unit) = Unit
    fun pausarPorTemporizador() = Unit
    fun alPausar() = Unit
    fun alReanudar() = Unit
}
