/*
 * Fish — motor de audio de SOP / Sea Of Problems.
 * Copyright © 2026 SOP
 * SPDX-License-Identifier: GPL-3.0-only
 */
package app.seaofproblems

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Parte 37 — estimación de la frecuencia de corte espectral (referencia: Mornye hires_check_service.dart / audio_analysis_ffmpeg.dart).
 * Un FLAC hecho a partir de un MP3/AAC/Opus conserva el «techo» del códec con pérdidas (típicamente ~16 kHz o menos); uno
 * genuino llega a 19–22 kHz. Se promedia el espectro de potencia (FFT de 4096 puntos, ventana de Hann) de las partes con sonido,
 * se busca el escalón más pronunciado entre 12 kHz y el borde, y si no hay escalón se toma la frecuencia más alta con energía real.
 */
object Espectro {
    const val VERIFICADO = "VERIFICADO"
    const val POSIBLE_TRANSCODIFICADO = "POSIBLE_TRANSCODIFICADO"
    const val NO_CONCLUYENTE = "NO_CONCLUYENTE"

    class Medida(val corteHz: Int, val veredicto: String)

    private const val N = 4096
    private const val HOP = 2048

    fun veredictoDe(corteHz: Int): String = when {
        corteHz >= 19_000 -> VERIFICADO
        corteHz <= 16_300 -> POSIBLE_TRANSCODIFICADO   // ≲ 16 kHz: el escalón se estima con ~±100 Hz de sesgo
        else -> NO_CONCLUYENTE
    }

    private fun fft(re: DoubleArray, im: DoubleArray) {
        val n = re.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
            j = j xor bit
            if (i < j) { val a = re[i]; re[i] = re[j]; re[j] = a; val b = im[i]; im[i] = im[j]; im[j] = b }
        }
        var len = 2
        while (len <= n) {
            val ang = -2 * PI / len
            val wr = cos(ang); val wi = sin(ang)
            var i = 0
            while (i < n) {
                var cr = 1.0; var ci = 0.0
                for (k in 0 until len / 2) {
                    val ur = re[i + k]; val ui = im[i + k]
                    val vr = re[i + k + len / 2] * cr - im[i + k + len / 2] * ci
                    val vi = re[i + k + len / 2] * ci + im[i + k + len / 2] * cr
                    re[i + k] = ur + vr; im[i + k] = ui + vi
                    re[i + k + len / 2] = ur - vr; im[i + k + len / 2] = ui - vi
                    val nr = cr * wr - ci * wi; ci = cr * wi + ci * wr; cr = nr
                }
                i += len
            }
            len = len shl 1
        }
    }

    /** [mono] en -1..1, [n] muestras válidas, [hz] frecuencia de muestreo. */
    fun analizar(mono: FloatArray, n: Int, hz: Int): Medida {
        val nyq = hz / 2.0
        if (nyq < 19_500.0 || n < N * 8) return Medida(0, NO_CONCLUYENTE)   // sin margen para distinguir 19 kHz, o muestra demasiado corta
        val ventana = DoubleArray(N) { 0.5 - 0.5 * cos(2 * PI * it / (N - 1)) }
        val re = DoubleArray(N); val im = DoubleArray(N)
        val psd = DoubleArray(N / 2)
        var usados = 0
        var pos = 0
        while (pos + N <= n) {
            var e = 0.0
            for (i in 0 until N) e += mono[pos + i].toDouble() * mono[pos + i]
            if (sqrt(e / N) > 0.003) {      // se descartan los silencios (más de −50 dBFS de RMS)
                for (i in 0 until N) { re[i] = mono[pos + i] * ventana[i]; im[i] = 0.0 }
                fft(re, im)
                for (k in 0 until N / 2) psd[k] += re[k] * re[k] + im[k] * im[k]
                usados++
            }
            pos += HOP
        }
        if (usados < 20) return Medida(0, NO_CONCLUYENTE)
        val bw = hz.toDouble() / N
        // Suavizado en potencia (±6 bins ≈ ±65 Hz) y paso a dB
        val s = DoubleArray(N / 2)
        for (k in 0 until N / 2) {
            var t = 0.0; var c = 0
            for (d in -6..6) { val q = k + d; if (q in 0 until N / 2) { t += psd[q]; c++ } }
            s[k] = 10 * log10(t / c / usados + 1e-30)
        }
        fun bin(f: Double) = (f / bw).toInt().coerceIn(0, N / 2 - 1)
        val delta = max(2, (400.0 / bw).toInt())
        val desde = bin(12_000.0) + delta
        val hasta = min(bin(nyq - 600.0), N / 2 - 1 - delta)
        var mejor = -1; var caida = 0.0
        for (k in desde..hasta) {
            val d = s[k - delta] - s[k + delta]
            if (d > caida) { caida = d; mejor = k }
        }
        if (mejor >= 0 && caida >= 18.0) {
            var arriba = 0.0; var c = 0
            for (k in mejor + delta..bin(nyq - 100.0)) { arriba += s[k]; c++ }
            if (c == 0 || arriba / c <= s[mejor - delta] - 15.0) {
                val corte = (mejor * bw).toInt()
                return Medida(corte, veredictoDe(corte))
            }
        }
        // Sin escalón: la frecuencia más alta cuya energía no cae más de 70 dB por debajo de la banda media (1–5 kHz)
        var ref = 0.0; var c = 0
        for (k in bin(1_000.0)..bin(5_000.0)) { ref += psd[k]; c++ }
        val refDb = 10 * log10(ref / c / usados + 1e-30)
        var corte = 0
        for (k in bin(nyq - 100.0) downTo bin(10_000.0)) if (s[k] > refDb - 70.0) { corte = (k * bw).toInt(); break }
        return Medida(corte, veredictoDe(corte))
    }
}
