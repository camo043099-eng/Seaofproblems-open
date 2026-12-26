package app.seaofproblems

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import app.seaofproblems.data.Http
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * Carátulas de las descargas: se baja la miniatura de MAYOR resolución que entrega el extractor y se incrusta en el archivo
 * de audio sin tocar el sonido (copia byte a byte del audio: solo se añade la imagen).
 *  - M4A/MP4: átomo «covr» dentro de moov/udta/meta/ilst (se reajustan los offsets de chunks si hace falta).
 *  - MP3: marco ID3v2.3 «APIC» al principio del archivo.
 */
object Caratulas {
    fun mejorUrl(miniaturas: List<org.schabi.newpipe.extractor.Image>?): String? =
        miniaturas?.filter { !it.url.isNullOrBlank() }?.maxWithOrNull(compareBy({ it.height }, { it.width }))?.url

    /**
     * Selector ÚNICO de miniatura por tamaño (Parte 42): la menor que cubra el ancho real de muestra ([anchoPx]);
     * si ninguna llega, la mayor. Sin esto, una miniatura pequeña se estira y se ve borrosa.
     */
    fun paraAncho(miniaturas: List<org.schabi.newpipe.extractor.Image>?, anchoPx: Int): String? {
        val v = miniaturas?.filter { !it.url.isNullOrBlank() } ?: return null
        if (v.isEmpty()) return null
        // Algunas fuentes no declaran ancho: se usa el alto (o el mayor de ambos) como medida
        fun medida(i: org.schabi.newpipe.extractor.Image) = maxOf(i.width, i.height)
        val conMedida = v.filter { medida(it) > 0 }
        if (conMedida.isEmpty()) return v.last().url
        return (conMedida.filter { medida(it) >= anchoPx }.minByOrNull { medida(it) } ?: conMedida.maxByOrNull { medida(it) })?.url
    }

    /** SoundCloud: «…-large.jpg» (100×100) → «…-t500x500.jpg». Solo para mostrar; quien lo use debe caer a la original si falla. */
    fun soundcloudGrande(url: String): String? =
        if (url.contains("sndcdn.com") && url.contains("-large.")) url.replace("-large.", "-t500x500.") else null

    /**
     * YouTube: «…/hqdefault.jpg» o «…/mqdefault.jpg» → «…/maxresdefault.jpg».
     * Quien lo use debe caer a la original si maxresdefault no existe (ej. HTTP 404).
     */
    fun youtubeGrande(url: String): String? {
        if (!url.contains("ytimg.com") && !url.contains("ggpht.com") && !url.contains("youtube.com")) return null
        return when {
            url.contains("/hqdefault.jpg") -> url.replace("/hqdefault.jpg", "/maxresdefault.jpg")
            url.contains("/mqdefault.jpg") -> url.replace("/mqdefault.jpg", "/maxresdefault.jpg")
            url.contains("/sddefault.jpg") -> url.replace("/sddefault.jpg", "/maxresdefault.jpg")
            url.contains("/default.jpg") -> url.replace("/default.jpg", "/maxresdefault.jpg")
            url.contains("/hqdefault.webp") -> url.replace("/hqdefault.webp", "/maxresdefault.jpg")
            url.contains("/mqdefault.webp") -> url.replace("/mqdefault.webp", "/maxresdefault.jpg")
            else -> null
        }
    }

    /** Identificador del video en una URL de YouTube (watch?v=, youtu.be/, shorts/, live/) o en una de sus miniaturas (/vi/ID/, /vi_webp/ID/). */
    fun idYoutube(url: String): String? {
        Regex("""/vi(?:_webp)?/([\w-]{11})/""").find(url)?.let { return it.groupValues[1] }
        if (!url.contains("youtube.com") && !url.contains("youtu.be")) return null
        Regex("""[?&]v=([\w-]{11})""").find(url)?.let { return it.groupValues[1] }
        Regex("""(?:youtu\.be/|/shorts/|/live/)([\w-]{11})""").find(url)?.let { return it.groupValues[1] }
        return null
    }

    /** Otras medidas de la miniatura del mismo video, de mejor a peor, por si la guardada ya no responde. */
    fun respaldosYoutube(url: String): List<String> {
        if (!url.contains("ytimg.com")) return emptyList()
        val id = idYoutube(url) ?: return emptyList()
        return listOf("sddefault", "hqdefault", "mqdefault", "default").map { "https://i.ytimg.com/vi/$id/$it.jpg" }
    }

    /**
     * Candidatas para la carátula GUARDADA, de mayor a menor: la más grande que sirve la fuente y sus versiones ampliadas conocidas
     * (YouTube maxres, SoundCloud 500, googleusercontent =w1080). Nunca la miniatura del renglón.
     */
    fun candidatasGrandes(miniaturas: List<org.schabi.newpipe.extractor.Image>?, alternativa: String? = null): List<String> {
        val base = mejorUrl(miniaturas) ?: alternativa ?: return emptyList()
        val lista = ArrayList<String>()
        fun ampliar(u: String) {
            youtubeGrande(u)?.let { lista += it }
            soundcloudGrande(u)?.let { lista += it }
            if (u.contains("googleusercontent.com") || u.contains("ggpht.com")) {
                val a = u.replace(Regex("=w\\d+-h\\d+"), "=w1080-h1080").replace(Regex("=s\\d+"), "=s1080")
                if (a != u) lista += a
            }
        }
        ampliar(base)
        lista += base
        alternativa?.let { ampliar(it) }
        return lista.distinct()
    }

    /** La mayor de las candidatas (se detiene en cuanto una llega a [minimoPx]); null si ninguna se baja. */
    fun mayorDe(candidatas: List<String>, minimoPx: Int = 640): Pair<ByteArray, Int>? {
        var mejor: Pair<ByteArray, Int>? = null
        for (u in candidatas) {
            val b = bytesDe(u) ?: continue
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(b, 0, b.size, o)
            val lado = maxOf(o.outWidth, o.outHeight)
            // Los marcadores de «no existe» de YouTube miden 120×90
            if (lado <= 120 && candidatas.size > 1) continue
            if (mejor == null || lado > mejor.second) mejor = b to lado
            if (lado >= minimoPx) break
        }
        return mejor
    }

    /** Bytes de la imagen, siempre como JPEG/PNG (WebP u otros se convierten a JPEG). */
    fun bytesDe(url: String?): ByteArray? {
        if (url.isNullOrBlank()) return null
        return try {
            val crudo = Http.cliente.newCall(Request.Builder().url(url).build()).execute().use { r ->
                if (!r.isSuccessful) null else r.body?.bytes()
            } ?: return null
            if (crudo.size !in 1..8_000_000) return null
            if (esJpeg(crudo) || esPng(crudo)) crudo else {
                val bmp = BitmapFactory.decodeByteArray(crudo, 0, crudo.size) ?: return null
                ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.JPEG, 92, it) }.toByteArray()
            }
        } catch (_: Exception) { null }
    }

    private fun esJpeg(b: ByteArray) = b.size > 3 && b[0] == 0xFF.toByte() && b[1] == 0xD8.toByte()
    private fun esPng(b: ByteArray) = b.size > 4 && b[0] == 0x89.toByte() && b[1] == 'P'.code.toByte()

    // ---------- verificación: la imagen quedó dentro y el archivo sigue siendo válido ----------
    fun tieneCaratula(f: File): Boolean = try {
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(f.absolutePath)
            r.embeddedPicture != null && (r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L) > 0L
        } finally { r.release() }
    } catch (_: Exception) { false }

    /** Incrusta la imagen. Si algo no cuadra (o la verificación falla) deja el archivo original intacto y devuelve false. */
    fun incrustar(archivo: File, imagen: ByteArray, extension: String): Boolean {
        val tmp = File(archivo.parentFile, archivo.name + ".tag")
        return try {
            val ok = when (extension.lowercase()) {
                "m4a", "mp4" -> escribirM4a(archivo, tmp, imagen)
                "mp3" -> escribirMp3(archivo, tmp, imagen)
                else -> false
            }
            if (ok && tieneCaratula(tmp)) { tmp.copyTo(archivo, overwrite = true); true } else false
        } catch (_: Throwable) { false } finally { tmp.delete() }
    }

    // ---------------- MP4 / M4A ----------------
    private fun u32(b: ByteArray, o: Int) = ((b[o].toInt() and 255) shl 24) or ((b[o + 1].toInt() and 255) shl 16) or ((b[o + 2].toInt() and 255) shl 8) or (b[o + 3].toInt() and 255)
    private fun be32(v: Int) = byteArrayOf((v ushr 24).toByte(), (v ushr 16).toByte(), (v ushr 8).toByte(), v.toByte())
    private fun caja(tipo: String, contenido: ByteArray) = be32(8 + contenido.size) + tipo.toByteArray(Charsets.ISO_8859_1) + contenido

    private fun escribirM4a(origen: File, destino: File, img: ByteArray): Boolean {
        val src = origen.readBytes()
        var pos = 0
        var moovOff = -1
        var moovSize = 0
        while (pos + 8 <= src.size) {
            var size = u32(src, pos)
            val tipo = String(src, pos + 4, 4, Charsets.ISO_8859_1)
            if (size == 1) {                                  // tamaño de 64 bits (mdat del muxer de Android)
                if (pos + 16 > src.size) return false
                var g = 0L
                for (k in 0 until 8) g = (g shl 8) or (src[pos + 8 + k].toLong() and 255)
                if (g < 16 || pos + g > src.size) return false
                size = g.toInt()
            } else if (size == 0) size = src.size - pos
            if (size < 8 || pos + size > src.size) return false
            if (tipo == "moov") { moovOff = pos; moovSize = size }
            pos += size
        }
        if (moovOff < 0) return false
        val hijos = ByteArrayOutputStream()
        var p = moovOff + 8
        val fin = moovOff + moovSize
        while (p + 8 <= fin) {
            val cs = u32(src, p)
            val ct = String(src, p + 4, 4, Charsets.ISO_8859_1)
            if (cs < 8 || p + cs > fin) return false
            if (ct != "udta") hijos.write(src, p, cs)        // un udta anterior se sustituye
            p += cs
        }
        val tipoImg = if (esPng(img)) 14 else 13
        val data = caja("data", be32(tipoImg) + be32(0) + img)
        val ilst = caja("ilst", caja("covr", data))
        val hdlr = caja("hdlr", ByteArray(4) + ByteArray(4) + "mdir".toByteArray() + "appl".toByteArray() + ByteArray(8) + ByteArray(1))
        val udta = caja("udta", caja("meta", ByteArray(4) + hdlr + ilst))
        val moovNuevo = caja("moov", hijos.toByteArray() + udta)
        val delta = moovNuevo.size - moovSize
        if (delta != 0) ajustarOffsets(moovNuevo, 8, moovNuevo.size, delta, moovOff + moovSize)
        destino.outputStream().use { o ->
            o.write(src, 0, moovOff); o.write(moovNuevo); o.write(src, moovOff + moovSize, src.size - (moovOff + moovSize))
        }
        return true
    }

    // Los offsets de chunk (stco/co64) que apuntan DESPUÉS de moov se desplazan lo que creció moov
    private fun ajustarOffsets(b: ByteArray, ini: Int, fin: Int, delta: Int, limite: Int) {
        var p = ini
        while (p + 8 <= fin) {
            val s = u32(b, p)
            val t = String(b, p + 4, 4, Charsets.ISO_8859_1)
            if (s < 8 || p + s > fin) return
            when (t) {
                "trak", "mdia", "minf", "stbl" -> ajustarOffsets(b, p + 8, p + s, delta, limite)
                "stco" -> {
                    val n = u32(b, p + 12)
                    for (i in 0 until n) {
                        val o = p + 16 + i * 4
                        val v = u32(b, o)
                        if (v >= limite) System.arraycopy(be32(v + delta), 0, b, o, 4)
                    }
                }
                "co64" -> {
                    val n = u32(b, p + 12)
                    for (i in 0 until n) {
                        val o = p + 16 + i * 8
                        var v = 0L
                        for (k in 0 until 8) v = (v shl 8) or (b[o + k].toLong() and 255)
                        if (v >= limite) {
                            v += delta
                            for (k in 0 until 8) b[o + k] = (v ushr (56 - 8 * k)).toByte()
                        }
                    }
                }
            }
            p += s
        }
    }

    // ---------------- MP3 (ID3v2.3, marco APIC) ----------------
    private fun escribirMp3(origen: File, destino: File, img: ByteArray): Boolean {
        val mime = (if (esPng(img)) "image/png" else "image/jpeg").toByteArray(Charsets.ISO_8859_1)
        val cuerpo = byteArrayOf(0) + mime + byteArrayOf(0) + byteArrayOf(3) + byteArrayOf(0) + img
        val orig = origen.readBytes()
        // Si ya trae una etiqueta ID3v2.3 se conservan sus marcos (ReplayGain, título...) y solo se sustituye la carátula
        val tag = Etiquetas.leerId3(orig)
        val previos = (tag?.marcos ?: emptyList()).filter { it.id != "APIC" }
        destino.writeBytes(Etiquetas.escribirId3(previos + Etiquetas.Marco("APIC", cuerpo), orig, tag?.inicioAudio ?: 0))
        return true
    }
}
