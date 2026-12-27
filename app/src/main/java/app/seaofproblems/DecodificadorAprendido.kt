package app.seaofproblems

import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.exoplayer.RendererCapabilities
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.trackselection.ExoTrackSelection
import androidx.media3.exoplayer.trackselection.MappingTrackSelector
import java.util.concurrent.ConcurrentHashMap

/**
 * La pista concreta que el decodificador rechazó al abrirla aunque figuraba soportada (E-014, E-015).
 * La Philips de Luchi sí mueve 60 cuadros (SOP, 2026-12-12) y el CPH2687 es un teléfono: no hay techo por aparato.
 * Se apunta la firma exacta de esa pista (códecs con perfil y nivel, tamaño, cuadros, bitrate, frecuencia) y el selector de pistas
 * del reproductor la trata como no soportada mientras viva la app: elige otra del mismo grupo (otra altura, otro bitrate, otra
 * frecuencia) y el resto de pistas, incluidos otros 1080p60, se siguen ofreciendo. Sin datos del contenido.
 */
@androidx.annotation.OptIn(markerClass = [UnstableApi::class])
object DecodificadorAprendido {

    private val rechazadas: MutableSet<String> = ConcurrentHashMap.newKeySet()
    @Volatile private var recuperando: Pair<String, Long>? = null   // mediaId que el servicio está volviendo a preparar, y desde cuándo

    @Volatile private var opusSinAlternativa: Pair<String, Long>? = null

    fun cambiarFuenteOpus(id: String) {
        recuperando = null
        opusSinAlternativa = id to android.os.SystemClock.elapsedRealtime()
    }

    @Synchronized fun consumirFalloOpus(id: String?): Boolean {
        val fallo = opusSinAlternativa ?: return false
        if (id != fallo.first) return false
        opusSinAlternativa = null
        return android.os.SystemClock.elapsedRealtime() - fallo.second in 0..5000L
    }

    private fun firma(f: Format): String =
        "${f.sampleMimeType}|${f.codecs}|${f.width}x${f.height}|${if (f.frameRate > 0) Math.round(f.frameRate) else 0}|${f.bitrate}|${f.sampleRate}"

    fun rechazada(f: Format): Boolean = rechazadas.isNotEmpty() && firma(f) in rechazadas

    /** Texto de la pista, para el reportero y el vigía: «AVC avc1.64002a · 1920×1080 · 60 cuadros · 4,5 Mbps». */
    fun describir(f: Format): String {
        val mime = f.sampleMimeType ?: "?"
        val nombre = when (mime) {
            MimeTypes.VIDEO_H264 -> "AVC"; MimeTypes.VIDEO_VP9 -> "VP9"; MimeTypes.VIDEO_AV1 -> "AV1"
            MimeTypes.AUDIO_AAC -> "AAC"; MimeTypes.AUDIO_OPUS -> "Opus"; else -> mime.substringAfter('/')
        }
        val partes = mutableListOf(nombre + (f.codecs?.let { " $it" } ?: ""))
        if (MimeTypes.isVideo(mime)) {
            partes += "${f.width}×${f.height}"
            if (f.frameRate > 0) partes += "${Math.round(f.frameRate)} cuadros"
        } else {
            if (f.sampleRate > 0) partes += "${f.sampleRate} Hz"
            if (f.channelCount > 0) partes += "${f.channelCount} canales"
        }
        if (f.bitrate > 0) partes += String.format(java.util.Locale.US, "%.1f", f.bitrate / 1_000_000.0).replace('.', ',') + " Mbps"
        return partes.joinToString(" · ")
    }

    /**
     * Si [e] es el decodificador (o la salida de audio con una pista sin decodificar) rechazando una pista concreta que no estaba
     * apuntada, la apunta y devuelve esa pista; si ya estaba apuntada (otra vez el mismo fallo) devuelve null y no se reintenta:
     * así no hay bucles.
     */
    fun aprender(e: Throwable): Format? {
        val x = e as? ExoPlaybackException ?: return null
        if (x.type != ExoPlaybackException.TYPE_RENDERER || x.errorCode !in 4000..5999) return null
        return apuntar(x.rendererFormat ?: return null)
    }

    /** La parte de [aprender] que mira la pista (aparte, para probarla sin el reloj de Android). */
    internal fun apuntar(f: Format): Format? {
        val mime = f.sampleMimeType ?: return null
        // El PCM ya decodificado («raw») es lo que se le da a la salida de audio, no una pista del video: el selector no lo
        // ve entre las pistas, así que apuntarlo no cambiaba nada, y se saltaba el paso a 16 bits del servicio (como en Onda),
        // que es el arreglo de ese fallo. Aviso del emulador de TV (2026-12-14): «Pista rechazada por el decodificador · raw ·
        // 44100 Hz · 2 canales · se prueba otra pista».
        if (mime == MimeTypes.AUDIO_RAW) return null
        return if (rechazadas.add(firma(f))) f else null
    }

    /** Qué está reintentando el servicio, para el vigía: la pista rechazada o la salida de audio en 16 bits. */
    @Volatile var motivoRecuperacion = ""
        private set

    fun marcarRecuperando(mediaId: String, motivo: String = "rechazó una pista: se prueba otra") {
        motivoRecuperacion = motivo
        recuperando = mediaId to System.currentTimeMillis()
    }

    /** ¿El servicio ya está volviendo a preparar [mediaId] sin la pista rechazada? Quien escucha el fallo no debe cambiar de ruta. */
    fun seRecupera(mediaId: String?): Boolean {
        val r = recuperando ?: return false
        return mediaId != null && r.first == mediaId && System.currentTimeMillis() - r.second < 5_000
    }

    /** El selector de pistas del reproductor: lo de siempre, con las pistas rechazadas marcadas como fuera de las capacidades. */
    class Selector(ctx: Context) : DefaultTrackSelector(ctx) {
        override fun selectAllTracks(
            definitions: Array<ExoTrackSelection.Definition?>,
            info: MappingTrackSelector.MappedTrackInfo,
            soportes: Array<Array<IntArray>>,
            mixtos: IntArray,
            params: Parameters
        ) {
            if (rechazadas.isNotEmpty()) {
                for (r in 0 until info.rendererCount) {
                    val grupos = info.getTrackGroups(r)
                    for (g in 0 until grupos.length) {
                        val grupo = grupos[g]
                        for (t in 0 until grupo.length) {
                            if (!rechazada(grupo.getFormat(t))) continue
                            val s = soportes[r][g][t]
                            soportes[r][g][t] = (s and RendererCapabilities.FORMAT_SUPPORT_MASK.inv()) or C.FORMAT_EXCEEDS_CAPABILITIES
                        }
                    }
                }
            }
            super.selectAllTracks(definitions, info, soportes, mixtos, params)
        }
    }
}
