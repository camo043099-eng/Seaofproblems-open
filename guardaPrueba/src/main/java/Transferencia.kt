package app.seaofproblems.guardaprueba

import android.media.MediaExtractor
import android.media.MediaFormat
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

internal data class Opcion(val url: HttpUrl, val tipo: String, val bytes: Long, val etiqueta: String?, val detalle: String) {
    val resumen get() = "${url.host} · $tipo · $detalle${"%.2f".format(bytes / 1000000.0)} MB"
}

internal object Transferencia {
    private val cliente = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .connectTimeout(6,TimeUnit.SECONDS).readTimeout(15,TimeUnit.SECONDS)
        .dns(object : Dns {
            override fun lookup(hostname: String) = Dns.SYSTEM.lookup(hostname).also { lista ->
                require(lista.none { it.isLoopbackAddress || it.isAnyLocalAddress || it.isSiteLocalAddress ||
                    it.isLinkLocalAddress || it.isMulticastAddress ||
                    (it.address.size == 16 && (it.address.first().toInt() and 254) == 252) })
            }
        }).build()
    private val rango = Regex("""bytes (\d+)-(\d+)/(\d+)""")
    private fun rango(r: Response, desde: Long): Pair<Long,Long> {
        val m = requireNotNull(rango.matchEntire(r.header("Content-Range").orEmpty()))
        val (a,b,t) = m.destructured
        val fin = b.toLong()
        val total = t.toLong()
        require(a.toLong() == desde && fin in desde until total)
        return fin to total
    }
    private fun peticion(url: HttpUrl) = Request.Builder().url(url).header("Accept-Encoding","identity")
    fun sondear(texto: String): Opcion {
        val url = texto.toHttpUrl()
        require(url.isHttps && url.username.isEmpty() && url.password.isEmpty() && url.fragment == null)
        val llamada = cliente.newCall(peticion(url).header("Range","bytes=0-4095").build())
        llamada.timeout().timeout(15,TimeUnit.SECONDS)
        return llamada.execute().use { r ->
            require(r.code == 200 || r.code == 206)
            val body = checkNotNull(r.body)
            val total = if (r.code == 206) rango(r,0).second else body.contentLength()
            require(total in 42L..8_000_000_000L)
            val cab = body.source().readByteArray(42L)
            val firma = String(cab,0,4,Charsets.US_ASCII)
            var detalle = ""
            val tipo = when {
                firma == "fLaC" -> {
                    require((cab[4].toInt() and 127)==0 && cab[5].toInt()==0 && cab[6].toInt()==0 && cab[7].toInt()==34)
                    val v = java.nio.ByteBuffer.wrap(cab,18,8).long
                    val hz = v ushr 44
                    val bits = ((v ushr 36) and 31) + 1
                    val muestras = v and 0xfffffffffL
                    require(hz in 1L..655350L && bits in 4L..32L && muestras >= hz)
                    detalle = "$bits bits · $hz Hz · ≈${(total * 8.0 * hz / muestras / 1000).toLong()} kbps · "
                    "FLAC"
                }
                firma == "OggS" && String(cab,Charsets.ISO_8859_1).contains("OpusHead") -> "Opus"
                String(cab,4,4,Charsets.US_ASCII) == "ftyp" ->
                    if (String(cab,8,4,Charsets.US_ASCII).startsWith("M4A")) "M4A" else "MP4"
                else -> error("Formato incompatible")
            }
            Opcion(url,tipo,total,r.header("ETag")?.takeIf { it.startsWith('"') && it.endsWith('"') },detalle)
        }
    }

    fun recibir(dir: File, o: Opcion, avance: (Long, Long) -> Unit): File {
        val id = MessageDigest.getInstance("SHA-256").digest("${o.url}|${o.etiqueta}|${o.bytes}".toByteArray())
            .joinToString("") { "%02x".format(it) }
        val f = File(dir,"$id.part")
        val inicio = if (o.etiqueta != null && f.length() in 1 until o.bytes) f.length() else 0L
        val req = peticion(o.url)
        if (inicio > 0) req.header("Range","bytes=$inicio-").header("If-Range",checkNotNull(o.etiqueta))
        cliente.newCall(req.build()).execute().use { r ->
            require(r.code == 200 || (r.code == 206 && inicio > 0))
            if (o.etiqueta != null) require(r.header("ETag") == o.etiqueta)
            val continuar = r.code == 206
            if (continuar) require(rango(r,inicio) == (o.bytes-1 to o.bytes))
            val desde = if (continuar) inicio else 0L
            val cuerpo = checkNotNull(r.body)
            require(cuerpo.contentLength() == -1L || cuerpo.contentLength() == o.bytes-desde)
            val t = android.os.SystemClock.elapsedRealtime()
            var n = desde
            var anterior = -300L
            FileOutputStream(f,continuar).use { out ->
                val buf = ByteArray(65536)
                val entrada = cuerpo.byteStream()
                while (true) {
                    val leidos = entrada.read(buf)
                    if (leidos < 0) break
                    n += leidos
                    require(n <= o.bytes)
                    out.write(buf,0,leidos)
                    val ms = (android.os.SystemClock.elapsedRealtime()-t).coerceAtLeast(1)
                    if (ms-anterior >= 250 || n == o.bytes) {
                        anterior = ms
                        avance(n,(n-desde)/ms)
                    }
                }
            }
            check(n == o.bytes)
        }
        return f
    }

    fun formato(f: File, o: Opcion): Pair<String,String> {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(f.absolutePath)
            val pistas = (0 until extractor.trackCount).map { extractor.getTrackFormat(it) }
            val tipos = pistas.mapNotNull { it.getString(MediaFormat.KEY_MIME) }
            require(pistas.any { it.containsKey(MediaFormat.KEY_DURATION) && it.getLong(MediaFormat.KEY_DURATION)>0 })
            return when (o.tipo) {
                "FLAC" -> {
                    require("audio/flac" in tipos && f.inputStream().use { val cab = ByteArray(4); it.read(cab) == 4 && String(cab) == "fLaC" })
                    "flac" to "audio/flac"
                }
                "Opus" -> { require("audio/opus" in tipos); "ogg" to "audio/ogg" }
                else -> if (tipos.any { it.startsWith("video/") }) "mp4" to "video/mp4"
                    else { require(tipos.any { it.startsWith("audio/") }); "m4a" to "audio/mp4" }
            }
        } finally { extractor.release() }
    }
}
