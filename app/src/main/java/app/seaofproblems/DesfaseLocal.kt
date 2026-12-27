package app.seaofproblems

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

/**
 * Control de desfase local de audio y subtítulos (calidad de vida para ambas ediciones).
 * - Subtítulos: -5000 ms .. +5000 ms (pasos de 100 ms).
 * - Audio: 0 ms .. +2000 ms mediante búfer circular PCM (pasos de 50 ms).
 *   Cuando el usuario pide desfase negativo de audio (-2000 .. -50 ms), el reproductor
 *   lo resuelve retrasando los subtítulos la misma cantidad para no perder cuadros de video.
 */
object DesfaseLocal {
    const val MIN_SUB_MS = -5000
    const val MAX_SUB_MS = 5000
    const val PASO_SUB_MS = 100

    const val MIN_AUDIO_MS = -1000
    const val MAX_AUDIO_MS = 2000
    const val PASO_AUDIO_MS = 50

    @Volatile var subtituloMs: Int = 0
        set(value) { field = value.coerceIn(MIN_SUB_MS, MAX_SUB_MS) }

    @Volatile var audioMs: Int = 0
        set(value) { field = value.coerceIn(MIN_AUDIO_MS, MAX_AUDIO_MS) }

    /** Retraso positivo efectivo que aplica el procesador de audio. */
    fun audioDelayPositivoMs(): Int = audioMs.coerceAtLeast(0)

    /** Retraso efectivo de subtítulos en ms (suma la compensación si audioMs < 0). */
    fun subtituloDelayEfectivoMs(): Int = (subtituloMs + (-audioMs).coerceAtLeast(0)).coerceIn(0, MAX_SUB_MS + 1000)

    /** Aprendizaje suave de desfase de letra por fuente (media exponencial acotada a ±2,5 s). */
    fun aprenderDesfaseFuente(previoSeg: Double, nuevoSeg: Double): Double {
        val limpio = nuevoSeg.coerceIn(-2.5, 2.5)
        val combinado = if (previoSeg == 0.0) limpio else (previoSeg * 0.65 + limpio * 0.35)
        return Math.round(combinado.coerceIn(-2.5, 2.5) * 10.0) / 10.0
    }

    /** ¿Conviene adelantar los cues o mantener cola? Positivo = retrasar cues. */
    fun formatoMs(ms: Int): String = when {
        ms == 0 -> "0 ms"
        ms > 0 -> "+$ms ms"
        else -> "$ms ms"
    }

    /** Detección pura de archivo/URI de video local por extensión o MIME. */
    val EXTENSIONES_VIDEO = setOf("mp4", "mkv", "webm", "mov", "avi", "m4v", "ts", "3gp")

    fun esVideoLocal(nombreOUri: String?, mime: String? = null): Boolean {
        if (!mime.isNullOrBlank() && mime.startsWith("video/", ignoreCase = true)) return true
        val limpio = nombreOUri.orEmpty().substringBefore('?').substringBefore('#')
        val ext = limpio.substringAfterLast('.', "").lowercase()
        return ext in EXTENSIONES_VIDEO
    }
}

/**
 * Procesador Media3 de línea de retardo de audio (cero asignaciones en caliente tras configurar).
 * Se inserta tras el ecualizador y antes del medidor de nivel.
 */
@UnstableApi
class RetardadorAudioProcesador : BaseAudioProcessor() {
    private var bytesPorFrame = 4
    private var sampleRate = 48000
    private var ring = ByteArray(0)
    private var tmpChunk = ByteArray(0)
    private var readPos = 0
    private var writePos = 0
    private var filled = 0
    private var delayBytes = 0
    private var ultimoDelayMs = -1

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        val enc = inputAudioFormat.encoding
        if (enc != C.ENCODING_PCM_16BIT && enc != C.ENCODING_PCM_FLOAT) {
            throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
        }
        sampleRate = inputAudioFormat.sampleRate.coerceAtLeast(8000)
        val bps = if (enc == C.ENCODING_PCM_FLOAT) 4 else 2
        bytesPorFrame = (bps * inputAudioFormat.channelCount.coerceAtLeast(1)).coerceAtLeast(1)
        val maxFrames = ((sampleRate * DesfaseLocal.MAX_AUDIO_MS) / 1000.0).roundToInt() + 1024
        ring = ByteArray(maxFrames * bytesPorFrame)
        readPos = 0; writePos = 0; filled = 0; ultimoDelayMs = -1
        actualizarDelay()
        return inputAudioFormat
    }

    private fun actualizarDelay() {
        val ms = DesfaseLocal.audioDelayPositivoMs()
        if (ms == ultimoDelayMs) return
        ultimoDelayMs = ms
        val frames = ((sampleRate.toLong() * ms) / 1000L).toInt()
        val capFrames = if (bytesPorFrame > 0) (ring.size / bytesPorFrame) - 1 else 0
        delayBytes = frames.coerceIn(0, capFrames.coerceAtLeast(0)) * bytesPorFrame
        if (delayBytes == 0) {
            readPos = 0; writePos = 0; filled = 0
        }
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining == 0) return
        actualizarDelay()
        if (delayBytes == 0 || ring.isEmpty()) {
            val out = replaceOutputBuffer(remaining)
            out.put(inputBuffer)
            out.flip()
            return
        }
        val cap = ring.size
        val inFrames = remaining / bytesPorFrame
        val usable = inFrames * bytesPorFrame
        if (usable <= 0) {
            val out = replaceOutputBuffer(remaining)
            out.put(inputBuffer)
            out.flip()
            return
        }
        val out = replaceOutputBuffer(usable)
        out.order(ByteOrder.nativeOrder())
        val chunk = if (tmpChunk.size < usable) ByteArray(usable).also { tmpChunk = it } else tmpChunk
        inputBuffer.get(chunk, 0, usable)

        var off = 0
        while (off < usable) {
            // Escribir en el ring
            val espacioFin = cap - writePos
            val w = minOf(usable - off, espacioFin)
            System.arraycopy(chunk, off, ring, writePos, w)
            writePos = (writePos + w) % cap
            filled = minOf(cap, filled + w)
            off += w
        }

        var porEmitir = usable
        while (porEmitir > 0) {
            if (filled > delayBytes) {
                val disponible = minOf(porEmitir, filled - delayBytes)
                val hastaFin = cap - readPos
                val r = minOf(disponible, hastaFin)
                out.put(ring, readPos, r)
                readPos = (readPos + r) % cap
                filled -= r
                porEmitir -= r
            } else {
                // Rellenar con silencio mientras se carga el retardo
                val ceros = minOf(porEmitir, delayBytes - filled + bytesPorFrame)
                val emit = minOf(ceros, porEmitir)
                repeat(emit) { out.put(0) }
                porEmitir -= emit
            }
        }
        out.flip()
    }

    override fun onFlush() {
        readPos = 0; writePos = 0; filled = 0
        ultimoDelayMs = -1
        actualizarDelay()
    }

    override fun onReset() {
        ring = ByteArray(0)
        readPos = 0; writePos = 0; filled = 0
        delayBytes = 0; ultimoDelayMs = -1
    }
}
