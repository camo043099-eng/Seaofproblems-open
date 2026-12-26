package app.seaofproblems

import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil
import java.util.concurrent.ConcurrentHashMap

/**
 * TV nueva, pieza T4 (diseno/tv-nueva/DISENO.md): el techo del aparato. Decisión de SOP del 2026-12-05 («No quiero que
 * explote un celular»): el menú de calidad no muestra lo que el aparato no puede reproducir, y la Automática tampoco pasa de ahí.
 *
 * Pregunta a los decodificadores de video del aparato con la misma comprobación que usa el reproductor por dentro (Media3:
 * perfil y nivel del códec, tamaño y cuadros por segundo). Cuentan los decodificadores por hardware; los de software solo si el
 * códec no tiene ninguno por hardware: un box sin VP9 por hardware no recibe un VP9 de 1440p que solo se movería a saltos.
 * Un códec que no se reconoce no se esconde (decide el reproductor).
 */
@androidx.annotation.OptIn(markerClass = [UnstableApi::class])
object TvTecho {

    private val ALTURAS = intArrayOf(4320, 2160, 1440, 1080, 720, 480, 360, 240, 144)
    private val decodificadores = ConcurrentHashMap<String, List<MediaCodecInfo>>()
    private val respuestas = ConcurrentHashMap<String, Boolean>()

    /** El tipo de video de una cadena de códecs («avc1.640028», «vp09.00.51.08», «av01.0.08M.08», o la lista de una variante HLS). */
    fun mimeVideo(codecs: String?): String? {
        if (codecs.isNullOrBlank()) return null
        val video = Util.getCodecsOfType(codecs, C.TRACK_TYPE_VIDEO) ?: codecs
        return MimeTypes.getMediaMimeType(video.substringBefore(',').trim())?.takeIf { MimeTypes.isVideo(it) }
    }

    private fun lista(mime: String): List<MediaCodecInfo> = decodificadores.getOrPut(mime) {
        val todos = try { MediaCodecUtil.getDecoderInfos(mime, false, false) } catch (_: Throwable) { emptyList() }
        todos.filter { it.hardwareAccelerated }.ifEmpty { todos }
    }

    /** ¿Puede este aparato reproducir video [codecs] de [ancho]×[alto] a [fps] cuadros por segundo? */
    fun admite(ctx: Context, codecs: String?, ancho: Int, alto: Int, fps: Int): Boolean {
        val mime = mimeVideo(codecs) ?: return true
        val w = if (ancho > 0) ancho else alto * 16 / 9
        val clave = "$codecs|$w|$alto|$fps"
        return respuestas.getOrPut(clave) {
            val f = Format.Builder().setSampleMimeType(mime).setCodecs(Util.getCodecsOfType(codecs, C.TRACK_TYPE_VIDEO) ?: codecs)
                .setWidth(w).setHeight(alto).apply { if (fps > 0) setFrameRate(fps.toFloat()) }.build()
            lista(mime).any { try { it.isFormatSupported(ctx, f) } catch (_: Throwable) { false } }
        }
    }

    /** ¿Tiene el aparato decodificador por hardware para estos códecs? (un códec que no se reconoce cuenta como sí) */
    fun porHardware(codecs: String?): Boolean {
        val mime = mimeVideo(codecs) ?: return true
        return lista(mime).any { it.hardwareAccelerated }
    }

    /** La altura más alta (16:9, 30 cuadros) que el aparato reproduce con [mime], o 0 si no tiene decodificador. */
    fun maximo(ctx: Context, mime: String): Int {
        val l = lista(mime)
        if (l.isEmpty()) return 0
        for (h in ALTURAS) {
            val f = Format.Builder().setSampleMimeType(mime).setWidth(h * 16 / 9).setHeight(h).setFrameRate(30f).build()
            if (l.any { try { it.isFormatSupported(ctx, f) } catch (_: Throwable) { false } }) return h
        }
        return 0
    }

    /** Para el vigía y el menú: hasta dónde llega el aparato con cada códec («AVC 2160p · VP9 2160p · AV1 sin decodificador»). */
    fun resumen(ctx: Context): String = listOf("AVC" to MimeTypes.VIDEO_H264, "VP9" to MimeTypes.VIDEO_VP9, "AV1" to MimeTypes.VIDEO_AV1)
        .joinToString(" · ") { (n, m) ->
            val h = maximo(ctx, m)
            val hw = lista(m).any { it.hardwareAccelerated }
            if (h == 0) "$n sin decodificador" else "$n ${h}p" + if (hw) "" else " (solo software)"
        } + pantalla(ctx)

    /** E-008: la pantalla más alta que ofrece el aparato, para comparar con el techo de los decodificadores («pantalla 1080p»). */
    private fun pantalla(ctx: Context): String = try {
        val d = (ctx.getSystemService(Context.DISPLAY_SERVICE) as android.hardware.display.DisplayManager).getDisplay(android.view.Display.DEFAULT_DISPLAY)
        val h = d.supportedModes.maxOf { minOf(it.physicalWidth, it.physicalHeight) }
        " · pantalla ${h}p"
    } catch (_: Throwable) { "" }

    /** El techo para la Automática de un directo (su lista es AVC): la altura más alta que el aparato reproduce en AVC. */
    fun techoAvc(ctx: Context): Int = maximo(ctx, MimeTypes.VIDEO_H264).takeIf { it > 0 } ?: Int.MAX_VALUE
}
