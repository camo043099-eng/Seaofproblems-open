package app.seaofproblems

import android.net.Uri
import android.os.SystemClock
import android.util.Base64
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSpec
import java.nio.channels.FileChannel
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.util.UUID

internal fun prepararMasUhd(pos: Long, fin: Long, duracion: Long, bytes: Long, limite: Long): Boolean =
    pos > 0 && fin > pos && fin - pos < 12000 && fin + 500 < duracion && bytes <= limite / 2

/** El índice ISO-BMFF proporciona tiempos reales, incluso para audio de duración variable. */
internal fun tiemposSabr(init: ByteArray): List<Long> {
    val b = ByteBuffer.wrap(init)
    while (b.remaining() >= 8) {
        val size = b.int
        require(size in 8..(b.remaining() + 4))
        val end = b.position() + size - 4
        if (b.int == 0x73696478) { // sidx
            b.limit(end)
            val version = b.int ushr 24
            require(version <= 1)
            b.int // reference_ID
            val scale = b.int.toLong()
            require(scale > 0)
            var time = if (version == 0) b.int.toLong() and 0xffffffffL else b.long
            if (version == 0) b.int else b.long
            b.short
            val count = b.short.toInt() and 65535
            require(count in 1..20000 && count * 12 <= b.remaining())
            fun ms(): Long {
                require(time in 0..Long.MAX_VALUE / 1000)
                return time * 1000 / scale
            }
            return buildList {
                add(ms())
                repeat(count) {
                    require(b.int > 0)
                    time += b.int.toLong() and 0xffffffffL
                    b.int
                    require(ms() > last())
                    add(ms())
                }
            }
        }
        b.position(end)
    }
    throw ProtocoloInvalido("sin_indice")
}

internal fun pistasMoviles(f: FichaFuente, techo: Int?, admiteCodec: (PistaFuente) -> Boolean = { false }): List<PistaFuente> {
    val pistas = f.pistas.filter { it.adaptativa && it.tasa > 0 }
    val audio = pistas.filter { it.mime.startsWith("audio/mp4") && "mp4a" in it.mime }
        .maxWith(compareBy<PistaFuente> { it.idioma?.substringBefore('.')?.substringBefore('-') == "es" }
            .thenBy { it.tasa })
    val video = pistas.filter { it.mime.startsWith("video/mp4") && it.ancho > 0 &&
        it.alto in 1..(techo ?: 1080) && ("avc1" in it.mime || admiteCodec(it)) }
        .maxWith(compareBy<PistaFuente> { it.alto }.thenBy { "avc1" in it.mime }.thenBy { it.tasa })
    return listOf(audio, video)
}

/** Un par de pistas por sesión. Solo se pide red cuando Media3 consume un segmento. */
internal class PuenteSabr(
    private var f: FichaFuente, private val pistas: List<PistaFuente>, private var prueba: ByteArray,
    private var red: TransporteSabr, private val carpeta: File, private var version: String,
    private var esperando: (Int) -> Unit, private var vigente: () -> Boolean
) {
    private val clave = UUID.randomUUID().toString()
    private val init = mutableMapOf<Int, ByteArray>()
    private val uhd = pistas.any { it.alto > 1080 }
    private val limite = (if (uhd) 96L else 16L) * 1024 * 1024
    private val partes = linkedMapOf<Pair<Int,Long>, ByteBuffer>()
    private var proxima = 0L
    private var destinoPendiente: String? = null
    private var saltos = 0
    private var ultimoRechazo: Long? = null
    private var sesion = nueva()
    private var lista = false

    private fun nueva() = SesionSabr(f.id, pistas.map { FormatoSabr(it.itag,it.modificado,it.etiquetas) },
        Base64.decode(requireNotNull(f.configuracion), Base64.URL_SAFE), prueba, carpeta,
        PoTokenPropio.MWEB_CLIENT_ID, version, uhd = uhd, redirigir = { destino ->
            comprobarSabr(++saltos <= 3, "redirecciones")
            destinoPendiente = destino
        }) { parte, archivo ->
        EnsayoSabr.verificarMp4(archivo, parte.inicio)
        if (parte.inicio) {
            comprobarSabr(archivo.length() <= 1048576, "indice_grande")
            init[parte.itag] = archivo.readBytes()
        } else {
            comprobarSabr(archivo.length() in 1..limite, "segmento_grande")
            while (partes.values.sumOf { it.capacity().toLong() } + archivo.length() > limite || partes.size >= 32)
                partes.remove(partes.keys.first())
            // El archivo temporal se borra al salir. El mapa sigue siendo legible mientras haya lectores.
            partes[parte.itag to parte.desde] = if (uhd) archivo.inputStream().use {
                it.channel.map(FileChannel.MapMode.READ_ONLY, 0, archivo.length())
            } else ByteBuffer.wrap(archivo.readBytes())
        }
    }

    private fun pedir(ms: Long) {
        while (true) {
            if (!lista && !vigente()) throw InterruptedException()
            val resta = proxima - SystemClock.elapsedRealtime()
            if (resta <= 0) break
            if (!lista && resta >= 1000) esperando(((resta + 999) / 1000).toInt())
            Thread.sleep(minOf(resta, 1000))
        }
        var realineada = false
        var intentos = 0
        while (true) {
            try {
                destinoPendiente = null
                red.post(sesion.peticion(ms)) { sesion.recibir(it) }
                destinoPendiente?.let { destino ->
                    // UMP 43 cambia el servidor. RedSabr exige HTTPS y valida host, puerto y ruta.
                    val origen = "https://m.youtube.com"
                    val siguiente = RedSabr(destino, PoTokenPropio.userAgentMweb(), origen, "$origen/", uhd = uhd)
                    red.close()
                    red = siguiente
                    if (BuildConfig.DEBUG) android.util.Log.i("SopRelevo", "cambio_servidor=$saltos")
                }
                break
            } catch (e: ProtocoloInvalido) {
                if (e.fase == "discontinuidad" && !realineada && ms > 0 && sesion.espera == 0L) {
                    // Descartar la respuesta incompleta y solicitar una vez desde el segmento requerido.
                    realineada = true
                    partes.clear()
                    sesion = nueva()
                    if (BuildConfig.DEBUG) android.util.Log.i("SopRelevo", "realinear posMs=$ms")
                    continue
                }
                // Estado 3 pide otra prueba de contenido. No reiniciar una espera del servidor.
                if (e.fase != "autorizacion_3" || !lista || sesion.espera > 0 || intentos >= 2 ||
                    (intentos == 0 && ultimoRechazo?.let { ms - it < 60000 } == true)) throw e
                if (Thread.currentThread().isInterrupted) throw InterruptedException()
                ultimoRechazo = ms
                intentos++
                renovarSesion()
                android.util.Log.i("SopRelevo", "renovacion_sabr posMs=$ms intento=$intentos")
            }
        }
        proxima = SystemClock.elapsedRealtime() + sesion.espera
        if (BuildConfig.DEBUG && sesion.espera > 0)
            android.util.Log.i("SopPerfil", "esperaServidorMs=${sesion.espera} apertura=${!lista}")
    }

    // Un visitante nuevo necesita su propia ficha, configuración y destino.
    private fun renovarSesion() {
        val traza = TrazaSesion()
        val par = PoTokenPropio.parMovil(f.id, traza, renovar = true)
        val ficha = FichaDirecta(traza, true) { _, json ->
            PoTokenPropio.inyectarEnPlayerRequest(json, par)
        }.ficha(f.id)
        comprobarSabr(!ficha.directo && ficha.duracion == f.duracion && pistas.all { p ->
            ficha.pistas.any { it.itag == p.itag && it.modificado == p.modificado &&
                it.mime == p.mime && it.etiquetas == p.etiquetas && it.idioma == p.idioma }
        }, "pista_cambiada")
        val origen = "https://m.youtube.com"
        val destino = ResolvedorN.transformarUrl(requireNotNull(ficha.destinoSabr))
        val nuevaRed = RedSabr(destino, PoTokenPropio.userAgentMweb(), origen, "$origen/", uhd = uhd)
        red.close()
        red = nuevaRed
        saltos = 0
        f = ficha
        version = traza.versionMovil ?: PoTokenPropio.MWEB_CLIENT_VERSION
        prueba = Base64.decode(par.streamingDataPoToken, Base64.URL_SAFE)
        sesion = nueva()
    }

    fun manifiesto(posicionMs: Long = 0L): Uri {
        var rondas = 0
        while (init.size < 2 || !pistas.all { p -> partes.keys.any { it.first == p.itag } }) {
            comprobarSabr(++rondas <= 8, "sin_medios")
            // Al cambiar de calidad, no anunciar intervalos del inicio como contiguos al punto actual.
            pedir(posicionMs)
        }
        // Mantener la fuente anterior jugando mientras se prepara margen para las dos pistas.
        if (uhd && posicionMs > 0) {
            var extras = 0
            while (extras < 2 && sesion.espera == 0L && vigente() &&
                prepararMasUhd(posicionMs, sesion.hasta(), (f.duracion ?: 0L) * 1000,
                    partes.values.sumOf { it.capacity().toLong() }, limite)) {
                val anterior = sesion.hasta()
                pedir(posicionMs)
                extras++
                if (sesion.hasta() <= anterior) break
            }
            if (BuildConfig.DEBUG) android.util.Log.i("SopVideo", "preparada pos=$posicionMs hasta=${sesion.hasta()} extras=$extras")
        }
        val xml = buildString {
            append("""<MPD xmlns="urn:mpeg:dash:schema:mpd:2011" type="static" mediaPresentationDuration="PT${f.duracion}S" minBufferTime="PT2S"><Period>""")
            for (p in pistas) {
                val tiempos = tiemposSabr(init.getValue(p.itag))
                val codec = p.mime.substringAfter("codecs=\"").substringBefore('"')
                require(codec.matches(Regex("[a-zA-Z0-9.]+")))
                val extra = if (p.alto > 0) """width="${p.ancho}" height="${p.alto}"""" else ""
                val idioma = p.idioma?.substringBefore('.')?.takeIf { it.matches(Regex("[a-zA-Z-]+")) }
                val lang = idioma?.let { """lang="$it"""" }.orEmpty()
                append("""<AdaptationSet mimeType="${p.mime.substringBefore(';')}" $lang><Representation id="${p.itag}" bandwidth="${p.tasa}" codecs="$codec" $extra>""")
                val base = "sopsabr://$clave/${p.itag}/"
                append("""<SegmentTemplate timescale="1000" initialization="${base}init" media="${base}${'$'}Time${'$'}"><SegmentTimeline>""")
                for (i in 1 until tiempos.size) append("""<S t="${tiempos[i-1]}" d="${tiempos[i]-tiempos[i-1]}"/>""")
                append("</SegmentTimeline></SegmentTemplate></Representation></AdaptationSet>")
            }
            append("</Period></MPD>")
        }
        lista = true
        esperando = {}
        vigente = { true }
        synchronized(activos) {
            activos[clave] = this
            if (activos.size > 2) activos.remove(activos.keys.first())?.red?.close()
        }
        return Uri.parse("data:application/dash+xml;base64," + Base64.encodeToString(xml.toByteArray(), Base64.NO_WRAP))
    }

    @Synchronized private fun leer(uri: Uri): ByteBuffer {
        val itag = uri.pathSegments.first().toInt()
        val nombre = uri.lastPathSegment
        if (nombre == "init") return ByteBuffer.wrap(init.getValue(itag))
        val ms = requireNotNull(nombre).toLong()
        fun buscar() = partes.entries.firstOrNull { it.key.first == itag && kotlin.math.abs(it.key.second-ms) <= 5 }?.value
        buscar()?.let { return it }
        if (ms < sesion.hasta()-5 || ms > sesion.hasta()+15000) {
            partes.clear()
            sesion = nueva()
        }
        repeat(8) {
            pedir(ms)
            buscar()?.let { return it }
        }
        throw ProtocoloInvalido("segmento_ausente")
    }

    companion object {
        private val activos = linkedMapOf<String, PuenteSabr>()
        fun fuente(uri: Uri): BaseDataSource {
            val puente = synchronized(activos) { activos[uri.host] } ?: throw IOException("Sesión vencida")
            try {
                return FuenteSegmento(puente.leer(uri))
            } catch (e: Exception) {
                if (BuildConfig.DEBUG) android.util.Log.i("SopRelevo",
                    "segmento fase=${(e as? ProtocoloInvalido)?.fase ?: e.javaClass.simpleName} ms=${uri.lastPathSegment?.toLongOrNull()}")
                throw IOException("Segmento no disponible", e)
            }
        }
    }
}

/** Cada lector tiene cursores independientes, incluso tras un seek o reintento parcial. */
private class FuenteSegmento(private val segmento: ByteBuffer) : BaseDataSource(false) {
    private var uri: Uri? = null
    private val datos = segmento.asReadOnlyBuffer()

    override fun open(dataSpec: DataSpec): Long {
        transferInitializing(dataSpec)
        datos.clear()
        if (dataSpec.position !in 0..datos.limit().toLong()) throw IOException("Rango fuera del segmento")
        datos.position(dataSpec.position.toInt())
        if (dataSpec.length in 0 until datos.remaining().toLong())
            datos.limit(datos.position() + dataSpec.length.toInt())
        uri = dataSpec.uri
        transferStarted(dataSpec)
        return datos.remaining().toLong()
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (!datos.hasRemaining()) return androidx.media3.common.C.RESULT_END_OF_INPUT
        val n = minOf(length, datos.remaining())
        datos.get(buffer, offset, n)
        bytesTransferred(n)
        return n
    }

    override fun getUri() = uri
    override fun close() {
        if (uri != null) {
            uri = null
            transferEnded()
        }
    }
}
