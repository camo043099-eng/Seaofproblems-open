/*
 * Fish — motor de audio de SOP / Sea Of Problems.
 * Copyright © 2026 SOP
 * SPDX-License-Identifier: GPL-3.0-only
 */
package app.seaofproblems

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteOrder

/**
 * Medidor de nivel al final de la cadena de audio: no cambia el sonido, solo cuenta cuánto lleva seguido en silencio lo que sale.
 * De él viven «Saltar el silencio final» y el fundido entre canciones (que entra donde la música realmente termina).
 */
@UnstableApi
class MedidorNivel : BaseAudioProcessor() {
    companion object {
        val instancia = MedidorNivel()
        /** Silencio seguido (ms de audio) hasta el último bloque. Vuelve a 0 con cualquier sonido por encima del umbral o al cambiar de pista. */
        @Volatile var silencioMs = 0.0
        /** Pico del último bloque (0..1). */
        @Volatile var pico = 0f
        const val UMBRAL = 0.004f   // ≈ −48 dBFS: por debajo de esto no se oye música
    }

    private var enc = C.ENCODING_PCM_16BIT
    private var hz = 44100
    private var canales = 2

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT && inputAudioFormat.encoding != C.ENCODING_PCM_FLOAT) throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
        enc = inputAudioFormat.encoding; hz = inputAudioFormat.sampleRate; canales = maxOf(1, inputAudioFormat.channelCount)
        return inputAudioFormat
    }

    override fun onFlush() { silencioMs = 0.0; pico = 0f }

    override fun queueInput(inputBuffer: java.nio.ByteBuffer) {
        val n = inputBuffer.remaining()
        if (n == 0) return
        val b = inputBuffer.duplicate().order(ByteOrder.nativeOrder())
        var max = 0f
        if (enc == C.ENCODING_PCM_FLOAT) { while (b.remaining() >= 4) { val v = Math.abs(b.getFloat()); if (v > max) max = v } }
        else { while (b.remaining() >= 2) { val v = Math.abs(b.getShort().toInt()) / 32768f; if (v > max) max = v } }
        pico = max
        val ms = n.toDouble() / (canales * (if (enc == C.ENCODING_PCM_FLOAT) 4 else 2)) * 1000.0 / hz
        silencioMs = if (max < UMBRAL) silencioMs + ms else 0.0
        replaceOutputBuffer(n).put(inputBuffer).flip()
    }
}
