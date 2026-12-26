package app.seaofproblems

import android.media.MediaExtractor
import android.media.MediaFormat
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Unión SIN recodificar de un video VP9 (u otro códec) y un audio Opus en un contenedor Matroska (.mkv).
 * Android no trae muxer MKV, así que se escribe a mano: cabecera EBML, Info, Tracks, Cues (índice de búsqueda) y
 * Clusters con SimpleBlocks. Las muestras se copian tal cual.
 */
object Mkv {
    private class Cola(val ex: MediaExtractor, val pista: Int, val numero: Int, val esVideo: Boolean) {
        var tiempoMs: Long = -1
        fun avanzar() { tiempoMs = if (ex.sampleTime < 0) -1 else ex.sampleTime / 1000 }
    }

    private fun id(v: Long): ByteArray { // identificadores EBML: se escriben con sus bytes tal cual
        var n = 1
        while (n < 4 && (v shr (8 * n)) != 0L) n++
        return ByteArray(n) { (v shr (8 * (n - 1 - it))).toByte() }
    }

    private fun tam(n: Long): ByteArray { // tamaño mínimo en vint
        var len = 1
        while (len < 8 && n >= (1L shl (7 * len)) - 1) len++
        val out = ByteArray(len)
        val v = n or (1L shl (7 * len))
        for (i in 0 until len) out[i] = (v shr (8 * (len - 1 - i))).toByte()
        return out
    }

    private fun tam8(n: Long): ByteArray = ByteArray(8) { if (it == 0) 0x01 else (n shr (8 * (7 - it))).toByte() }

    private fun elem(i: Long, datos: ByteArray, fijo: Boolean = false) = id(i) + (if (fijo) tam8(datos.size.toLong()) else tam(datos.size.toLong())) + datos
    private fun uint(i: Long, v: Long): ByteArray {
        var n = 1
        while (n < 8 && (v ushr (8 * n)) != 0L) n++
        return elem(i, ByteArray(n) { (v ushr (8 * (n - 1 - it))).toByte() })
    }
    private fun uintFijo4(i: Long, v: Long) = elem(i, ByteArray(4) { (v ushr (8 * (3 - it))).toByte() })
    private fun cadena(i: Long, s: String) = elem(i, s.toByteArray(Charsets.US_ASCII))
    private fun flotante(i: Long, v: Double) = elem(i, ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN).putDouble(v).array())

    private fun leerCsd(f: MediaFormat, clave: String): ByteArray? =
        if (f.containsKey(clave)) f.getByteBuffer(clave)?.let { b -> ByteArray(b.remaining()).also { b.duplicate().get(it) } } else null

    fun unir(videoPath: String, audioPath: String, salida: File) {
        val exV = MediaExtractor().apply { setDataSource(videoPath) }
        val exA = MediaExtractor().apply { setDataSource(audioPath) }
        val temp = File(salida.parentFile, salida.name + ".clusters")
        try {
            var pv = -1; var pa = -1
            for (i in 0 until exV.trackCount) if (exV.getTrackFormat(i).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true) { pv = i; break }
            for (i in 0 until exA.trackCount) if (exA.getTrackFormat(i).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) { pa = i; break }
            if (pv < 0 || pa < 0) throw IOException("Faltan pistas de audio o video")
            val fv = exV.getTrackFormat(pv); val fa = exA.getTrackFormat(pa)
            val mimeV = fv.getString(MediaFormat.KEY_MIME)!!; val mimeA = fa.getString(MediaFormat.KEY_MIME)!!
            val codecV = when (mimeV) { "video/x-vnd.on2.vp9" -> "V_VP9"; "video/x-vnd.on2.vp8" -> "V_VP8"; else -> throw IOException("Códec de video no soportado en MKV: $mimeV") }
            if (mimeA != "audio/opus") throw IOException("Códec de audio no soportado en MKV: $mimeA")
            exV.selectTrack(pv); exA.selectTrack(pa)
            val duracionMs = maxOf(
                if (fv.containsKey(MediaFormat.KEY_DURATION)) fv.getLong(MediaFormat.KEY_DURATION) / 1000 else 0L,
                if (fa.containsKey(MediaFormat.KEY_DURATION)) fa.getLong(MediaFormat.KEY_DURATION) / 1000 else 0L)

            // ---------- Clusters a un archivo temporal, anotando dónde empieza cada fotograma clave ----------
            val colaV = Cola(exV, pv, 1, true).also { it.avanzar() }
            val colaA = Cola(exA, pa, 2, false).also { it.avanzar() }
            val cues = mutableListOf<Pair<Long, Long>>() // (tiempo ms, posición del cluster dentro del área de clusters)
            val buf = ByteBuffer.allocate(8 * 1024 * 1024)
            var posicion = 0L
            var cluster = ByteArrayOutputStream()
            var inicioCluster = -1L
            var clusterTieneClave = false
            var tiempoClave = 0L
            temp.outputStream().buffered().use { out ->
                fun cerrar() {
                    if (inicioCluster < 0) return
                    val cuerpo = cluster.toByteArray()
                    val bytes = elem(0x1F43B675L, uint(0xE7, inicioCluster) + cuerpo)
                    if (clusterTieneClave) cues.add(tiempoClave to posicion)
                    out.write(bytes); posicion += bytes.size
                    cluster = ByteArrayOutputStream(); inicioCluster = -1; clusterTieneClave = false
                }
                while (colaV.tiempoMs >= 0 || colaA.tiempoMs >= 0) {
                    val usar = when {
                        colaV.tiempoMs < 0 -> colaA
                        colaA.tiempoMs < 0 -> colaV
                        colaV.tiempoMs <= colaA.tiempoMs -> colaV
                        else -> colaA
                    }
                    buf.clear()
                    val n = usar.ex.readSampleData(buf, 0)
                    if (n < 0) { usar.tiempoMs = -1; continue }
                    val t = usar.tiempoMs
                    val clave = usar.ex.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0
                    if (inicioCluster < 0 || t - inicioCluster > 5000 || t < inicioCluster) { cerrar(); inicioCluster = maxOf(0, t) }
                    val rel = (t - inicioCluster).toInt()
                    val datos = ByteArray(n); buf.position(0); buf.get(datos, 0, n)
                    val bloque = byteArrayOf((0x80 or usar.numero).toByte(), (rel shr 8).toByte(), rel.toByte(), if (clave || !usar.esVideo) 0x80.toByte() else 0) + datos
                    cluster.write(elem(0xA3, bloque))
                    if (usar.esVideo && clave && !clusterTieneClave) { clusterTieneClave = true; tiempoClave = t }
                    usar.ex.advance(); usar.avanzar()
                }
                cerrar()
            }
            if (posicion == 0L) throw IOException("Sin datos para unir")

            // ---------- Cabecera ----------
            val ebml = elem(0x1A45DFA3L,
                uint(0x4286, 1) + uint(0x42F7, 1) + uint(0x42F2, 4) + uint(0x42F3, 8) + cadena(0x4282, "matroska") + uint(0x4287, 4) + uint(0x4285, 2))
            val info = elem(0x1549A966L, uint(0x2AD7B1, 1_000_000) + cadena(0x4D80, "SeaOfProblems") + cadena(0x5741, "SeaOfProblems") + flotante(0x4489, duracionMs.toDouble()))
            val anchoV = fv.getInteger(MediaFormat.KEY_WIDTH); val altoV = fv.getInteger(MediaFormat.KEY_HEIGHT)
            val pistaVideo = elem(0xAE, uint(0xD7, 1) + uint(0x73C5, 1) + uint(0x83, 1) + uint(0x9C, 0) + cadena(0x86, codecV) +
                elem(0xE0, uint(0xB0, anchoV.toLong()) + uint(0xBA, altoV.toLong())))
            val csdOpus = leerCsd(fa, "csd-0")
            val retardoNs = leerCsd(fa, "csd-1")?.let { ByteBuffer.wrap(it).order(ByteOrder.nativeOrder()).long } ?: 6_500_000L
            val precargaNs = leerCsd(fa, "csd-2")?.let { ByteBuffer.wrap(it).order(ByteOrder.nativeOrder()).long } ?: 80_000_000L
            val canales = fa.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            val pistaAudio = elem(0xAE, uint(0xD7, 2) + uint(0x73C5, 2) + uint(0x83, 2) + uint(0x9C, 0) + cadena(0x86, "A_OPUS") +
                (if (csdOpus != null) elem(0x63A2, csdOpus) else ByteArray(0)) + uint(0x56AA, retardoNs) + uint(0x56BB, precargaNs) +
                elem(0xE1, flotante(0xB5, 48000.0) + uint(0x9F, canales.toLong())))
            val tracks = elem(0x1654AE6BL, pistaVideo + pistaAudio)

            // El índice (Cues) va ANTES de los clusters: sus posiciones usan ancho fijo para conocer su tamaño de antemano
            val tamCues = 4 + 8 + cues.size * elemPuntoCue(0, 0).size
            val tamEncabezadoSeg = info.size + tracks.size + tamCues
            val puntos = ByteArrayOutputStream()
            for ((t, p) in cues) puntos.write(elemPuntoCue(t, tamEncabezadoSeg + p))
            val cuesBytes = elem(0x1C53BB6BL, puntos.toByteArray(), true)

            salida.outputStream().buffered().use { o ->
                o.write(ebml)
                o.write(id(0x18538067L)); o.write(byteArrayOf(0x01, -1, -1, -1, -1, -1, -1, -1)) // Segment, tamaño desconocido
                o.write(info); o.write(tracks); o.write(cuesBytes)
                temp.inputStream().buffered().use { it.copyTo(o) }
            }
        } finally {
            exV.release(); exA.release(); temp.delete()
        }
    }

    // CuePoint con todos los enteros de ancho fijo (4 bytes): tamaño constante
    private fun elemPuntoCue(tiempoMs: Long, posicion: Long): ByteArray =
        elem(0xBB, uintFijo4(0xB3, tiempoMs) + elem(0xB7, uint(0xF7, 1) + uintFijo4(0xF1, posicion)), true)
}
