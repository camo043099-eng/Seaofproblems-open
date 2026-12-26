package app.seaofproblems

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.sqrt

/** Parte 37: señales sintéticas con techo conocido (como el de un MP3/AAC convertido a FLAC) frente a banda completa. */
class EspectroTest {
    private val hz = 44100

    /** Muchas sinusoides de fase aleatoria entre 60 Hz y [techoHz], amplitud ∝ 1/√f (tipo música), más un suelo de ruido de ≈ −100 dBFS. */
    private fun senal(techoHz: Double, segundos: Int = 12): FloatArray {
        val r = java.util.Random(7)
        val n = hz * segundos
        val frecs = generateSequence(60.0) { it + 43.0 }.takeWhile { it < techoHz }.toList()
        val fases = DoubleArray(frecs.size) { r.nextDouble() * 2 * PI }
        val amps = DoubleArray(frecs.size) { 1.0 / sqrt(frecs[it]) }
        val norma = 0.25 / amps.sumOf { it }
        val x = FloatArray(n)
        for (i in 0 until n) {
            var v = 0.0
            val t = i.toDouble() / hz
            for (k in frecs.indices) v += amps[k] * sin(2 * PI * frecs[k] * t + fases[k])
            x[i] = (v * norma * 6 + r.nextGaussian() * 1e-5).toFloat()
        }
        return x
    }

    @Test fun techo16kHzEsPosibleTranscodificado() {
        val m = Espectro.analizar(senal(16_000.0), hz * 12, hz)
        println("techo 16 kHz -> corte=${m.corteHz} ${m.veredicto}")
        assertEquals(Espectro.POSIBLE_TRANSCODIFICADO, m.veredicto)
        assertTrue("corte ${m.corteHz}", m.corteHz in 15_000..16_500)
    }

    @Test fun techo20500EsVerificado() {
        val m = Espectro.analizar(senal(20_500.0), hz * 12, hz)
        println("techo 20.5 kHz -> corte=${m.corteHz} ${m.veredicto}")
        assertEquals(Espectro.VERIFICADO, m.veredicto)
        assertTrue("corte ${m.corteHz}", m.corteHz in 19_500..21_200)
    }

    @Test fun techo17500QuedaEnMedio() {
        val m = Espectro.analizar(senal(17_500.0), hz * 12, hz)
        println("techo 17.5 kHz -> corte=${m.corteHz} ${m.veredicto}")
        assertEquals(Espectro.NO_CONCLUYENTE, m.veredicto)
    }

    @Test fun bandaCompletaEsVerificado() {
        val m = Espectro.analizar(senal(21_900.0), hz * 12, hz)
        println("banda completa -> corte=${m.corteHz} ${m.veredicto}")
        assertEquals(Espectro.VERIFICADO, m.veredicto)
    }

    @Test fun muestraCortaOSilencioNoConcluye() {
        assertEquals(Espectro.NO_CONCLUYENTE, Espectro.analizar(FloatArray(hz * 12), hz * 12, hz).veredicto)
        assertEquals(Espectro.NO_CONCLUYENTE, Espectro.analizar(FloatArray(1000), 1000, hz).veredicto)
    }
}
