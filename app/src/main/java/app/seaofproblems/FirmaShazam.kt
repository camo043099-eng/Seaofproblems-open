package app.seaofproblems

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import java.util.zip.CRC32
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.sin

/**
 * Huella de audio: de PCM de 16 bits, mono y 16 kHz a la cadena `data:audio/vnd.shazam.sig;base64,…`.
 * Kotlin puro (sin Android) para poder probarse en el equipo. Pasos: ventana de Hanning de 2048 muestras con salto de 128,
 * FFT, magnitudes, detección de picos contra vecinos en frecuencia y en el tiempo, reparto en cuatro bandas
 * (250–520, 520–1450, 1450–3500, 3500–5500 Hz) y empaquetado binario (cabecera + CRC32 + bandas).
 */
object FirmaShazam {
    const val FRECUENCIA = 16000
    const val PREFIJO = "data:audio/vnd.shazam.sig;base64,"
    private const val VENTANA = 2048
    private const val SALTO = 128
    private const val ANILLO = 256
    private const val RETRASO = 46
    private const val MAGIA1 = 0xCAFE2580L
    private const val MAGIA2 = 0x94119C00L
    private val BANDAS = arrayOf(250.0 to 520.0, 520.0 to 1450.0, 1450.0 to 3500.0, 3500.0 to 5500.0)
    private val VECINOS_FREQ = intArrayOf(-10, -7, -4, -3, 1, 2, 5, 8)
    private val VECINOS_TIEMPO = intArrayOf(-53, -45, -91, -84, -77, -70, -63, -56, -42, -35, -28, -21, -14, -7)

    class Pico(val pasada: Int, val banda: Int, val magnitud: Int, val bin: Int)

    /** De PCM mono a `origen` Hz al de 16 kHz: promedio por ventana (sirve de filtro paso bajo). Usa solo las primeras `n` muestras. */
    fun remuestrear(pcm: ShortArray, n: Int, origen: Int): ShortArray {
        if (origen == FRECUENCIA) return pcm.copyOf(n)
        val razon = origen.toDouble() / FRECUENCIA
        val salida = ShortArray((n / razon).toInt())
        for (i in salida.indices) {
            val a = (i * razon).toInt(); val b = minOf(n, maxOf(a + 1, ((i + 1) * razon).toInt()))
            var suma = 0L
            for (k in a until b) suma += pcm[k]
            salida[i] = (suma / (b - a)).toShort()
        }
        return salida
    }

    /** Firma completa lista para enviar. */
    fun generar(pcm: ShortArray): String =
        PREFIJO + Base64.getEncoder().encodeToString(codificar(picos(pcm), pcm.size))

    // ---------- Picos ----------
    private val hanning = DoubleArray(VENTANA) { 0.5 - 0.5 * cos(2.0 * PI * (it + 1) / (VENTANA + 1)) }

    fun picos(pcm: ShortArray): List<Pico> {
        val salida = ArrayList<Pico>()
        val fft = arrayOfNulls<DoubleArray>(ANILLO)       // magnitudes tal cual
        val esparcido = arrayOfNulls<DoubleArray>(ANILLO) // con la ventaja de los vecinos, para comparar
        val re = DoubleArray(VENTANA); val im = DoubleArray(VENTANA)
        var n = 0
        var inicio = 0
        while (inicio + VENTANA <= pcm.size) {
            for (i in 0 until VENTANA) { re[i] = pcm[inicio + i] * hanning[i]; im[i] = 0.0 }
            fft(re, im)
            val m = DoubleArray(VENTANA / 2 + 1) { maxOf((re[it] * re[it] + im[it] * im[it]) / (1 shl 17), 1e-10) }
            fft[n % ANILLO] = m
            // esparcir en frecuencia (3 contenedores hacia adelante) y hacia atrás en el tiempo (1, 3 y 6 cuadros)
            val s = DoubleArray(m.size) { i -> maxOf(m[i], if (i + 1 < m.size) m[i + 1] else 0.0, if (i + 2 < m.size) m[i + 2] else 0.0) }
            esparcido[n % ANILLO] = s
            for (atras in intArrayOf(1, 3, 6)) {
                val previo = if (n - atras >= 0) esparcido[(n - atras) % ANILLO] else null
                if (previo != null) for (i in s.indices) if (s[i] > previo[i]) previo[i] = s[i]
            }
            if (n >= RETRASO) buscarPicos(n - RETRASO, fft, esparcido, salida)
            n++; inicio += SALTO
        }
        return salida
    }

    private fun buscarPicos(cuadro: Int, fft: Array<DoubleArray?>, esp: Array<DoubleArray?>, salida: MutableList<Pico>) {
        val m = fft[cuadro % ANILLO] ?: return
        val hzPorBin = FRECUENCIA.toDouble() / VENTANA
        for (bin in 10 until 1015) {
            val hz = bin * hzPorBin
            val banda = BANDAS.indexOfFirst { hz >= it.first && hz < it.second }
            if (banda < 0) continue
            val v = m[bin]
            if (v < 1.0 / 64 || v < m[bin - 1]) continue
            if (VECINOS_FREQ.any { d -> v <= m[(bin + d).coerceIn(0, m.size - 1)] && d != 0 && bin + d in 0 until m.size }) continue
            var mayor = true
            for (d in VECINOS_TIEMPO) {
                val c = cuadro + d
                if (c < 0) continue
                val otro = esp[c % ANILLO] ?: continue
                if (v <= otro[bin]) { mayor = false; break }
            }
            if (!mayor) continue
            val dato1 = ln(maxOf(m[bin - 1], 1.0 / 64)); val dato2 = ln(maxOf(v, 1.0 / 64)); val dato3 = ln(maxOf(m[bin + 1], 1.0 / 64))
            val var1 = dato2 * 2 - dato1 - dato3
            val var2 = if (var1 != 0.0) (dato3 - dato1) * 32 / var1 else 0.0
            val fino = (bin * 64 + var2.toInt()).coerceIn(0, 0xFFFF)
            val mag = (dato2 * 1477.3 + 6144).toInt().coerceIn(0, 0xFFFF)
            salida.add(Pico(cuadro, banda, mag, fino))
        }
    }

    // FFT radix-2 en sitio
    private fun fft(re: DoubleArray, im: DoubleArray) {
        val n = re.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
            j = j xor bit
            if (i < j) { val a = re[i]; re[i] = re[j]; re[j] = a; val b = im[i]; im[i] = im[j]; im[j] = b }
        }
        var largo = 2
        while (largo <= n) {
            val ang = -2.0 * PI / largo
            val wr = cos(ang); val wi = sin(ang)
            var i = 0
            while (i < n) {
                var cr = 1.0; var ci = 0.0
                for (k in 0 until largo / 2) {
                    val ur = re[i + k]; val ui = im[i + k]
                    val vr = re[i + k + largo / 2] * cr - im[i + k + largo / 2] * ci
                    val vi = re[i + k + largo / 2] * ci + im[i + k + largo / 2] * cr
                    re[i + k] = ur + vr; im[i + k] = ui + vi
                    re[i + k + largo / 2] = ur - vr; im[i + k + largo / 2] = ui - vi
                    val t = cr * wr - ci * wi; ci = cr * wi + ci * wr; cr = t
                }
                i += largo
            }
            largo = largo shl 1
        }
    }

    // ---------- Formato binario ----------
    fun codificar(picos: List<Pico>, muestras: Int): ByteArray {
        val cuerpo = ByteBuffer.allocate(8 + picos.size * 12 + BANDAS.size * 16 + 64).order(ByteOrder.LITTLE_ENDIAN)
        for (b in BANDAS.indices) {
            val deBanda = picos.filter { it.banda == b }.sortedWith(compareBy({ it.pasada }, { it.bin }))
            if (deBanda.isEmpty()) continue
            val c = ByteBuffer.allocate(deBanda.size * 9 + 16).order(ByteOrder.LITTLE_ENDIAN)
            var previa = 0
            for (p in deBanda) {
                if (p.pasada - previa >= 255) { c.put(0xFF.toByte()); c.putInt(p.pasada); previa = p.pasada }
                c.put((p.pasada - previa).toByte())
                c.putShort(p.magnitud.toShort()); c.putShort(p.bin.toShort())
                previa = p.pasada
            }
            val util = c.position()
            val relleno = (4 - util % 4) % 4
            cuerpo.putInt((0x60030040L + b).toInt()); cuerpo.putInt(util)
            cuerpo.put(c.array(), 0, util); repeat(relleno) { cuerpo.put(0) }
        }
        val bandas = cuerpo.array().copyOf(cuerpo.position())
        val total = 48 + 8 + bandas.size
        val sal = ByteBuffer.allocate(total).order(ByteOrder.LITTLE_ENDIAN)
        sal.putInt(MAGIA1.toInt()); sal.putInt(0)                 // el CRC se completa al final
        sal.putInt(total - 48)
        sal.putInt(MAGIA2.toInt())
        sal.putInt(0); sal.putInt(0); sal.putInt(0)
        sal.putInt(3 shl 27)                                       // 16 kHz
        sal.putInt(0); sal.putInt(0)
        sal.putInt(muestras + (FRECUENCIA * 0.24).toInt())
        sal.putInt((15 shl 19) + 0x40000)
        sal.putInt(0x40000000); sal.putInt(bandas.size)
        sal.put(bandas)
        val bytes = sal.array()
        val crc = CRC32().apply { update(bytes, 8, bytes.size - 8) }.value
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).putInt(4, crc.toInt())
        return bytes
    }
}
