package app.seaofproblems

import android.content.Context
import android.net.Uri
import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import org.json.JSONArray
import org.json.JSONObject
import org.schabi.newpipe.extractor.MediaFormat
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.channel.ChannelInfo
import org.schabi.newpipe.extractor.channel.tabs.ChannelTabInfo
import org.schabi.newpipe.extractor.playlist.PlaylistInfo
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.AudioTrackType
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.Stream
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.extractor.stream.StreamType
import org.schabi.newpipe.extractor.stream.VideoStream

/**
 * TV nueva, pieza T3 (diseno/tv-nueva/DISENO.md): la elección del flujo para el reproductor de TV, con el extractor y la red de
 * siempre. Sigue el mismo orden que el reproductor del teléfono (la lista HLS del iPhone, el DASH propio, el progresivo y, al
 * final, lo que trae la fuente), sin tocar MainActivity: aquí solo está lo que necesita la TV.
 *
 * T4 suma lo de los menús: solo entra lo que el aparato puede reproducir (TvTecho), el DASH propio lleva todas las pistas de
 * audio (la preferida del perfil delante, como en el teléfono) y los subtítulos, y cada video dice qué calidades ofrece.
 */
@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
object TvFlujo {

    fun urlVideo(id: String) = "https://www.youtube.com/watch?v=$id"

    // E-038: cuando una dirección de pista da 403/410 a mitad, el renovador pide aquí las del mismo video recién resueltas
    init {
        Renovador.proveedor = { id -> pistasDe(StreamInfo.getInfo(ServiceList.YouTube, urlVideo(id))).associate { it.second to it.first } }
        // HLS: la lista maestra se pide de nuevo (y queda guardada fresca) y se baja la lista de la variante que hace falta
        Renovador.proveedorHls = { id -> HlsIos.olvidar(id); HlsIos.conCache(id)?.variantes?.associate { varianteHls(it) to it.uri } }
        Renovador.leer = { u ->
            app.seaofproblems.data.Http.cliente.newCall(okhttp3.Request.Builder().url(u).build()).execute()
                .use { r -> if (r.isSuccessful) r.body?.string() else null }
        }
    }

    /** La misma variante HLS en una lista fresca: altura, códecs y cuadros. */
    fun varianteHls(v: HlsIos.Variante) = "${v.alto}|${v.codecs}|${v.fps}"

    /** Las direcciones de pista del video (dirección e itag): las que usan el DASH propio y el progresivo. */
    private fun pistasDe(info: StreamInfo): List<Pair<String, Int>> = try {
        ((info.videoOnlyStreams ?: emptyList()) + (info.videoStreams ?: emptyList())).filter { it.isUrl && it.content.isNotBlank() }.map { it.content to it.itag } +
            (info.audioStreams ?: emptyList()).filter { it.isUrl && it.content.isNotBlank() }.map { it.content to it.itag }
    } catch (_: Throwable) { emptyList() }

    /** Los ajustes del perfil activo de SOP (los mismos archivos que usa el teléfono: «principal» sin sufijo). */
    fun prefsPerfil(ctx: Context, base: String): android.content.SharedPreferences {
        val activo = ctx.getSharedPreferences("perfiles", Context.MODE_PRIVATE).getString("activo", "principal") ?: "principal"
        return ctx.getSharedPreferences(if (activo == "principal") base else "${base}_$activo", Context.MODE_PRIVATE)
    }

    fun perfilActivo(ctx: Context): String =
        ctx.getSharedPreferences("perfiles", Context.MODE_PRIVATE).getString("activo", "principal") ?: "principal"

    /** El audio preferido del perfil (Ajustes del reproductor del teléfono): el doblaje en español si existe, o el original. */
    fun prefiereDoblaje(ctx: Context) = prefsPerfil(ctx, "audio").getString("preferido", "original") == "doblaje_es"

    /** Una calidad que el aparato puede reproducir: [alto] es el de la pista; [lado], el lado corto (el nombre: un Short de 1080 × 1920 es «1080p»). */
    class Calidad(val alto: Int, val lado: Int, val fps: Int, val hls: Boolean = false, val bps: Int = 0) {
        val nombre: String get() = "${lado}p" + (if (fps > 30) "$fps" else "") + (if (lado >= 2160) " · 4K" else "") +
            (if (hls) " · HLS" else "") + (if (bps > 0) " · " + mbps(bps) else "")
    }

    /** «5,2 Mbps», como las filas HLS del teléfono. */
    /**
     * Texto de la fuente listo para mostrar: sin el carácter de objeto (U+FFFC), que algunos títulos traen donde la fuente pone
     * un emoji o una imagen y que Android pinta como un recuadro «OBJ» (visto con «NOS ENAMORAMOS…», 2026-12-07), ni el de
     * reemplazo (U+FFFD), y sin espacios dobles que deja al quitarlos.
     */
    fun limpio(s: String): String =
        if (s.indexOf('\uFFFC') < 0 && s.indexOf('\uFFFD') < 0) s
        else s.replace("\uFFFC", "").replace("\uFFFD", "").replace(Regex("[ \t]{2,}"), " ").trim()

    fun mbps(bps: Int): String = String.format(java.util.Locale.US, "%.1f", bps / 1_000_000.0).replace('.', ',') + " Mbps"

    /**
     * Las filas HLS del menú de Calidad (decisión de SOP del 2026-12-07: «solo si el dispositivo lo puede mover»): como en el
     * teléfono, una por altura (la de más bitrate), AVC y VP9, pero solo las variantes que este aparato reproduce.
     */
    fun filasHls(ctx: Context, l: HlsIos.Lista): List<HlsIos.Variante> =
        l.variantes.filter { (it.codecs.startsWith("avc1") || it.codecs.startsWith("vp09")) && TvTecho.admite(ctx, it.codecs, it.ancho, it.alto, it.fps) }
            .groupBy { minOf(it.ancho, it.alto).takeIf { l -> l > 0 } ?: it.alto }.map { (_, g) -> g.maxByOrNull { it.bandwidth }!! }
            .sortedByDescending { minOf(it.ancho, it.alto).takeIf { l -> l > 0 } ?: it.alto }

    /** El nombre de una fila DASH, como en el teléfono: «1080p60 · VP9 · 3,2 Mbps» (con el lado corto, como las demás de la TV). */
    fun nombreFormato(v: VideoStream): String {
        val lado = minOf(v.width, v.height).takeIf { it > 0 } ?: v.height
        val c = (v.codec ?: "").lowercase()
        val codec = when {
            c.startsWith("av01") || c.startsWith("av1") -> "AV1"; c.startsWith("vp09") || c.startsWith("vp9") -> "VP9"
            c.startsWith("avc") -> "AVC"; c.startsWith("hev") || c.startsWith("hvc") -> "HEVC"; else -> v.format?.name ?: "?"
        }
        return "${lado}p" + (if (v.fps > 30) "${v.fps}" else "") + " · " + codec + if (v.bitrate > 0) " · " + mbps(v.bitrate) else ""
    }

    fun ladoDe(v: VideoStream): Int = minOf(v.width, v.height).takeIf { it > 0 } ?: v.height

    /** El nombre de una fila HLS: «1080p · HLS · 5,2 Mbps» (el lado corto, como las demás filas de la TV). */
    fun nombreHls(v: HlsIos.Variante): String {
        val lado = minOf(v.ancho, v.alto).takeIf { it > 0 } ?: v.alto
        return "${lado}p" + (if (v.fps > 30) "${v.fps}" else "") + " · HLS · " + mbps(v.bandwidth)
    }

    /** Un idioma de subtítulos: [etiqueta] en español («Inglés», «Español (automáticos)»). */
    class Subtitulo(val tag: String, val etiqueta: String, val url: String, val mime: String)

    /** Lo que suena: viene de la orden de la interfaz (id, tipo y título) y se completa con lo que dice el extractor. */
    data class Pista(
        val id: String,
        val titulo: String = "",
        val canal: String = "",
        val miniatura: String? = null,
        val duracionSeg: Long = 0L,
        val esShort: Boolean = false,
        val canalUrl: String = "",
        /** Pieza M1: la pista pertenece a una sesión de Música. Lo pone quien arma la cola en esa sesión (M1.2). */
        val esMusica: Boolean = false,
        /** B8 (AVANZADO): dirección HTTP en la red local del celular para reproducir música local en la TV sin subir archivos. */
        val urlLocal: String? = null,
        /** Música local: álbum de la etiqueta ("" si no trae). En una pista de la fuente va vacío. */
        val album: String = "",
        /** Música local: artista del álbum, si la etiqueta lo declara distinto del de la canción. */
        val artistaAlbum: String = "",
        /** Música local: año de la etiqueta (0 si no trae). */
        val anio: Int = 0
    ) {
        /** Suena desde el celular por la red de la casa: ruta dedicada, sin calidades ni recuperación de streaming. */
        val esLocal: Boolean get() = !urlLocal.isNullOrBlank()
        /** «Artista · Álbum» para pintar bajo el título (solo lo que exista). */
        val artistaYAlbum: String get() = listOf(canal, album).filter { it.isNotBlank() }.distinct().joinToString(" · ")
    }

    /** Una manera de abrir el video. Si una falla al reproducir, se pasa a la siguiente en el mismo segundo. */
    class Ruta(val nombre: String, val item: MediaItem, val vision: Boolean = false)

    /**
     * [calidades]: lo que este video ofrece y el aparato puede reproducir, de mayor a menor, sin contar «Bajar calidad» (en un
     * directo, vacía: las salen de sus pistas). [subtitulos]: un idioma por fila, como en el teléfono.
     */
    class Resuelto(val pista: Pista, val rutas: List<Ruta>, val vivo: Boolean, val relacionados: List<Pista>,
                   val calidades: List<Calidad> = emptyList(), val subtitulos: List<Subtitulo> = emptyList(),
                   val fuera: String = "", val avatar: String? = null,
                   /** Las filas HLS que el aparato reproduce (vacía si la lista no llegó a tiempo: el menú la vuelve a mirar). */
                   val hlsFilas: List<HlsIos.Variante> = emptyList(),
                   /** Arma el elemento que suena con una lista HLS de una sola variante (una fila HLS elegida en el menú). */
                   val conVariante: ((HlsIos.Lista, HlsIos.Variante) -> MediaItem)? = null,
                   /** Las filas DASH del menú, como en el teléfono: cada formato de video que el aparato reproduce. */
                   val formatos: List<VideoStream> = emptyList(),
                   /** La escalera de la Automática (una por altura): con una calidad del perfil, su fila sale marcada. */
                   val escalera: List<VideoStream> = emptyList(),
                   /** Arma el elemento que suena con el DASH propio de un solo formato (una fila DASH elegida en el menú). */
                   val conFormato: ((VideoStream) -> MediaItem?)? = null,
                   /** Los Me gusta del video, como los cuenta la fuente (< 0 si no los dice). */
                   val meGusta: Long = -1)

    private val preLock = Any()
    private val preMapa = LinkedHashMap<String, Pair<Int?, java.util.concurrent.FutureTask<Resuelto>>>(4)
    private val hiloPre = java.util.concurrent.Executors.newFixedThreadPool(2) { r ->
        Thread({ android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND); r.run() }, "tv-preflujo")
    }

    /** Pre-resuelve un Short en paralelo mientras arranca el reproductor o mientras suena el Short anterior (Frente O). */
    fun preResolver(ctx: Context, p: Pista, techo: Int?) {
        if (!p.esShort || p.id.isBlank() || p.esLocal) return
        val app = ctx.applicationContext
        val tarea = java.util.concurrent.FutureTask { resolver(app, p, techo) }
        val ejecutar = synchronized(preLock) {
            val ex = preMapa[p.id]
            if (ex != null && ex.first == techo) false
            else {
                while (preMapa.size >= 3) preMapa.keys.firstOrNull()?.let { preMapa.remove(it) }
                preMapa[p.id] = techo to tarea
                true
            }
        }
        if (ejecutar) hiloPre.execute(tarea)
    }

    /** Toma la resolución ya lanzada por [preResolver] (si coincide id y techo), o resuelve normal. */
    fun resolverReusando(ctx: Context, p: Pista, techo: Int?): Resuelto {
        val futura = if (!p.esShort) null else synchronized(preLock) {
            preMapa[p.id]?.takeIf { it.first == techo }?.also { preMapa.remove(p.id) }?.second
        }
        return if (futura != null) try { futura.get() } catch (e: java.util.concurrent.ExecutionException) { throw (e.cause ?: e) }
        else resolver(ctx, p, techo)
    }

    fun limpiarPreResueltos() {
        synchronized(preLock) {
            preMapa.values.forEach { (_, f) -> f.cancel(false) }
            preMapa.clear()
        }
    }

    /**
     * Resuelve el flujo de [p]. Va en un hilo aparte (red). [techo]: altura máxima («Bajar calidad»), o null sin tope.
     * Solo entran las calidades que este aparato puede reproducir (TvTecho).
     */
    fun resolver(ctx: Context, p: Pista, techo: Int?): Resuelto {
        // Ruta local dedicada: el archivo del celular tal cual, con sus metadatos. El techo («Bajar calidad») no
        // aplica: no hay calidades que bajar ni fuente de streaming a la que volver.
        if (p.esLocal) {
            val md = metadata(p)
            // Mime explícito desde la extensión que el celular pone en la ruta (/audio/<token>.flac): sin él,
            // con una ruta sin extensión el extractor se elige solo por olfato del contenido y un FLAC/MP3
            // con etiquetas delante puede no reconocerse. Formatos de Onda: FLAC, MP3, M4A, OGG, WAV (+AAC/Opus).
            val rutaLocal = p.urlLocal.orEmpty().substringBefore('?')
            val esVideoLocal = rutaLocal.contains("/video/") || !p.esMusica
            val extLocal = rutaLocal.substringAfterLast('.', "").lowercase()
            val mimeLocal = if (esVideoLocal) {
                when (extLocal) {
                    "mp4", "m4v", "mov" -> MimeTypes.VIDEO_MP4
                    "mkv" -> MimeTypes.VIDEO_MATROSKA
                    "webm" -> MimeTypes.VIDEO_WEBM
                    "ts" -> MimeTypes.VIDEO_MP2T
                    "3gp" -> MimeTypes.VIDEO_MP4
                    else -> null
                }
            } else {
                when (extLocal) {
                    "mp3" -> MimeTypes.AUDIO_MPEG
                    "flac" -> MimeTypes.AUDIO_FLAC
                    "m4a", "m4b", "mp4" -> MimeTypes.AUDIO_MP4
                    "aac" -> MimeTypes.AUDIO_AAC
                    "ogg", "oga" -> MimeTypes.AUDIO_OGG
                    "opus" -> MimeTypes.AUDIO_OPUS
                    "wav" -> MimeTypes.AUDIO_WAV
                    else -> null
                }
            }
            val itemLocal = MediaItem.Builder()
                .setUri(Uri.parse(p.urlLocal))
                .setMediaId(p.urlLocal.orEmpty())
                .apply { if (mimeLocal != null) setMimeType(mimeLocal) }
                .setMediaMetadata(md)
                .build()
            return Resuelto(p, listOf(Ruta("Red local", itemLocal)), vivo = false, relacionados = emptyList())
        }
        val app = ctx.applicationContext
        val url = urlVideo(p.id)
        // La lista HLS del iPhone se pide en paralelo (como en el teléfono; en un Short solo si ya estaba en la caché de la sesión)
        val cajaHls = arrayOfNulls<HlsIos.Lista>(1)
        val hiloHls = if (!p.esShort) Thread { cajaHls[0] = try { HlsIos.conCache(p.id) } catch (_: Throwable) { null } }.also { it.start() }
            else { cajaHls[0] = HlsIos.soloCache(p.id); null }
        val info = StreamInfo.getInfo(ServiceList.YouTube, url)
        Renovador.apuntar(p.id, pistasDe(info))
        try { hiloHls?.join(2500) } catch (_: InterruptedException) { }
        cajaHls[0]?.let { l -> Renovador.apuntarHls(p.id, l.variantes.map { it.uri to varianteHls(it) }) }

        val vivo = try { info.streamType == StreamType.LIVE_STREAM || info.streamType == StreamType.AUDIO_LIVE_STREAM } catch (_: Exception) { false }
        val titInfo = limpio(info.name ?: "")
        val titEntrada = limpio(p.titulo)
        val titFinal = if (titInfo.isNotBlank() && (titEntrada.isBlank() || Letras.esTituloGenerico(titEntrada))) titInfo else titEntrada.ifBlank { titInfo }
        val pista = p.copy(
            titulo = titFinal,
            canal = limpio(p.canal.ifBlank { info.uploaderName ?: "" }),
            miniatura = p.miniatura ?: try { info.thumbnails.maxByOrNull { it.height }?.url } catch (_: Exception) { null },
            duracionSeg = if (p.duracionSeg > 0) p.duracionSeg else maxOf(0L, info.duration),
            canalUrl = if (CuentaGoogle.idCanal(p.canalUrl) != null) p.canalUrl
                else try { info.uploaderUrl ?: "" } catch (_: Exception) { "" }.ifBlank { p.canalUrl }
        )
        recordarMetadatos(listOf(pista))
        val md = metadata(pista)
        val subs = if (vivo) emptyList() else subtitulos(info)
        // Fuera del DASH propio los subtítulos viajan aparte, en la misma orden (dentro del DASH van en el manifiesto)
        val configSubs = subs.map {
            MediaItem.SubtitleConfiguration.Builder(Uri.parse(it.url))
                .setMimeType(if (it.mime == "text/vtt") MimeTypes.TEXT_VTT else MimeTypes.APPLICATION_TTML).setLanguage(it.tag).build()
        }
        fun item(uri: Uri, mime: String?, conSubs: Boolean = true) = MediaItem.Builder().setUri(uri).setMediaId(url).setMediaMetadata(md)
            .apply { if (mime != null) setMimeType(mime); if (conSubs && configSubs.isNotEmpty()) setSubtitleConfigurations(configSubs) }.build()
        fun datos(mime: String, texto: String) = Uri.parse("data:$mime;base64," +
            android.util.Base64.encodeToString(texto.toByteArray(Charsets.UTF_8), android.util.Base64.NO_WRAP))

        val rutas = ArrayList<Ruta>()
        val calidades = ArrayList<Calidad>()
        var fuera = ""
        var formatos: List<VideoStream> = emptyList()
        var escaleraVideo: List<VideoStream> = emptyList()
        var conFormato: ((VideoStream) -> MediaItem?)? = null
        val hlsFuente = try { info.hlsUrl?.takeIf { it.isNotBlank() } } catch (_: Exception) { null }
        if (vivo) {
            // Un directo no tiene DASH propio ni progresivos: su fuente es la lista HLS (sus calidades salen de sus pistas)
            if (hlsFuente != null) rutas += Ruta("HLS en directo", item(Uri.parse(hlsFuente), MimeTypes.APPLICATION_M3U8, conSubs = false))
        } else {
            val doblaje = prefiereDoblaje(app)
            if (PoliticaRutaTv.usar(p.esMusica, p.esLocal, p.esShort, vivo)) {
                val alternativa = runCatching { LabRutasClientes.prepararTv(app, p.id, techo, pista.duracionSeg) }.getOrNull()
                if (alternativa?.ok == true && alternativa.uri != null) {
                    rutas += Ruta("visionOS 1.02", item(alternativa.uri, alternativa.mimeType), vision = true)
                }
            }
            val hls = cajaHls[0]?.let { variantesTv(app, it) }.orEmpty()
            val videos = (info.videoOnlyStreams ?: emptyList()).filter { it.height > 0 && valido(it) }
            val reps = escalera(app, videos)
            escaleraVideo = reps
            formatos = videos.filter { TvTecho.admite(app, it.codec, it.width, it.height, it.fps) }
                .sortedWith(compareByDescending<VideoStream> { it.bitrate }.thenByDescending { it.height })
            conFormato = { v -> dashPropio(info, listOf(v), doblaje, subs)?.let { item(datos("application/dash+xml", it), MimeTypes.APPLICATION_MPD, conSubs = false) } }
            val progresivos = progresivosTv(app, info)
            hls.filter { techo == null || it.alto <= techo }.takeIf { it.isNotEmpty() }?.let { sel ->
                rutas += Ruta("HLS", item(datos("application/x-mpegURL", maestra(cajaHls[0]!!, sel)), MimeTypes.APPLICATION_M3U8))
            }
            dashPropio(info, reps.filter { techo == null || it.height <= techo }, doblaje, subs)?.let {
                rutas += Ruta("DASH", item(datos("application/dash+xml", it), MimeTypes.APPLICATION_MPD, conSubs = false))
            }
            progresivo(progresivos, techo)?.let { rutas += Ruta("progresivo ${it.height}p", item(Uri.parse(it.content), null)) }
            try { info.dashMpdUrl?.takeIf { it.isNotBlank() } }
                catch (_: Exception) { null }?.let { rutas += Ruta("DASH de la fuente", item(Uri.parse(it), MimeTypes.APPLICATION_MPD)) }
            if (hlsFuente != null) rutas += Ruta("HLS de la fuente", item(Uri.parse(hlsFuente), MimeTypes.APPLICATION_M3U8))
            // Lo que el menú de calidad ofrece: lo que trae alguna ruta propia y el aparato reproduce, sin el tope de «Bajar calidad»
            // Una fila por lado corto (el nombre de la calidad: un Short de 1080 × 1920 es «1080p»)
            val porLado = LinkedHashMap<Int, Calidad>()
            fun sumar(alto: Int, ancho: Int, fps: Int) {
                if (alto <= 0) return
                val lado = if (ancho > 0) minOf(ancho, alto) else alto
                val ya = porLado[lado]
                if (ya == null || fps > ya.fps) porLado[lado] = Calidad(alto, lado, fps)
            }
            hls.forEach { sumar(it.alto, it.ancho, it.fps) }
            reps.forEach { sumar(it.height, it.width, it.fps) }
            progresivos.forEach { sumar(it.height, it.width, it.fps) }
            calidades += porLado.values.sortedByDescending { it.lado }
            // Para el vigía: lo que el aparato dejó fuera, por códec («AV1 4320p60, 2160p60 · VP9 4320p60»)
            fuera = videos.filter { !TvTecho.admite(app, it.codec, it.width, it.height, it.fps) }
                .groupBy { (it.codec ?: "").take(4) }.entries.joinToString(" · ") { (c, l) ->
                    val nombre = when { c.startsWith("avc") -> "AVC"; c.startsWith("vp") -> "VP9"; c.startsWith("av01") -> "AV1"; else -> c }
                    nombre + " " + l.map { minOf(it.width, it.height).let { lado -> if (lado > 0) lado else it.height } to it.fps }.distinct()
                        .sortedByDescending { it.first }.joinToString(", ") { (h, f) -> "${h}p" + if (f > 30) "$f" else "" }
                }
        }
        val relacionados = try {
            info.relatedItems.filterIsInstance<StreamInfoItem>().mapNotNull { desdeItem(it) }
        } catch (_: Exception) { emptyList() }
        // La foto del canal, para su botón en el reproductor (la más cercana a 88 px: el botón mide 44 dp)
        val avatar = try { info.uploaderAvatars.minByOrNull { kotlin.math.abs(it.height - 88) }?.url } catch (_: Exception) { null }
        val hlsFilas = if (vivo) emptyList() else cajaHls[0]?.let { filasHls(app, it) }.orEmpty()
        val conVariante: (HlsIos.Lista, HlsIos.Variante) -> MediaItem = { l, v -> item(datos("application/x-mpegURL", l.maestraSolo(v)), MimeTypes.APPLICATION_M3U8) }
        val meGusta = try { info.likeCount } catch (_: Exception) { -1L }
        return Resuelto(pista, rutas, vivo, relacionados, calidades, subs, fuera, avatar, hlsFilas, conVariante, formatos, escaleraVideo, conFormato, meGusta)
    }

    /**
     * Pieza M, vista previa: devuelve el video en calidad ligera (hasta 480p/720p, progresivo o DASH propio) para reproducirse de
     * fondo detrás de la lista sin saturar el heap de 128 MB, o solo audio si no hay video compatible. [Triple.third] = true si lleva video.
     */
    fun videoPrevia(ctx: Context, id: String, titulo: String): Triple<MediaItem, Pista, Boolean> {
        val app = ctx.applicationContext
        val url = urlVideo(id)
        val info = StreamInfo.getInfo(ServiceList.YouTube, url)
        Renovador.apuntar(id, pistasDe(info))
        val pista = Pista(
            id,
            titulo = limpio(titulo.ifBlank { info.name ?: "" }),
            canal = limpio(info.uploaderName ?: ""),
            miniatura = try { info.thumbnails.maxByOrNull { it.height }?.url } catch (_: Exception) { null },
            duracionSeg = maxOf(0L, info.duration)
        )
        val md = metadata(pista)
        val doblaje = prefiereDoblaje(app)
        val videos = (info.videoOnlyStreams ?: emptyList()).filter { it.height in 240..720 && valido(it) }
        val reps = escalera(app, videos).filter { it.height <= 480 }.ifEmpty { escalera(app, videos) }
        val mpd = dashPropio(info, reps.take(2), doblaje, emptyList())
        if (mpd != null) {
            val uri = Uri.parse("data:application/dash+xml;base64," +
                android.util.Base64.encodeToString(mpd.toByteArray(Charsets.UTF_8), android.util.Base64.NO_WRAP))
            val item = MediaItem.Builder().setUri(uri).setMimeType(MimeTypes.APPLICATION_MPD).setMediaId(url).setMediaMetadata(md).build()
            return Triple(item, pista, true)
        }
        val prog = progresivo(progresivosTv(app, info), 480)
        if (prog != null) {
            val item = MediaItem.Builder().setUri(Uri.parse(prog.content)).setMediaId(url).setMediaMetadata(md).build()
            return Triple(item, pista, true)
        }
        val audios = (info.audioStreams ?: emptyList()).filter {
            it.isUrl && it.content.isNotBlank() && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP
        }
        val pref = pistaPreferida(audios, doblaje)
        val elegido = audios.filter { pref == null || it.audioTrackId == pref }
            .maxByOrNull { it.averageBitrate.takeIf { b -> b > 0 } ?: it.bitrate }
            ?: throw java.io.IOException("sin audio")
        val item = MediaItem.Builder().setUri(Uri.parse(elegido.content)).setMediaId(url).setMediaMetadata(md).build()
        return Triple(item, pista, false)
    }

    /**
     * Pieza M, vista previa (decisión de SOP del 2026-12-14): solo el audio de [id], progresivo y con la pista preferida del
     * perfil (la misma regla del doblaje que el reproductor), con sus datos para la sesión.
     */
    fun audioPrevia(ctx: Context, id: String, titulo: String): Pair<MediaItem, Pista> {
        val r = videoPrevia(ctx, id, titulo)
        return r.first to r.second
    }

    // ---------------------------------------------------------------- comentarios (solo para leer)

    /** Un comentario, listo para pintar: [fecha] en español y [texto] ya sin HTML. */
    class Comentario(val autor: String, val avatar: String?, val fecha: String?, val texto: CharSequence,
                     val meGusta: Int, val respuestas: Int, val fijado: Boolean, val corazon: Boolean)

    /** Una página de comentarios. [total] < 0 si la fuente no lo dice; con [desactivados], el video no los admite. */
    class PaginaComentarios(val items: List<Comentario>, val total: Int, val desactivados: Boolean,
                            internal val info: org.schabi.newpipe.extractor.comments.CommentsInfo?,
                            internal val siguiente: org.schabi.newpipe.extractor.Page?) {
        val hayMas get() = info != null && siguiente != null
    }

    /** La primera página de comentarios del video [id] (red: va en un hilo aparte), como la hoja de comentarios del teléfono. */
    fun comentarios(id: String): PaginaComentarios {
        val ci = org.schabi.newpipe.extractor.comments.CommentsInfo.getInfo(ServiceList.YouTube, urlVideo(id))
        if (ci.isCommentsDisabled) return PaginaComentarios(emptyList(), -1, true, null, null)
        return PaginaComentarios(ci.relatedItems.map { comentario(it) }, ci.commentsCount, false, ci, if (ci.hasNextPage()) ci.nextPage else null)
    }

    /** La página que sigue a [p] (de 20 en 20, como en el teléfono). */
    fun masComentarios(p: PaginaComentarios): PaginaComentarios {
        val ci = p.info ?: return PaginaComentarios(emptyList(), p.total, false, null, null)
        val pag = p.siguiente ?: return PaginaComentarios(emptyList(), p.total, false, null, null)
        val mas = org.schabi.newpipe.extractor.comments.CommentsInfo.getMoreItems(ServiceList.YouTube, ci, pag)
        return PaginaComentarios(mas.items.map { comentario(it) }, p.total, false, ci, if (mas.hasNextPage()) mas.nextPage else null)
    }

    private fun comentario(c: org.schabi.newpipe.extractor.comments.CommentsInfoItem): Comentario {
        val fecha = try { c.uploadDate?.offsetDateTime()?.toInstant()?.toEpochMilli()?.let { TvInicio.relativa(it) } } catch (_: Exception) { null }
            ?: TvInicio.fechaEs(try { c.textualUploadDate } catch (_: Exception) { null })
        val d = c.commentText
        val texto: CharSequence = if (d != null && d.type == org.schabi.newpipe.extractor.stream.Description.Type.HTML)
            androidx.core.text.HtmlCompat.fromHtml(d.content ?: "", androidx.core.text.HtmlCompat.FROM_HTML_MODE_COMPACT).trimEnd()
            else (d?.content ?: "").trim()
        val avatar = try { c.uploaderAvatars?.minByOrNull { kotlin.math.abs(it.height - 64) }?.url } catch (_: Exception) { null }
        return Comentario((c.uploaderName ?: "").trim(), avatar, fecha, texto,
            maxOf(0, c.likeCount), maxOf(0, c.replyCount), c.isPinned, c.isHeartedByUploader)
    }

    // ---------------------------------------------------------------- lo que el aparato puede reproducir (T4)

    /**
     * Las variantes de la lista HLS del iPhone que entran en la TV: AVC y, por encima de la mayor AVC, VP9 (como la Automática
     * del teléfono), y solo las que este aparato reproduce. Se arma aquí, sin tocar HlsIos (es del teléfono).
     */
    private fun variantesTv(ctx: Context, l: HlsIos.Lista): List<HlsIos.Variante> {
        val ok = l.variantes.filter { (it.codecs.startsWith("avc1") || it.codecs.startsWith("vp09")) && TvTecho.admite(ctx, it.codecs, it.ancho, it.alto, it.fps) }
        val avc = ok.filter { it.codecs.startsWith("avc1") }
        val maxAvc = avc.maxOfOrNull { it.alto } ?: 0
        return avc + ok.filter { it.codecs.startsWith("vp09") && it.alto > maxAvc }
    }

    private fun maestra(l: HlsIos.Lista, sel: List<HlsIos.Variante>): String =
        (l.cabecera + sel.flatMap { listOf(it.lineaInf, it.uri) }).joinToString("\n") + "\n"

    /** Subtítulos del video, un idioma por fila (el escrito a mano antes que el automático), como en el teléfono. */
    private fun subtitulos(info: StreamInfo): List<Subtitulo> = try {
        (info.subtitles ?: emptyList()).groupBy { it.languageTag }.entries.take(40).mapNotNull { (tag, lista) ->
            val st = lista.firstOrNull { !it.isAutoGenerated } ?: lista.first()
            val mime = st.format?.mimeType
            if (tag.isNullOrBlank() || mime == null || !(mime == "text/vtt" || mime.contains("ttml")) || st.content.isNullOrBlank()) null
            else {
                val nombre = try {
                    java.util.Locale.forLanguageTag(tag).getDisplayLanguage(java.util.Locale("es")).takeIf { it.isNotBlank() }?.replaceFirstChar { it.uppercase() }
                } catch (_: Exception) { null } ?: st.displayLanguageName ?: tag
                Subtitulo(tag, nombre + if (st.isAutoGenerated) " (automáticos)" else "", st.content, mime)
            }
        }.let { l ->
            // Dos variantes del mismo idioma («Chino» dos veces: simplificado y tradicional) llevan su variante en el nombre
            val repetidos = l.groupingBy { it.etiqueta }.eachCount().filterValues { it > 1 }.keys
            l.map { st ->
                if (st.etiqueta !in repetidos) st
                else {
                    val completo = try {
                        java.util.Locale.forLanguageTag(st.tag).getDisplayName(java.util.Locale("es")).replace("(han ", "(").takeIf { it.isNotBlank() }?.replaceFirstChar { it.uppercase() }
                    } catch (_: Exception) { null } ?: st.tag
                    val auto = st.etiqueta.endsWith(" (automáticos)")
                    Subtitulo(st.tag, completo + if (auto) " (automáticos)" else "", st.url, st.mime)
                }
            }
        }.sortedWith(compareBy(java.text.Collator.getInstance(java.util.Locale("es"))) { it.etiqueta })
    } catch (_: Exception) { emptyList() }

    /** Los Shorts que siguen a uno: sus relacionados que también son Shorts. */
    fun shortsDe(r: Resuelto): List<Pista> = r.relacionados.filter { it.esShort }

    /**
     * Respaldo cuando los relacionados no traen Shorts (lo normal: la fuente casi nunca los da ahí): los Shorts del mismo canal,
     * de su pestaña de Shorts, como hace el río de Shorts del teléfono. Va en un hilo aparte (red).
     */
    fun shortsDelCanal(canalUrl: String): List<Pista> {
        if (canalUrl.isBlank()) return emptyList()
        val srv = ServiceList.YouTube
        val info = ChannelInfo.getInfo(srv, canalUrl)
        val tab = info.tabs?.firstOrNull { it.contentFilters?.contains("shorts") == true } ?: return emptyList()
        return ChannelTabInfo.getInfo(srv, tab).relatedItems.filterIsInstance<StreamInfoItem>()
            .mapNotNull { desdeItem(it)?.copy(esShort = true, canalUrl = canalUrl) }
    }

    class PaginaCanal(val tab: org.schabi.newpipe.extractor.linkhandler.ListLinkHandler, val canalUrl: String, val page: org.schabi.newpipe.extractor.Page)
    class TandaCanal(val items: List<Pista>, val siguiente: PaginaCanal?)

    /**
     * Lo último del canal, por páginas (sin retener la respuesta entera en memoria), para «Más de …» en «A continuación».
     */
    fun videosDelCanalPaginado(canalUrl: String): TandaCanal {
        if (canalUrl.isBlank()) return TandaCanal(emptyList(), null)
        val srv = ServiceList.YouTube
        val info = ChannelInfo.getInfo(srv, canalUrl)
        val tab = info.tabs?.firstOrNull { it.contentFilters?.contains("videos") == true } ?: return TandaCanal(emptyList(), null)
        val ti = ChannelTabInfo.getInfo(srv, tab)
        val items = ti.relatedItems.filterIsInstance<StreamInfoItem>()
            .mapNotNull { desdeItem(it)?.copy(canalUrl = canalUrl) }.filter { !it.esShort }
        val np = ti.nextPage
        val sig = if (ti.hasNextPage() && np != null) PaginaCanal(tab, canalUrl, np) else null
        return TandaCanal(items, sig)
    }

    fun masVideosDelCanal(p: PaginaCanal): TandaCanal {
        val mas = ChannelTabInfo.getMoreItems(ServiceList.YouTube, p.tab, p.page)
        val items = mas.items.filterIsInstance<StreamInfoItem>()
            .mapNotNull { desdeItem(it)?.copy(canalUrl = p.canalUrl) }.filter { !it.esShort }
        val np = mas.nextPage
        val sig = if (mas.hasNextPage() && np != null) PaginaCanal(p.tab, p.canalUrl, np) else null
        return TandaCanal(items, sig)
    }

    fun videosDelCanal(canalUrl: String): List<Pista> = videosDelCanalPaginado(canalUrl).items

    class PaginaLista(val url: String, val page: org.schabi.newpipe.extractor.Page)
    class TandaLista(val items: List<Pista>, val siguiente: PaginaLista?)

    /**
     * La cola de una lista o de un mix, por páginas (para filas largas en «A continuación»).
     */
    fun listaPaginada(listaId: String, videoId: String?): TandaLista? {
        val urls = buildList {
            if (listaId.startsWith("RD") && !videoId.isNullOrBlank()) add("https://www.youtube.com/watch?v=$videoId&list=$listaId")
            add("https://www.youtube.com/playlist?list=$listaId")
        }
        for (u in urls) {
            val pi = try { PlaylistInfo.getInfo(ServiceList.YouTube, u) } catch (_: Exception) { null } ?: continue
            val items = pi.relatedItems.filterIsInstance<StreamInfoItem>().mapNotNull { desdeItem(it) }
            if (items.isNotEmpty()) {
                val np = pi.nextPage
                val sig = if (pi.hasNextPage() && np != null) PaginaLista(u, np) else null
                return TandaLista(items, sig)
            }
        }
        return null
    }

    fun masDeLista(p: PaginaLista): TandaLista {
        val mas = PlaylistInfo.getMoreItems(ServiceList.YouTube, p.url, p.page)
        val items = mas.items.filterIsInstance<StreamInfoItem>().mapNotNull { desdeItem(it) }
        val np = mas.nextPage
        val sig = if (mas.hasNextPage() && np != null) PaginaLista(p.url, np) else null
        return TandaLista(items, sig)
    }

    fun lista(listaId: String, videoId: String?): List<Pista>? = listaPaginada(listaId, videoId)?.items

    /** E-045: las listas privadas de la cuenta: los videos que me gustan, ver más tarde y la música que me gusta. */
    fun esListaDeLaCuenta(listaId: String) = listaId.removePrefix("VL") in setOf("LL", "WL", "LM")

    /** E-046: un mix («RD…»: el Supermix, Mi mix, la radio de una canción o de un artista). */
    fun esMix(listaId: String) = listaId.removePrefix("VL").startsWith("RD")

    /** E-046: ¿hay una cuenta con la que leer la cola de un mix como la ve la persona? (la sesión de SOP o la de la página) */
    fun hayCuentaParaMix(ctx: Context): Boolean = try {
        CuentaGoogle.vinculada(ctx, perfilActivo(ctx)) || cookiesDeLaPagina() != null
    } catch (_: Throwable) { false }

    /**
     * E-045: una lista leída con la sesión de SOP del perfil (la puerta de SOP) o, si no la hay o no la lee, con la que la TV
     * tiene iniciada en su página (la lista salió de ahí); con los Shorts marcados. null sin ninguna de las dos.
     */
    fun listaDeLaCuenta(ctx: Context, listaId: String, pulsado: String? = null): List<Pista>? {
        val perfil = perfilActivo(ctx)
        // E-046: un mix (el Supermix y los demás «RD…») es la cola que el reproductor arma para la cuenta, no una lista
        val mix = esMix(listaId)
        val crudos = (if (mix) CuentaGoogle.colaDeMix(ctx, perfil, listaId, pulsado) else CuentaGoogle.videosDeLista(ctx, perfil, listaId, marcarShorts = false))?.takeIf { it.isNotEmpty() }
            ?: cookiesDeLaPagina()?.let {
                if (mix) CuentaGoogle.colaDeMix(ctx, perfil, listaId, pulsado, cookies = it)
                else CuentaGoogle.videosDeLista(ctx, perfil, listaId, cookies = it, marcarShorts = false)
            }
            ?: return null
        // Los Shorts se marcan solo en lo pulsado y lo que le sigue (lo que puede sonar ya): comprobar toda la lista es red
        // por cada video y retrasaría el arranque. Solo lo que dura 3 min o menos (o sin duración) puede ser un Short.
        val desde = pulsado?.let { p -> crudos.indexOfFirst { CuentaGoogle.idVideo(it.url) == p } }?.takeIf { it >= 0 } ?: 0
        val tramo = crudos.subList(desde, minOf(crudos.size, desde + 26))
        val dudosos = tramo.filter { it.duracionSeg in 0L..180L }
        val marcados = if (dudosos.isEmpty()) emptyMap() else try {
            ShortsDetector.enriquecerListaSync(ctx, dudosos).associate { it.url to it.esShortMarca }
        } catch (_: Throwable) { emptyMap() }
        val items = crudos.map { c -> marcados[c.url]?.let { if (it != c.esShortMarca) c.copy(esShortMarca = it) else c } ?: c }
        return items.mapNotNull { it ->
            val id = CuentaGoogle.idVideo(it.url) ?: Regex("/shorts/([\\w-]{11})").find(it.url)?.groupValues?.get(1) ?: return@mapNotNull null
            Pista(id = id, titulo = limpio(it.titulo), canal = limpio(it.canal ?: ""), miniatura = it.miniaturaUrl,
                duracionSeg = maxOf(0L, it.duracionSeg), esShort = it.esShortMarca || it.url.contains("/shorts/"), canalUrl = it.canalUrl ?: "")
        }.takeIf { it.isNotEmpty() }?.also { recordarMetadatos(it) }
    }

    /** Las cookies de la página de la TV, solo si traen una cuenta iniciada. */
    private fun cookiesDeLaPagina(): String? = try {
        android.webkit.CookieManager.getInstance().getCookie("https://www.youtube.com")
            ?.takeIf { c -> listOf("SAPISID=", "__Secure-3PAPISID=", "__Secure-1PAPISID=").any { c.contains(it) } }
    } catch (_: Throwable) { null }

    /** Relacionados de un video (sin retener StreamInfo), para hacer crecer las filas de sugeridos. */
    fun relacionadosDe(videoId: String): List<Pista> {
        if (videoId.isBlank()) return emptyList()
        val info = StreamInfo.getInfo(ServiceList.YouTube, urlVideo(videoId))
        return try {
            info.relatedItems.filterIsInstance<StreamInfoItem>().mapNotNull { desdeItem(it) }.filter { !it.esShort }
        } catch (_: Exception) { emptyList() }
    }

    /** Búsqueda de videos o canciones para el control remoto AVANZADO (va en un hilo aparte). */
    fun buscar(texto: String, esMusica: Boolean = false): List<Pista> {
        val q = texto.trim()
        if (q.isEmpty()) return emptyList()
        val srv = ServiceList.YouTube
        val ex = if (esMusica) try { srv.getSearchExtractor(q, listOf("music_songs"), "") } catch (_: Exception) { srv.getSearchExtractor(q) }
            else srv.getSearchExtractor(q)
        ex.fetchPage()
        return ex.initialPage.items.filterIsInstance<StreamInfoItem>().mapNotNull {
            desdeItem(it)?.copy(esMusica = esMusica)
        }.take(24)
    }

    private fun desdeItem(s: StreamInfoItem): Pista? {
        val id = CuentaGoogle.idVideo(s.url) ?: Regex("/shorts/([\\w-]{11})").find(s.url)?.groupValues?.get(1) ?: return null
        return Pista(
            id = id,
            titulo = limpio(s.name ?: ""),
            canal = limpio(s.uploaderName ?: ""),
            miniatura = try { s.thumbnails.maxByOrNull { it.height }?.url } catch (_: Exception) { null },
            duracionSeg = maxOf(0L, s.duration),
            esShort = try { s.isShortFormContent } catch (_: Throwable) { false } || s.url.contains("/shorts/"),
            canalUrl = try { s.uploaderUrl ?: "" } catch (_: Exception) { "" }
        ).also { recordarMetadatos(listOf(it)) }
    }

    private fun metadata(p: Pista): MediaMetadata = MediaMetadata.Builder()
        .setTitle(p.titulo.ifBlank { null })
        .setArtist(p.canal.ifBlank { null })
        .setAlbumTitle(p.album.ifBlank { null })
        .setAlbumArtist(p.artistaAlbum.ifBlank { p.canal.ifBlank { null } })
        .setSubtitle(p.artistaYAlbum.ifBlank { null })
        .setArtworkUri(p.miniatura?.takeIf { it.isNotBlank() }?.let { Uri.parse(it) })
        .setExtras(Bundle().apply {
            putBoolean("esMusica", p.esMusica); putLong("duracionSeg", p.duracionSeg); putBoolean("esShort", p.esShort)
            putBoolean("esLocal", p.esLocal); putString("album", p.album); putInt("anio", p.anio)
        })
        .build()

    // ---------------------------------------------------------------- metadatos de la cola (sin «Cargando…» perpetuo)

    /** Lo último que se supo de cada video en esta sesión (título/canal/miniatura/duración), por id. */
    private val metaCache = java.util.concurrent.ConcurrentHashMap<String, Pista>()
    /** Ids cuya resolución ya falló hace poco: no se reintenta en bucle; la cola pinta «Sin título» y sigue. */
    private val metaSinResultado = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private const val META_REINTENTO_MS = 30 * 60_000L
    @Volatile private var metaHistorial: Pair<Long, Map<String, Pista>>? = null

    private fun esIdVideo(id: String) = Regex("^[A-Za-z0-9_-]{11}$").matches(id)

    /** Guarda lo que ya se sabe (listas, relacionados, lo resuelto) para completar colas que solo traen ids. */
    fun recordarMetadatos(l: Collection<Pista>) {
        for (p in l) {
            if (!esIdVideo(p.id) || p.esLocal) continue
            if (p.titulo.isBlank() && p.canal.isBlank() && p.miniatura.isNullOrBlank() && p.duracionSeg <= 0L) continue
            metaCache.merge(p.id, p) { vieja, nueva -> fusionarMeta(vieja, nueva) }
            if (p.titulo.isNotBlank()) metaSinResultado.remove(p.id)
        }
        if (metaCache.size > 600) metaCache.keys.take(metaCache.size - 600).forEach { metaCache.remove(it) }
    }

    /** Completa los huecos de [base] con lo que trae [extra], sin pisar lo que ya existe ni la ruta local. */
    private fun fusionarMeta(base: Pista, extra: Pista): Pista = base.copy(
        titulo = base.titulo.ifBlank { extra.titulo },
        canal = base.canal.ifBlank { extra.canal },
        miniatura = base.miniatura?.takeIf { it.isNotBlank() } ?: extra.miniatura,
        duracionSeg = if (base.duracionSeg > 0L) base.duracionSeg else extra.duracionSeg,
        canalUrl = base.canalUrl.ifBlank { extra.canalUrl },
        album = base.album.ifBlank { extra.album },
        artistaAlbum = base.artistaAlbum.ifBlank { extra.artistaAlbum },
        anio = if (base.anio > 0) base.anio else extra.anio
    )

    /** Título/canal/miniatura del historial del perfil (caché de 60 s, primeras 300 entradas), por id. */
    private fun metadatosDelHistorial(ctx: Context): Map<String, Pista> {
        val ahora = System.currentTimeMillis()
        metaHistorial?.let { if (ahora - it.first < 60_000L) return it.second }
        val m = HashMap<String, Pista>()
        try {
            val activo = ctx.getSharedPreferences("perfiles", Context.MODE_PRIVATE).getString("activo", "principal") ?: "principal"
            val prefs = ctx.getSharedPreferences(if (activo == "principal") "historial" else "historial_$activo", Context.MODE_PRIVATE)
            val lista = try { JSONArray(prefs.getString("lista", "[]")) } catch (_: Exception) { JSONArray() }
            for (i in 0 until minOf(lista.length(), 300)) {
                val o = lista.optJSONObject(i) ?: continue
                val id = CuentaGoogle.idVideo(o.optString("url")) ?: continue
                if (id in m) continue
                m[id] = Pista(id = id, titulo = limpio(o.optString("titulo")), canal = limpio(o.optString("canal")),
                    miniatura = o.optString("miniatura").takeIf { it.isNotBlank() },
                    duracionSeg = o.optLong("duracionSeg", 0L).coerceAtLeast(0L),
                    esShort = o.optBoolean("esShort", false), esMusica = o.optBoolean("esMusica", false))
            }
        } catch (_: Throwable) { }
        metaHistorial = ahora to m
        return m
    }

    /** Completa una pista con la caché de la sesión (sin red ni disco). La local ya trae sus metadatos: va tal cual. */
    fun completarEnCache(p: Pista): Pista {
        if (p.esLocal || !esIdVideo(p.id)) return p
        val c = metaCache[p.id] ?: return p
        return fusionarMeta(p, c)
    }

    /** Completa en lote con caché de sesión + historial (sin red). Seguro en el hilo principal. */
    fun completarLote(ctx: Context, l: List<Pista>): List<Pista> {
        if (l.none { !it.esLocal && esIdVideo(it.id) && (it.titulo.isBlank() || it.canal.isBlank()) }) return l.map { completarEnCache(it) }
        val hist = metadatosDelHistorial(ctx)
        return l.map { p ->
            var q = completarEnCache(p)
            if (!q.esLocal && (q.titulo.isBlank() || q.canal.isBlank())) hist[q.id]?.let { q = fusionarMeta(q, it) }
            q
        }
    }

    /** ¿Ya se intentó resolver este id hace poco y no salió? Entonces la cola no debe seguir diciendo «Cargando…». */
    fun sinMetadatos(id: String): Boolean {
        val t = metaSinResultado[id] ?: return false
        if (System.currentTimeMillis() - t < META_REINTENTO_MS) return true
        metaSinResultado.remove(id, t); return false
    }

    /**
     * Resuelve en lote los títulos/artistas que faltan (cola armada solo con ids: «Enviar a la TV», siguientes,
     * reinsertadas desde el celular). Primero caché + historial; lo que siga sin título se pide ligero, uno a uno
     * y con tope, sin resolver el flujo entero de cada video. Va en un hilo aparte (red). Devuelve la misma lista,
     * en el mismo orden, completada hasta donde se pudo; lo que no salió queda marcado para no reintentarlo en bucle.
     */
    fun resolverMetadatosFaltantes(ctx: Context, l: List<Pista>, maximo: Int = 24): List<Pista> {
        var out = completarLote(ctx, l)
        val faltan = out.filter { !it.esLocal && esIdVideo(it.id) && it.titulo.isBlank() && !sinMetadatos(it.id) }
            .distinctBy { it.id }.take(maximo)
        if (faltan.isEmpty()) return out
        val resueltos = HashMap<String, Pista>()
        for (p in faltan) {
            val q = try { metadatosLigeros(p.id) } catch (_: Throwable) { null }
            if (q != null && q.titulo.isNotBlank()) { resueltos[p.id] = q; recordarMetadatos(listOf(q)) }
            else metaSinResultado[p.id] = System.currentTimeMillis()
        }
        if (resueltos.isNotEmpty()) out = out.map { p -> resueltos[p.id]?.let { fusionarMeta(p, it) } ?: p }
        return out
    }

    /** Título, artista y miniatura de un video sin resolver su flujo (la ficha ligera de la fuente). Sin duración. */
    private fun metadatosLigeros(id: String): Pista? {
        val url = "https://www.youtube.com/oembed?url=" + java.net.URLEncoder.encode(urlVideo(id), "UTF-8") + "&format=json"
        val texto = app.seaofproblems.data.Http.cliente.newCall(okhttp3.Request.Builder().url(url).build()).execute()
            .use { r -> if (r.isSuccessful) r.body?.string() else null } ?: return null
        val o = JSONObject(texto)
        val titulo = limpio(o.optString("title"))
        if (titulo.isBlank()) return null
        return Pista(id = id, titulo = titulo, canal = limpio(o.optString("author_name")),
            miniatura = o.optString("thumbnail_url").takeIf { it.isNotBlank() })
    }

    // ---------------------------------------------------------------- el DASH propio (como el del teléfono)

    private fun valido(s: Stream) = s.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP && s.isUrl && s.content.isNotBlank()

    private fun xml(t: String) = t.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&apos;")

    private fun idioma(a: AudioStream) = try { a.audioLocale?.language } catch (_: Exception) { null }

    /**
     * La pista de audio que suena al abrir, con la regla del teléfono: el doblaje en español si el perfil lo prefiere y existe;
     * si no, la original; jamás un doblaje en otro idioma si hay otra.
     */
    private fun pistaPreferida(audios: List<AudioStream>, doblajeEs: Boolean): String? {
        val ids = audios.map { it.audioTrackId }.distinct()
        if (ids.size <= 1) return ids.firstOrNull()
        if (doblajeEs) audios.firstOrNull { it.audioTrackType == AudioTrackType.DUBBED && idioma(it) == "es" }?.let { return it.audioTrackId }
        return audios.firstOrNull { it.audioTrackType == AudioTrackType.ORIGINAL }?.audioTrackId
            ?: audios.firstOrNull { it.audioTrackType != AudioTrackType.DUBBED }?.audioTrackId
            ?: ids.first()
    }

    /**
     * La escalera de video: el códec más compatible que llega a la mayor altura, una representación por altura. Desde T4 solo
     * con lo que el aparato reproduce (TvTecho): la altura que manda es la mayor que el aparato puede mover, no la mayor que existe.
     */
    private fun escalera(ctx: Context, todos: List<VideoStream>): List<VideoStream> {
        val admitidos = todos.filter { TvTecho.admite(ctx, it.codec, it.width, it.height, it.fps) }
        // Los códecs que el aparato decodifica por hardware mandan; los de solo software, únicamente si no queda otro (en el
        // emulador, un AV1 por software a 720p60 dejaba la escalera en un solo escalón; en un box débil iría a saltos)
        val candidatos = admitidos.filter { TvTecho.porHardware(it.codec) }.ifEmpty { admitidos }
        if (candidatos.isEmpty()) return emptyList()
        fun clase(v: VideoStream): Int { val c = v.codec ?: ""; return if (c.startsWith("avc")) 0 else if (c.startsWith("vp")) 1 else 2 }
        val maxAltura = candidatos.maxOf { it.height }
        val claseElegida = candidatos.filter { it.height == maxAltura }.minOf { clase(it) }
        return candidatos.filter { clase(it) == claseElegida }.groupBy { it.height }
            .map { (_, l) -> l.maxByOrNull { it.bitrate }!! }.sortedByDescending { it.height }
    }

    /** El DASH propio: la escalera [reps], todas las pistas de audio (la preferida primero) y los subtítulos, como en el teléfono. */
    private fun dashPropio(info: StreamInfo, reps: List<VideoStream>, doblajeEs: Boolean, subs: List<Subtitulo>): String? = try {
        val dur = info.duration
        val audios = info.audioStreams?.filter { valido(it) } ?: emptyList()
        // Una representación por pista de audio real (M4A si hay), la que suena al abrir delante
        val elegida = pistaPreferida(audios, doblajeEs)
        // Frecuencia: 44,1/48 kHz por delante si la hay (la Philips rechazó un AAC a 22.050 Hz que figuraba soportado, E-014)
        fun hz(a: AudioStream) = try { a.itagItem?.sampleRate ?: 0 } catch (_: Exception) { 0 }
        val pistas = audios.groupBy { it.audioTrackId }.values.mapNotNull { l ->
            val buenos = l.filter { hz(it) <= 0 || hz(it) >= 44_100 }.ifEmpty { l }
            buenos.filter { it.format == MediaFormat.M4A }.maxByOrNull { maxOf(it.averageBitrate, it.bitrate) }
                ?: buenos.maxByOrNull { maxOf(it.averageBitrate, it.bitrate) }
        }.sortedByDescending { it.audioTrackId == elegida }
        if (dur <= 0 || reps.isEmpty() || pistas.isEmpty()) null else {
            val x = StringBuilder()
            x.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?><MPD xmlns=\"urn:mpeg:dash:schema:mpd:2011\" type=\"static\" ")
            x.append("mediaPresentationDuration=\"PT${dur}S\" minBufferTime=\"PT2S\" profiles=\"urn:mpeg:dash:profile:isoff-on-demand:2011\"><Period>")
            x.append("<AdaptationSet id=\"0\" mimeType=\"${reps.first().format?.mimeType ?: "video/mp4"}\" startWithSAP=\"1\" subsegmentAlignment=\"true\">")
            for (v in reps) {
                x.append("<Representation id=\"v${v.itag}\" codecs=\"${xml(v.codec ?: "avc1.640028")}\" bandwidth=\"${if (v.bitrate > 0) v.bitrate else 1_000_000}\" ")
                x.append("width=\"${v.width}\" height=\"${v.height}\"")
                if (v.fps > 0) x.append(" frameRate=\"${v.fps}\"")
                x.append("><BaseURL>${xml(v.content)}</BaseURL>")
                if (v.initEnd > 0 && v.indexEnd > 0) x.append("<SegmentBase indexRange=\"${v.indexStart}-${v.indexEnd}\"><Initialization range=\"${v.initStart}-${v.initEnd}\"/></SegmentBase>")
                x.append("</Representation>")
            }
            x.append("</AdaptationSet>")
            var idAudio = 1
            for (audio in pistas) {
                val tag = try { audio.audioLocale?.toLanguageTag() } catch (_: Exception) { null }
                val rol = when (audio.audioTrackType) {
                    AudioTrackType.DUBBED -> "dub"
                    AudioTrackType.DESCRIPTIVE -> "description"
                    AudioTrackType.SECONDARY -> "alternate"
                    else -> "main"
                }
                x.append("<AdaptationSet id=\"${idAudio++}\" mimeType=\"${audio.format?.mimeType ?: "audio/mp4"}\"")
                if (!tag.isNullOrBlank() && tag != "und") x.append(" lang=\"${xml(tag)}\"")
                x.append(" startWithSAP=\"1\" subsegmentAlignment=\"true\">")
                x.append("<Role schemeIdUri=\"urn:mpeg:dash:role:2011\" value=\"$rol\"/>")
                audio.audioTrackName?.takeIf { it.isNotBlank() }?.let { x.append("<Label>${xml(it)}</Label>") }
                x.append("<Representation id=\"a${xml(audio.audioTrackId ?: audio.itag.toString())}\" codecs=\"${xml(audio.codec ?: "mp4a.40.2")}\" ")
                x.append("bandwidth=\"${maxOf(audio.averageBitrate, audio.bitrate).let { if (it > 0) it else 128_000 }}\">")
                x.append("<AudioChannelConfiguration schemeIdUri=\"urn:mpeg:dash:23003:3:audio_channel_configuration:2011\" value=\"2\"/>")
                x.append("<BaseURL>${xml(audio.content)}</BaseURL>")
                if (audio.initEnd > 0 && audio.indexEnd > 0) x.append("<SegmentBase indexRange=\"${audio.indexStart}-${audio.indexEnd}\"><Initialization range=\"${audio.initStart}-${audio.initEnd}\"/></SegmentBase>")
                x.append("</Representation></AdaptationSet>")
            }
            // Subtítulos como pistas de texto del manifiesto (una por idioma)
            var idTexto = 1000
            for (st in subs) {
                x.append("<AdaptationSet id=\"${idTexto++}\" contentType=\"text\" mimeType=\"${xml(st.mime)}\" lang=\"${xml(st.tag)}\">")
                x.append("<Representation id=\"s${xml(st.tag)}\" bandwidth=\"1000\"><BaseURL>${xml(st.url)}</BaseURL></Representation></AdaptationSet>")
            }
            x.append("</Period></MPD>")
            x.toString()
        }
    } catch (_: Exception) { null }

    /** Los progresivos (video y audio juntos) que el aparato reproduce. */
    @Suppress("DEPRECATION")
    private fun progresivosTv(ctx: Context, info: StreamInfo): List<VideoStream> = try {
        (info.videoStreams ?: emptyList()).filter { !it.isVideoOnly && it.content.isNotBlank() && TvTecho.admite(ctx, it.codec, it.width, it.height, it.fps) }
    } catch (_: Exception) { emptyList() }

    private fun progresivo(l: List<VideoStream>, techo: Int?): VideoStream? =
        (if (techo == null) l else l.filter { it.height <= techo }).maxByOrNull { it.height } ?: l.minByOrNull { it.height }

    // ---------------------------------------------------------------- historial de SOP

    /**
     * Apunta lo que suena en el historial del perfil activo, con el mismo formato y el mismo candado que el teléfono
     * (MainActivity.apuntarEnHistorial): lo visto en la TV cuenta para las recomendaciones de SOP (T6a). La marca de «visto»
     * en la cuenta vinculada no va todavía: la cuenta de SOP llega a la TV nueva más adelante.
     * Pieza M1: si `p.esMusica`, la clave es `m:<id>` y la entrada guarda `esMusica = true` — el mismo formato que
     * deja el teléfono para una canción. Un video produce exactamente la misma entrada que antes de la Pieza M.
     * Pieza M1 (Corrección 2): una entrada antigua `v:<id>` de la misma canción se reemplaza por la nueva `m:<id>`:
     * hereda su `posMs` y se descarta del bucle de deduplicación. No hay migración retroactiva ni purga de otras
     * entradas; solo se sustituye la del id que acaba de sonar en sesión de Música.
     */
    fun apuntarHistorial(ctx: Context, p: Pista) {
        if (!p.urlLocal.isNullOrBlank()) return
        val activo = ctx.getSharedPreferences("perfiles", Context.MODE_PRIVATE).getString("activo", "principal") ?: "principal"
        val prefs = ctx.getSharedPreferences(if (activo == "principal") "historial" else "historial_$activo", Context.MODE_PRIVATE)
        val url = urlVideo(p.id)
        val clave = if (p.esMusica) "m:" + p.id else "v:" + p.id
        // La entrada antigua `v:<id>` de la misma canción también cuenta como «la misma pista» a efectos de posición
        // y de deduplicación, para que no queden dos registros de la misma canción.
        val claveVieja = if (p.esMusica) "v:" + p.id else ""
        fun claveDe(o: JSONObject): String {
            val u = o.optString("url")
            return CuentaGoogle.idVideo(u)?.let { (if (o.optBoolean("esMusica", false)) "m:" else "v:") + it } ?: u
        }
        synchronized(Almacen.CANDADO_HISTORIAL) {
            val previo = try { JSONArray(prefs.getString("lista", "[]")) } catch (_: Exception) { JSONArray() }
            val posPrevia = (0 until previo.length()).mapNotNull { previo.optJSONObject(it) }
                .firstOrNull { claveDe(it) == clave || (claveVieja.isNotEmpty() && claveDe(it) == claveVieja) }
                ?.optLong("posMs", 0L) ?: 0L
            val ahora = System.currentTimeMillis()
            val array = JSONArray()
            array.put(JSONObject().apply {
                put("posMs", posPrevia)
                put("titulo", p.titulo)
                put("canal", p.canal)
                put("url", url)
                put("miniatura", p.miniatura ?: "")
                put("esMusica", p.esMusica)
                put("esShort", p.esShort)
                put("esShortMarca", p.esShort)
                put("fechaMs", ahora)
                put("duracionSeg", p.duracionSeg)
                put("hora", ahora)
            })
            for (i in 0 until previo.length()) {
                if (array.length() >= 5000) break
                val o = previo.optJSONObject(i) ?: continue
                val k = claveDe(o)
                if (k != clave && (claveVieja.isEmpty() || k != claveVieja)) array.put(o)
            }
            prefs.edit().putString("lista", array.toString()).apply()
        }
        if (Regex("^[A-Za-z0-9_-]{11}$").matches(p.id)) {
            CuentaGoogle.encolar(ctx, activo, "vista", p.id, true, "posSeg=0")
            Edicion.registrarCambioSync(
                ctx, activo, "historial", p.id,
                JSONObject().put("id", p.id).put("url", url).put("titulo", p.titulo).put("canal", p.canal)
                    .put("miniatura", p.miniatura ?: "").put("duracionSeg", p.duracionSeg)
                    .put("esMusica", p.esMusica).put("esShort", p.esShort)
                    .put("fechaMs", System.currentTimeMillis()).toString()
            )
        }
    }

    /**
     * Pieza H: el JSON que `TvActivity.avisoHistorial` manda al script cuando el reproductor termina de anotar una vista.
     * Lleva lo mínimo que necesita `window.__sopHistorialAñadido` para pintarla: id, título, canal, miniatura, esShort,
     * esMusica. Si la pista no tiene id válido (no debería pasar), se devuelve null y no se manda nada.
     */
    fun pistaAvisoHistorial(p: Pista): JSONObject? {
        if (!Regex("^[A-Za-z0-9_-]{11}$").matches(p.id)) return null
        return JSONObject().apply {
            put("t", "historialAñadido")
            put("id", p.id)
            put("titulo", p.titulo)
            put("canal", p.canal)
            put("miniatura", p.miniatura ?: "")
            put("esShort", p.esShort)
            put("esMusica", p.esMusica)
            put("fechaMs", System.currentTimeMillis())
        }
    }

    /**
     * Pieza H: el historial propio del perfil activo, en orden «lo más reciente primero», como lo lee el teléfono.
     * Lo usa `TvActivity` para alimentar la inyección `__HISTORIAL__` al crear el WebView.
     * Pieza M1: incluye `esMusica` para que el mosaico decida portada y pintado como canción.
     */
    fun historialPropio(ctx: Context): JSONArray {
        val activo = ctx.getSharedPreferences("perfiles", Context.MODE_PRIVATE).getString("activo", "principal") ?: "principal"
        val prefs = ctx.getSharedPreferences(if (activo == "principal") "historial" else "historial_$activo", Context.MODE_PRIVATE)
        val lista = try { JSONArray(prefs.getString("lista", "[]")) } catch (_: Exception) { JSONArray() }
        // Ya viene ordenado «lo más reciente primero» desde `apuntarHistorial`; se normaliza con `id` (en prefs vive en `url`).
        val res = JSONArray()
        for (i in 0 until lista.length()) {
            if (res.length() >= 60) break
            val o = lista.optJSONObject(i) ?: continue
            val id = o.optString("id").takeIf { it.length == 11 }
                ?: CuentaGoogle.idVideo(o.optString("url"))?.takeIf { it.length == 11 }
                ?: continue
            res.put(JSONObject().apply {
                put("id", id)
                put("titulo", o.optString("titulo"))
                put("canal", o.optString("canal"))
                put("miniatura", o.optString("miniatura"))
                put("esShort", o.optBoolean("esShort", false))
                put("esMusica", o.optBoolean("esMusica", false))
                put("fechaMs", o.optLong("fechaMs", o.optLong("hora", 0L)))
            })
        }
        return res
    }
}
