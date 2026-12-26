/*
 * Fish — motor de audio de SOP / Sea Of Problems.
 * Copyright © 2026 SOP
 * SPDX-License-Identifier: GPL-3.0-only
 */
package app.seaofproblems

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * Parte 36 — medida de sonoridad sin FFmpeg (referencia: Mornye ffmpeg_replaygain.dart / replaygain_service.dart).
 * Loudness integrado según ITU-R BS.1770 / EBU R128: ponderación K (estante agudo + paso alto), bloques de 400 ms con solape del 75 %,
 * puerta absoluta de −70 LUFS y relativa de −10 LU. La ganancia ReplayGain 2.0 se calcula contra −18 LUFS y el pico es de MUESTRA
 * (no de verdadero pico entre muestras: aproximado, de ahí la guarda de picos al aplicar la ganancia).
 */
object Sonoridad {
    const val REFERENCIA_LUFS = -18.0

    class Resultado(val lufs: Double, val gananciaDb: Double, val pico: Double)

    private class Biquad(val b0: Double, val b1: Double, val b2: Double, val a1: Double, val a2: Double) {
        var x1 = 0.0; var x2 = 0.0; var y1 = 0.0; var y2 = 0.0
        fun paso(x: Double): Double {
            val y = b0 * x + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2
            x2 = x1; x1 = x; y2 = y1; y1 = y
            return y
        }
    }

    private fun estanteAgudo(fs: Double): Biquad {
        val g = 3.999843853973347; val q = 0.7071752369554196; val fc = 1681.9744509555319
        val a = 10.0.pow(g / 40); val w0 = 2 * PI * fc / fs; val alfa = sin(w0) / (2 * q); val c = cos(w0)
        val r = 2 * sqrt(a) * alfa
        val b0 = a * ((a + 1) + (a - 1) * c + r); val b1 = -2 * a * ((a - 1) + (a + 1) * c); val b2 = a * ((a + 1) + (a - 1) * c - r)
        val a0 = (a + 1) - (a - 1) * c + r; val a1 = 2 * ((a - 1) - (a + 1) * c); val a2 = (a + 1) - (a - 1) * c - r
        return Biquad(b0 / a0, b1 / a0, b2 / a0, a1 / a0, a2 / a0)
    }

    private fun pasoAlto(fs: Double): Biquad {
        val q = 0.5003270373238773; val fc = 38.13547087613982
        val k = tan(PI * fc / fs)
        val a0 = 1 + k / q + k * k
        return Biquad(1 / a0, -2 / a0, 1 / a0, 2 * (k * k - 1) / a0, (1 - k / q + k * k) / a0)
    }

    /** Se alimenta con PCM16 intercalado, en cualquier cantidad de bloques; al final, [resultado]. */
    class Medidor(private val canales: Int, private val hz: Int) {
        private val ca = maxOf(1, canales)
        private val sh = Array(ca) { estanteAgudo(hz.toDouble()) }
        private val ha = Array(ca) { pasoAlto(hz.toDouble()) }
        private val paso = maxOf(1, hz / 10)                 // 100 ms
        private val sumaPaso = DoubleArray(ca)                // energía del paso en curso, por canal
        private var enPaso = 0
        private val ultimos = ArrayDeque<DoubleArray>()       // últimos 4 pasos (energía por canal)
        private val bloques = ArrayList<Double>()             // energía media ponderada de cada bloque de 400 ms
        private var pico = 0.0

        fun alimentar(datos: ShortArray, n: Int) {
            var i = 0
            while (i + ca <= n) {
                for (c in 0 until ca) {
                    val v = datos[i + c] / 32768.0
                    if (abs(v) > pico) pico = abs(v)
                    val y = ha[c].paso(sh[c].paso(v))
                    sumaPaso[c] += y * y
                }
                i += ca
                if (++enPaso == paso) {
                    ultimos.addLast(sumaPaso.copyOf()); if (ultimos.size > 4) ultimos.removeFirst()
                    sumaPaso.fill(0.0); enPaso = 0
                    if (ultimos.size == 4) {
                        var z = 0.0
                        for (c in 0 until ca) z += ultimos.sumOf { it[c] } / (4.0 * paso)
                        bloques.add(z)
                    }
                }
            }
        }

        fun resultado(): Resultado? {
            fun lu(z: Double) = -0.691 + 10 * log10(z)
            val abs = bloques.filter { it > 0.0 && lu(it) > -70.0 }
            if (abs.isEmpty()) return null
            val umbral = lu(abs.average()) - 10.0
            val rel = abs.filter { lu(it) > umbral }
            if (rel.isEmpty()) return null
            val lufs = lu(rel.average())
            if (lufs.isNaN() || lufs.isInfinite()) return null
            return Resultado(lufs, REFERENCIA_LUFS - lufs, pico)
        }
    }

    fun textoGanancia(r: Resultado) = String.format(java.util.Locale.US, "%.2f dB", r.gananciaDb)
    fun textoPico(r: Resultado) = String.format(java.util.Locale.US, "%.6f", r.pico)

    /** Ganancia lineal a aplicar: la de ReplayGain, sin dejar que el pico medido pase de 1,0 (guarda contra picos). */
    fun linealSegura(gananciaDb: Double, pico: Double): Double {
        val g = 10.0.pow(gananciaDb.coerceIn(-30.0, 15.0) / 20.0)
        return if (pico > 0.0) minOf(g, 1.0 / pico) else g
    }
}
