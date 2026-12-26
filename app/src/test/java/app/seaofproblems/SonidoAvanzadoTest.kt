package app.seaofproblems

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * SOP, bloque 2: «Volumen estable» y «Voces claras» dentro del motor (EqProcesador), con señales de nivel conocido.
 * Mide lo que sale en dBFS (media cuadrática) por tramos, como se mediría con un medidor.
 */
class SonidoAvanzadoTest {
    private val hz = 44100

    @After fun apagar() {
        EqProcesador.estable = false
        EqProcesador.voces = false
        EqProcesador.noche = false
        EqProcesador.nocheAuto = false
        EqProcesador.rgLineal = 1.0
    }

    /** Pasa [entrada] (intercalada, [canales]) por un motor nuevo, en bloques de 1024 cuadros, y devuelve lo que sale. */
    private fun pasar(entrada: FloatArray, canales: Int = 2): FloatArray {
        val p = EqProcesador()
        p.configure(AudioProcessor.AudioFormat(hz, canales, C.ENCODING_PCM_FLOAT))
        p.flush()
        val salida = FloatArray(entrada.size)
        var hecho = 0
        var i = 0
        val bloque = 1024 * canales
        while (i < entrada.size) {
            val n = minOf(bloque, entrada.size - i)
            val b = ByteBuffer.allocateDirect(n * 4).order(ByteOrder.LITTLE_ENDIAN)
            for (k in 0 until n) b.putFloat(entrada[i + k])
            b.flip()
            p.queueInput(b)
            val o = p.output.order(ByteOrder.nativeOrder())
            while (o.hasRemaining()) salida[hecho++] = o.getFloat()
            i += n
        }
        assertEquals(entrada.size, hecho)
        return salida
    }

    /** Un tono de [f] Hz y amplitud [a] durante [seg] segundos; [lado] = true lo pone en contrafase (solo en los lados). */
    private fun tono(f: Double, a: Double, seg: Double, lado: Boolean = false): FloatArray {
        val n = (hz * seg).toInt()
        val x = FloatArray(n * 2)
        for (k in 0 until n) {
            val v = (a * sin(2 * PI * f * k / hz)).toFloat()
            x[2 * k] = v; x[2 * k + 1] = if (lado) -v else v
        }
        return x
    }

    /** Media cuadrática en dBFS del tramo [desde, hasta) en segundos. */
    private fun dbfs(x: FloatArray, desde: Double, hasta: Double): Double {
        val a = (desde * hz).toInt() * 2; val b = (hasta * hz).toInt() * 2
        var s = 0.0
        for (k in a until b) s += x[k].toDouble() * x[k]
        return 10 * log10(s / (b - a))
    }

    @Test fun apagadosNoTocanNada() {
        val x = tono(1000.0, 0.3, 1.0)
        val y = pasar(x)
        for (k in x.indices) assertEquals(x[k], y[k], 0f)
    }

    @Test fun volumenEstableAcercaLoBajoYLoFuerte() {
        EqProcesador.estable = true
        val bajo = tono(1000.0, 0.04, 10.0)    // ≈ −31 dBFS
        val alto = tono(1000.0, 0.7, 10.0)     // ≈ −6 dBFS
        val y = pasar(bajo + alto)
        val entradaBajo = dbfs(bajo + alto, 8.0, 10.0); val entradaAlto = dbfs(bajo + alto, 18.0, 20.0)
        val salidaBajo = dbfs(y, 8.0, 10.0); val salidaAlto = dbfs(y, 18.0, 20.0)
        println("Volumen estable: bajo %.1f → %.1f dBFS; alto %.1f → %.1f dBFS; distancia %.1f → %.1f dB"
            .format(entradaBajo, salidaBajo, entradaAlto, salidaAlto, entradaAlto - entradaBajo, salidaAlto - salidaBajo))
        assertTrue("lo bajo sube", salidaBajo - entradaBajo > 8.0)
        assertTrue("lo fuerte baja", entradaAlto - salidaAlto > 8.0)
        assertTrue("la distancia se achica", salidaAlto - salidaBajo < 8.0)
        // Justo tras el salto, lo que se escape lo recoge el limitador: nada pasa de 1,0
        val a = 10 * hz * 2; val b = (10.5 * hz).toInt() * 2
        var pico = 0f
        for (k in a until b) pico = maxOf(pico, abs(y[k]))
        // Y cuánto dura apretado contra el limitador (por encima de 0,92, donde empieza a doblar)
        var ultimo = a
        for (k in a until b) if (abs(y[k]) > 0.92f) ultimo = k
        val apretadoMs = (ultimo - a) / 2 * 1000.0 / hz
        println("Volumen estable: pico en el primer medio segundo tras el salto %.3f; contra el limitador %.0f ms".format(pico, apretadoMs))
        assertTrue(pico <= 1.0f)
        assertTrue("el limitador solo recoge el golpe", apretadoMs < 60.0)
    }

    @Test fun volumenEstableNoSubeElSilencio() {
        EqProcesador.estable = true
        val casiNada = tono(1000.0, 0.001, 6.0)   // ≈ −63 dBFS: por debajo de la puerta
        val y = pasar(casiNada)
        val d = dbfs(y, 4.0, 6.0) - dbfs(casiNada, 4.0, 6.0)
        println("Volumen estable en el silencio: %+.2f dB".format(d))
        assertTrue(abs(d) < 1.0)
    }

    @Test fun vocesClarasRealzanElCentroYDejanLosLados() {
        EqProcesador.voces = true
        val centro = tono(2500.0, 0.1, 2.0); val lados = tono(2500.0, 0.1, 2.0, lado = true); val grave = tono(100.0, 0.1, 2.0)
        val dCentro = dbfs(pasar(centro), 1.0, 2.0) - dbfs(centro, 1.0, 2.0)
        val dLados = dbfs(pasar(lados), 1.0, 2.0) - dbfs(lados, 1.0, 2.0)
        val dGrave = dbfs(pasar(grave), 1.0, 2.0) - dbfs(grave, 1.0, 2.0)
        println("Voces claras: voz en el centro %+.1f dB; lo de los lados %+.2f dB; grave del centro %+.1f dB".format(dCentro, dLados, dGrave))
        assertTrue(dCentro in 4.0..7.0)
        assertTrue(abs(dLados) < 0.3)
        assertTrue(dGrave in -5.0..-2.0)
    }

    @Test fun enMonoTambien() {
        EqProcesador.voces = true
        val n = hz * 2
        val x = FloatArray(n) { (0.1 * sin(2 * PI * 2500.0 * it / hz)).toFloat() }
        val y = pasar(x, canales = 1)
        var si = 0.0; var so = 0.0
        for (k in hz until n) { si += x[k].toDouble() * x[k]; so += y[k].toDouble() * y[k] }
        val d = 10 * log10(so / si)
        println("Voces claras en mono: %+.1f dB".format(d))
        assertTrue(d in 4.0..7.0)
    }

    @Test fun cambioDePistaNoExplotaAlInicio() {
        EqProcesador.estable = true
        val p = EqProcesador()
        p.configure(AudioProcessor.AudioFormat(hz, 2, C.ENCODING_PCM_FLOAT))
        p.flush()
        fun correr(entrada: FloatArray): FloatArray {
            val out = FloatArray(entrada.size)
            var hecho = 0; var i = 0; val blk = 1024 * 2
            while (i < entrada.size) {
                val n = minOf(blk, entrada.size - i)
                val b = ByteBuffer.allocateDirect(n * 4).order(ByteOrder.LITTLE_ENDIAN)
                for (k in 0 until n) b.putFloat(entrada[i + k])
                b.flip(); p.queueInput(b)
                val o = p.output.order(ByteOrder.nativeOrder())
                while (o.hasRemaining()) out[hecho++] = o.getFloat()
                i += n
            }
            return out
        }
        // Pista 1 muy suave (sube ganancia hacia +10 dB)
        correr(tono(1000.0, 0.03, 6.0))
        // Cambio de pista (flush y aviso de transición de cola)
        EqProcesador.alCambiarPista()
        p.flush()
        // Pista 2 muy fuerte: no puede explotar en los primeros milisegundos
        val y2 = correr(tono(1000.0, 0.85, 1.0))
        val primeros50Ms = (0.05 * hz).toInt() * 2
        var pico = 0f
        for (k in 0 until primeros50Ms) pico = maxOf(pico, abs(y2[k]))
        assertTrue("El arranque de pista fuerte no debe explotar (pico=$pico)", pico < 0.35f)
    }
}
