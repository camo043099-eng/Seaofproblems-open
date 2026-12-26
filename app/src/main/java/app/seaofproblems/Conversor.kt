package app.seaofproblems

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import com.github.axet.lamejni.Lame
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.nio.ByteOrder

/**
 * Conversión de audio sin FFmpeg: decodifica con MediaCodec del sistema a PCM de 16 bits y codifica
 *  - MP3 con LAME (libmp3lame vía lamejni), VBR V0 (≈245 kbps de media), calidad máxima;
 *  - FLAC con un codificador propio (predictores fijos + Rice), sin pérdidas respecto al PCM decodificado.
 * Ninguna conversión mejora la fuente: solo la envuelve en el formato pedido.
 */
object Conversor {
    class Pcm(val canales: Int, val frecuencia: Int)

    /** Decodifica [entrada] y entrega bloques de PCM16 intercalado. */
    private fun decodificar(entrada: File, alFormato: (Pcm) -> Unit, alBloque: (ShortArray, Int) -> Unit, alProgreso: (Int) -> Unit) =
        decodificarDe({ it.setDataSource(entrada.absolutePath) }, alFormato, alBloque, alProgreso)

    /** [maxUs] > 0 corta la decodificación pasado ese punto (para muestras). */
    private fun decodificarDe(abrir: (MediaExtractor) -> Unit, alFormato: (Pcm) -> Unit, alBloque: (ShortArray, Int) -> Unit, alProgreso: (Int) -> Unit, maxUs: Long = 0L, inicioFrac: Double = 0.0) {
        val ex = MediaExtractor().apply { abrir(this) }
        var pista = -1
        for (i in 0 until ex.trackCount) if (ex.getTrackFormat(i).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) { pista = i; break }
        if (pista < 0) { ex.release(); throw IOException("Sin pista de audio") }
        ex.selectTrack(pista)
        val fmt = ex.getTrackFormat(pista)
        val duracion = if (fmt.containsKey(MediaFormat.KEY_DURATION)) fmt.getLong(MediaFormat.KEY_DURATION) else 0L
        if (inicioFrac > 0.0 && duracion > 0) ex.seekTo((duracion * inicioFrac).toLong(), MediaExtractor.SEEK_TO_CLOSEST_SYNC)
        val mime = fmt.getString(MediaFormat.KEY_MIME) ?: return
        val dec = MediaCodec.createDecoderByType(mime)
        dec.configure(fmt, null, null, 0)
        dec.start()
        val info = MediaCodec.BufferInfo()
        var finEntrada = false
        var finSalida = false
        var avisado = false
        var ultimoPct = -1
        var t0 = -1L
        try {
            while (!finSalida) {
                if (!finEntrada) {
                    val i = dec.dequeueInputBuffer(10_000)
                    if (i >= 0) {
                        val buf = dec.getInputBuffer(i)
                        if (buf == null) continue
                        val n = ex.readSampleData(buf, 0)
                        if (n < 0) { dec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); finEntrada = true }
                        else { dec.queueInputBuffer(i, 0, n, ex.sampleTime, 0); ex.advance() }
                    }
                }
                val o = dec.dequeueOutputBuffer(info, 10_000)
                when {
                    o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val f = dec.outputFormat
                        alFormato(Pcm(f.getInteger(MediaFormat.KEY_CHANNEL_COUNT), f.getInteger(MediaFormat.KEY_SAMPLE_RATE))); avisado = true
                    }
                    o >= 0 -> {
                        if (!avisado) {
                            val f = dec.outputFormat
                            alFormato(Pcm(f.getInteger(MediaFormat.KEY_CHANNEL_COUNT), f.getInteger(MediaFormat.KEY_SAMPLE_RATE))); avisado = true
                        }
                        if (info.size > 0) {
                            val bufSalida = dec.getOutputBuffer(o)
                            if (bufSalida == null) {
                                dec.releaseOutputBuffer(o, false)
                                continue
                            }
                            val bb = bufSalida.order(ByteOrder.LITTLE_ENDIAN)
                            bb.position(info.offset); bb.limit(info.offset + info.size)
                            val sh = ShortArray(info.size / 2)
                            bb.asShortBuffer().get(sh)
                            alBloque(sh, sh.size)
                            if (t0 < 0) t0 = info.presentationTimeUs
                            if (maxUs > 0 && info.presentationTimeUs - t0 >= maxUs) finSalida = true
                            if (duracion > 0) {
                                val pct = (info.presentationTimeUs * 100 / duracion).toInt().coerceIn(0, 100)
                                if (pct != ultimoPct) { ultimoPct = pct; alProgreso(pct) }
                            }
                        }
                        dec.releaseOutputBuffer(o, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) finSalida = true
                    }
                }
            }
        } finally {
            try { dec.stop() } catch (_: Exception) {}
            dec.release(); ex.release()
        }
    }

    /** Devuelve la sonoridad medida durante la conversión (Parte 36), o null si no se pudo medir. */
    fun aMp3(entrada: File, salida: File, alProgreso: (Int) -> Unit): Sonoridad.Resultado? {
        var lame: Lame? = null
        var total = 0L
        var medidor: Sonoridad.Medidor? = null
        salida.outputStream().buffered().use { out ->
            decodificar(entrada,
                { p -> lame = Lame().also { it.open(p.canales, p.frecuencia, 320, 0) }; medidor = Sonoridad.Medidor(p.canales, p.frecuencia) },
                { sh, n ->
                    val b = lame?.encode(sh, 0, n)
                    if (b != null) out.write(b)
                    total += n
                    try { medidor?.alimentar(sh, n) } catch (_: Exception) {}
                }, alProgreso)
            lame?.close()?.let { out.write(it) }
        }
        if (total == 0L) throw IOException("Audio vacío")
        return try { medidor?.resultado() } catch (_: Exception) { null }
    }

    /** Parte 37: muestra mono (promedio de canales) de ~[seg] s a partir de [inicioFrac] de la pista, en -1..1. null si no se pudo decodificar. */
    fun muestraMono(abrir: (MediaExtractor) -> Unit, inicioFrac: Double, seg: Int): Pair<FloatArray, Int>? = try {
        var canales = 2; var hz = 44100
        val acum = ArrayList<FloatArray>()
        var total = 0
        decodificarDe(abrir, { canales = it.canales; hz = it.frecuencia }, { sh, n ->
            val ca = maxOf(1, canales)
            val m = FloatArray(n / ca)
            for (i in m.indices) { var t = 0f; for (c in 0 until ca) t += sh[i * ca + c]; m[i] = t / ca / 32768f }
            acum.add(m); total += m.size
        }, {}, seg * 1_000_000L, inicioFrac)
        val salida = FloatArray(total); var p = 0
        for (b in acum) { System.arraycopy(b, 0, salida, p, b.size); p += b.size }
        if (total == 0) null else salida to hz
    } catch (_: Throwable) { null }

    /** Mide la sonoridad de cualquier fuente que MediaExtractor entienda (hasta [maxSeg] s). null si no se puede. */
    fun medir(abrir: (MediaExtractor) -> Unit, maxSeg: Int = 600): Sonoridad.Resultado? = try {
        var medidor: Sonoridad.Medidor? = null
        decodificarDe(abrir, { medidor = Sonoridad.Medidor(it.canales, it.frecuencia) }, { sh, n -> medidor?.alimentar(sh, n) }, {}, maxSeg * 1_000_000L)
        medidor?.resultado()
    } catch (_: Throwable) { null }

    /** Sonoridad + forma de onda en UNA pasada de decodificacion: la onda son [cubetas] picos normalizados (0..1) a lo largo de TODA la pista.
     *  Si la pista es mas larga que [maxSeg] la onda se descarta (no representaria la pista entera); la sonoridad se mide igual. */
    class SonoridadYOnda(val sonoridad: Sonoridad.Resultado?, val onda: FloatArray?)

    fun medirConOnda(abrir: (MediaExtractor) -> Unit, durSeg: Long, maxSeg: Int = 1800, cubetas: Int = 120, conSonoridad: Boolean = true): SonoridadYOnda = try {
        var medidor: Sonoridad.Medidor? = null
        var canales = 2; var hz = 44100
        val finos = ArrayList<Float>()
        var sumaCuad = 0.0
        var enBloque = 0
        var muestras = 0L
        val BLOQUE = 8192     // muestras (todos los canales) por pico fino
        decodificarDe(abrir, { if (conSonoridad) medidor = Sonoridad.Medidor(it.canales, it.frecuencia); canales = it.canales; hz = it.frecuencia }, { sh, n ->
            medidor?.alimentar(sh, n)
            muestras += n
            for (i in 0 until n) {
                val v = sh[i].toDouble() / 32768.0
                sumaCuad += v * v
                if (++enBloque >= BLOQUE) { finos.add(Math.sqrt(sumaCuad / enBloque).toFloat()); sumaCuad = 0.0; enBloque = 0 }
            }
        }, {}, maxSeg * 1_000_000L)
        if (enBloque > 0) finos.add(Math.sqrt(sumaCuad / enBloque).toFloat())
        val segDecod = muestras.toDouble() / (maxOf(1, canales) * hz)
        val completa = finos.isNotEmpty() && (durSeg <= 0 || segDecod >= durSeg * 0.95)
        val onda = if (!completa) null else {
            val salida = FloatArray(cubetas)
            for (k in 0 until cubetas) {
                val d = (k * finos.size.toLong() / cubetas).toInt()
                val h = maxOf(d + 1, ((k + 1) * finos.size.toLong() / cubetas).toInt())
                var m = 0f
                for (j in d until minOf(h, finos.size)) if (finos[j] > m) m = finos[j]
                salida[k] = m
            }
            val tope = (salida.maxOrNull() ?: 0f).takeIf { it > 0.0001f }
            // Energia (RMS) y no pico: en musica masterizada el pico es siempre el techo y la onda saldria plana. Un poco de contraste para que se vea la silueta.
            val minimo = salida.minOrNull() ?: 0f
            if (tope == null) null else FloatArray(cubetas) { Math.pow(((salida[it] - minimo * 0.6f) / (tope - minimo * 0.6f)).coerceIn(0f, 1f).toDouble(), 1.7).toFloat() }
        }
        SonoridadYOnda(try { medidor?.resultado() } catch (_: Exception) { null }, onda)
    } catch (_: Throwable) { SonoridadYOnda(null, null) }

    fun aFlac(entrada: File, salida: File, bits24: Boolean, imagen: ByteArray?, alProgreso: (Int) -> Unit): Sonoridad.Resultado? {
        val pcm = File(salida.parentFile, salida.name + ".pcm")
        var canales = 2
        var frecuencia = 44100
        var total = 0L
        var medidor: Sonoridad.Medidor? = null
        var resultado: Sonoridad.Resultado? = null
        try {
            pcm.outputStream().buffered().use { tmp ->
                decodificar(entrada, { canales = it.canales; frecuencia = it.frecuencia; medidor = Sonoridad.Medidor(it.canales, it.frecuencia) }, { sh, n ->
                    val b = ByteArray(n * 2)
                    for (i in 0 until n) { b[2 * i] = sh[i].toByte(); b[2 * i + 1] = (sh[i].toInt() shr 8).toByte() }
                    tmp.write(b); total += n
                    try { medidor?.alimentar(sh, n) } catch (_: Exception) {}
                }, alProgreso)
            }
            resultado = try { medidor?.resultado() } catch (_: Exception) { null }
            if (total == 0L) throw IOException("Audio vacío")
            if (canales > 2) throw IOException("FLAC: más de 2 canales no soportado")
            salida.outputStream().buffered().use { out ->
                val rg = resultado?.let { listOf("REPLAYGAIN_TRACK_GAIN" to Sonoridad.textoGanancia(it), "REPLAYGAIN_TRACK_PEAK" to Sonoridad.textoPico(it)) } ?: emptyList()
                Flac(out, canales, frecuencia, if (bits24) 24 else 16, total / canales, imagen, rg).escribir(pcm)
            }
        } finally { pcm.delete() }
        return resultado
    }

    // ------------------------------------------------------------------ FLAC
    private class Bits(val out: ByteArrayOutputStream = ByteArrayOutputStream()) {
        private var acum = 0L
        private var n = 0
        fun poner(valor: Long, bits: Int) {
            for (i in bits - 1 downTo 0) {
                acum = (acum shl 1) or ((valor shr i) and 1L); n++
                if (n == 8) { out.write(acum.toInt() and 255); acum = 0; n = 0 }
            }
        }
        fun alinear() { while (n != 0) poner(0, 1) }
        fun bytes(): ByteArray { alinear(); return out.toByteArray() }
    }

    private fun crc8(b: ByteArray, len: Int): Int {
        var c = 0
        for (i in 0 until len) { c = c xor (b[i].toInt() and 255); repeat(8) { c = if (c and 0x80 != 0) ((c shl 1) xor 0x07) and 255 else (c shl 1) and 255 } }
        return c
    }

    private fun crc16(b: ByteArray, len: Int): Int {
        var c = 0
        for (i in 0 until len) { c = c xor ((b[i].toInt() and 255) shl 8); repeat(8) { c = if (c and 0x8000 != 0) ((c shl 1) xor 0x8005) and 0xFFFF else (c shl 1) and 0xFFFF } }
        return c
    }

    private class Flac(val out: OutputStream, val canales: Int, val frecuencia: Int, val bps: Int, val muestras: Long, val imagen: ByteArray?, val comentarios: List<Pair<String, String>> = emptyList()) {
        val bloque = 4096

        fun escribir(pcm: File) {
            cabecera()
            val porBloque = bloque * canales
            val raw = ByteArray(porBloque * 2)
            var frame = 0L
            pcm.inputStream().buffered().use { inp ->
                while (true) {
                    var leidos = 0
                    while (leidos < raw.size) { val r = inp.read(raw, leidos, raw.size - leidos); if (r < 0) break; leidos += r }
                    if (leidos < 2 * canales) break
                    val n = leidos / 2 / canales
                    val ch = Array(canales) { IntArray(n) }
                    for (i in 0 until n) for (c in 0 until canales) {
                        val k = (i * canales + c) * 2
                        val s = (raw[k].toInt() and 255) or (raw[k + 1].toInt() shl 8)   // con signo
                        ch[c][i] = if (bps == 24) s shl 8 else s
                    }
                    out.write(trama(ch, n, frame++))
                    if (leidos < raw.size) break
                }
            }
            out.flush()
        }

        fun cabecera() {
            out.write("fLaC".toByteArray())
            val si = Bits()
            si.poner(bloque.toLong(), 16); si.poner(bloque.toLong(), 16)
            si.poner(0, 24); si.poner(0, 24)
            si.poner(frecuencia.toLong(), 20); si.poner((canales - 1).toLong(), 3); si.poner((bps - 1).toLong(), 5)
            si.poner(muestras, 36)
            for (i in 0 until 16) si.poner(0, 8)                       // MD5 desconocido
            val hayImg = imagen != null
            val hayCom = comentarios.isNotEmpty()
            out.write((if (hayImg || hayCom) 0 else 0x80) or 0); out.write(0); out.write(0); out.write(34)
            out.write(si.bytes())
            if (hayCom) {
                val vc = Etiquetas.bloqueVorbis(comentarios)
                out.write((if (hayImg) 0 else 0x80) or 4); out.write(vc.size ushr 16); out.write(vc.size ushr 8); out.write(vc.size)
                out.write(vc)
            }
            if (imagen != null) {
                val mime = (if (imagen.isNotEmpty() && imagen[0] == 0x89.toByte()) "image/png" else "image/jpeg").toByteArray()
                val b = ByteArrayOutputStream()
                fun u32(v: Int) { b.write(v ushr 24); b.write(v ushr 16); b.write(v ushr 8); b.write(v) }
                u32(3); u32(mime.size); b.write(mime); u32(0); u32(0); u32(0); u32(0); u32(0); u32(imagen.size); b.write(imagen)
                val tam = b.size()
                out.write(0x80 or 6); out.write(tam ushr 16); out.write(tam ushr 8); out.write(tam)
                out.write(b.toByteArray())
            }
        }

        fun trama(ch: Array<IntArray>, n: Int, numero: Long): ByteArray {
            val h = Bits()
            h.poner(0xFFF8, 16)                                          // sincronía + tamaño fijo
            val codBloque = if (n == bloque) 12 else 7
            h.poner(codBloque.toLong(), 4); h.poner(0, 4)                // frecuencia y tamaño de muestra: de STREAMINFO
            h.poner((canales - 1).toLong(), 4); h.poner(0, 4)
            // número de trama en UTF-8
            when {
                numero < 0x80 -> h.poner(numero, 8)
                numero < 0x800 -> { h.poner(0xC0L or (numero shr 6), 8); h.poner(0x80L or (numero and 0x3F), 8) }
                else -> { h.poner(0xE0L or (numero shr 12), 8); h.poner(0x80L or ((numero shr 6) and 0x3F), 8); h.poner(0x80L or (numero and 0x3F), 8) }
            }
            if (codBloque == 7) h.poner((n - 1).toLong(), 16)
            val cab = h.bytes()
            val todo = ByteArrayOutputStream()
            todo.write(cab); todo.write(crc8(cab, cab.size))
            val sf = Bits()
            for (c in 0 until canales) subtrama(sf, ch[c], n)
            todo.write(sf.bytes())
            val parcial = todo.toByteArray()
            val c16 = crc16(parcial, parcial.size)
            todo.write(c16 ushr 8); todo.write(c16 and 255)
            return todo.toByteArray()
        }

        fun subtrama(w: Bits, x: IntArray, n: Int) {
            var mejorOrden = -1
            var mejorCoste = Long.MAX_VALUE
            var mejorK = 0
            var mejorRes: IntArray? = null
            if (n > 8) for (orden in 0..4) {
                val res = IntArray(n - orden)
                for (i in orden until n) {
                    val p = when (orden) {
                        0 -> 0L
                        1 -> x[i - 1].toLong()
                        2 -> 2L * x[i - 1] - x[i - 2]
                        3 -> 3L * x[i - 1] - 3L * x[i - 2] + x[i - 3]
                        else -> 4L * x[i - 1] - 6L * x[i - 2] + 4L * x[i - 3] - x[i - 4]
                    }
                    val r = x[i] - p
                    if (r > Int.MAX_VALUE || r < Int.MIN_VALUE) { res[i - orden] = Int.MAX_VALUE } else res[i - orden] = r.toInt()
                }
                var suma = 0L
                for (r in res) suma += ((r.toLong() shl 1) xor (r.toLong() shr 63))
                val media = suma / res.size
                var k = 0
                while (k < 14 && (1L shl (k + 1)) <= media) k++
                var coste = res.size.toLong() * (k + 1)
                for (r in res) coste += (((r.toLong() shl 1) xor (r.toLong() shr 63)) shr k)
                coste += orden.toLong() * bps
                if (coste < mejorCoste) { mejorCoste = coste; mejorOrden = orden; mejorK = k; mejorRes = res }
            }
            if (mejorOrden < 0 || mejorCoste > n.toLong() * bps) {           // literal
                w.poner(2, 8)                                               // 0 + tipo 000001 + sin bits desperdiciados
                for (i in 0 until n) w.poner(x[i].toLong() and ((1L shl bps) - 1), bps)
                return
            }
            w.poner((0x08 or mejorOrden).toLong() shl 1, 8)                // 0 + 001ooo + 0
            for (i in 0 until mejorOrden) w.poner(x[i].toLong() and ((1L shl bps) - 1), bps)
            w.poner(0, 2); w.poner(0, 4); w.poner(mejorK.toLong(), 4)
            val resFinal = mejorRes ?: return
            for (r in resFinal) {
                val u = (r.toLong() shl 1) xor (r.toLong() shr 63)
                val q = u shr mejorK
                var z = q
                while (z >= 32) { w.poner(0, 32); z -= 32 }
                if (z > 0) w.poner(0, z.toInt())
                w.poner(1, 1)
                if (mejorK > 0) w.poner(u and ((1L shl mejorK) - 1), mejorK)
            }
        }
    }
}
