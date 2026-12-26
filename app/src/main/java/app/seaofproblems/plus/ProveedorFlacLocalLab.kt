package app.seaofproblems.plus

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import app.seaofproblems.ItemLista
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.ByteOrder
import java.security.MessageDigest
import java.text.Normalizer
import java.util.Locale

/**
 * Proveedor local de laboratorio para SOP Open.
 *
 * - Usa exclusivamente archivos o carpetas que SOP elige con el selector del sistema (SAF).
 * - Todo su estado vive aislado en `sop_plus_lab_prefs`, `filesDir/sop_plus_lab_index.json`
 *   y `filesDir/sop_plus_caratulas/` (no comparte ni pisa los datos de la SOP normal).
 * - Nunca borra, mueve ni modifica los archivos originales.
 */
object ProveedorFlacLocalLab : ProveedorFuenteAudio {
    override val id: String = "local-lab"
    override val nombreVisible: String = "Biblioteca local de prueba"
    override val descripcionHonesta: String =
        "Lee solo los archivos o carpetas que eliges en este aparato. Sin proveedores externos ni descargas ocultas."
    override val esSoloLocal: Boolean = true

    private const val PREFS = "sop_plus_lab_prefs"
    private const val CLAVE_CARPETAS = "carpetas_uri"
    private const val CLAVE_ARCHIVOS = "archivos_uri"
    private const val ARCHIVO_INDICE = "sop_plus_lab_index.json"
    private const val CARPETA_CARATULAS = "sop_plus_caratulas"
    private const val LADO_MAX_CARATULA = 512
    private const val MAX_CARPETA_VISITAS = 2000
    private val EXTENSIONES_INTERES = setOf("flac", "wav", "mp3", "m4a", "ogg", "opus", "aac", "bin")

    data class CarpetaLab(val uri: String, val nombre: String)
    data class ResumenEscaneo(val total: Int, val flacReales: Int, val hiRes: Int, val avisos: Int, val fallidos: Int)

    private val candado = Any()
    @Volatile private var cache: List<PistaAudioFuente>? = null

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    fun dirCaratulas(ctx: Context): File = File(ctx.applicationContext.filesDir, CARPETA_CARATULAS).apply { mkdirs() }
    private fun archivoIndice(ctx: Context): File = File(ctx.applicationContext.filesDir, ARCHIVO_INDICE)

    // ---------- Gestión de fuentes elegidas ----------

    fun carpetas(ctx: Context): List<CarpetaLab> {
        val raw = prefs(ctx).getString(CLAVE_CARPETAS, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                CarpetaLab(o.optString("u"), o.optString("n")).takeIf { it.uri.isNotBlank() }
            }
        } catch (_: Throwable) { emptyList() }
    }

    fun archivosSueltos(ctx: Context): List<String> {
        val raw = prefs(ctx).getString(CLAVE_ARCHIVOS, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { arr.optString(it).takeIf { s -> s.isNotBlank() } }
        } catch (_: Throwable) { emptyList() }
    }

    fun agregarCarpeta(ctx: Context, uri: Uri): String? {
        try {
            ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: Throwable) {
            return "No se pudo conservar permiso de lectura para esa carpeta."
        }
        val uStr = uri.toString()
        val actuales = carpetas(ctx)
        if (actuales.any { it.uri == uStr }) return "Esa carpeta ya está en SOP Open."
        val nombre = nombreCarpeta(uStr)
        val arr = JSONArray()
        (actuales + CarpetaLab(uStr, nombre)).forEach { c ->
            arr.put(JSONObject().put("u", c.uri).put("n", c.nombre))
        }
        prefs(ctx).edit().putString(CLAVE_CARPETAS, arr.toString()).apply()
        return null
    }

    fun agregarArchivo(ctx: Context, uri: Uri): Boolean {
        try {
            ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: Throwable) {
            // Algunos proveedores temporales no permiten persistir: se acepta igual para la sesión
        }
        val uStr = uri.toString()
        val actuales = archivosSueltos(ctx).toMutableList()
        if (uStr in actuales) return false
        actuales.add(uStr)
        prefs(ctx).edit().putString(CLAVE_ARCHIVOS, JSONArray(actuales).toString()).apply()
        return true
    }

    fun quitarCarpeta(ctx: Context, uriStr: String) {
        val quedan = carpetas(ctx).filterNot { it.uri == uriStr }
        val arr = JSONArray()
        quedan.forEach { arr.put(JSONObject().put("u", it.uri).put("n", it.nombre)) }
        prefs(ctx).edit().putString(CLAVE_CARPETAS, arr.toString()).apply()
        try { ctx.contentResolver.releasePersistableUriPermission(Uri.parse(uriStr), Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Throwable) {}
    }

    fun quitarPista(ctx: Context, pistaId: String) {
        synchronized(candado) {
            val actual = listarInterno(ctx)
            val target = actual.firstOrNull { it.id == pistaId }
            val quedan = actual.filterNot { it.id == pistaId }
            guardarIndice(ctx, quedan)
            if (target != null) {
                val sueltos = archivosSueltos(ctx).filterNot { it == target.uri }
                prefs(ctx).edit().putString(CLAVE_ARCHIVOS, JSONArray(sueltos).toString()).apply()
                limpiarCaratulasHuerfanas(ctx, quedan)
            }
        }
    }

    // ---------- ProveedorFuenteAudio ----------

    override fun listar(ctx: Context): List<PistaAudioFuente> = synchronized(candado) { listarInterno(ctx) }

    override fun buscar(ctx: Context, consulta: String): List<PistaAudioFuente> {
        val todas = listar(ctx)
        if (consulta.isBlank()) return todas
        val tokens = normalizar(consulta).split(" ").filter { it.isNotBlank() }
        if (tokens.isEmpty()) return todas
        return todas.filter { p ->
            val pajar = normalizar("${p.titulo.orEmpty()} ${p.artista.orEmpty()} ${p.album.orEmpty()} ${p.nombreArchivo} ${p.isrc.orEmpty()}")
            tokens.all { pajar.contains(it) }
        }
    }

    override fun obtenerDetalle(ctx: Context, id: String): PistaAudioFuente? =
        listar(ctx).firstOrNull { it.id == id }

    fun buscarPorUri(ctx: Context, uri: String): PistaAudioFuente? =
        listar(ctx).firstOrNull { it.uri == uri }

    override fun resolverFlujo(ctx: Context, pistaId: String, calidadId: String?): FlujoAudioResuelto? {
        val p = obtenerDetalle(ctx, pistaId) ?: return null
        val cal = (if (!calidadId.isNullOrBlank()) p.calidadesDisponibles.firstOrNull { it.id == calidadId } else null)
            ?: p.calidadPrincipal()
            ?: return null
        val mime = when {
            cal.codec == "FLAC" -> "audio/flac"
            cal.codec == "MP3" -> "audio/mpeg"
            cal.codec == "PCM" -> "audio/wav"
            cal.codec == "Opus" -> "audio/opus"
            cal.codec == "Vorbis" -> "audio/ogg"
            cal.contenedor.contains("MP4") -> "audio/mp4"
            else -> null
        }
        return FlujoAudioResuelto(uri = p.uri, mimeType = mime, calidad = cal, headers = emptyMap(), esLocal = true)
    }

    override fun convertirAItemLista(pista: PistaAudioFuente): ItemLista = ItemLista(
        titulo = pista.tituloVisible(),
        canal = pista.artista?.takeIf { it.isNotBlank() } ?: "",
        duracionSeg = ((pista.duracionMs ?: 0L) / 1000L).let { if (it > 0L) it else -1L },
        miniaturaUrl = pista.caratulaUri,
        url = pista.uri,
        esMusica = true
    )

    // ---------- Escaneo real ----------

    /** Escanea todas las carpetas y archivos sueltos elegidos. Bloqueante: llamar desde hilo de fondo. */
    fun escanear(ctx: Context): ResumenEscaneo = synchronized(candado) {
        val app = ctx.applicationContext
        val candidatos = LinkedHashMap<String, Triple<String, Long, Long>>() // uri -> (nombre, tam, fecha)
        val dirCovers = dirCaratulas(app)

        for (c in carpetas(app)) {
            recorrerCarpeta(app, Uri.parse(c.uri), candidatos)
        }
        for (uStr in archivosSueltos(app)) {
            val u = Uri.parse(uStr)
            val meta = consultarArchivo(app, u)
            if (meta != null) candidatos[uStr] = meta
        }

        val previas = listarInterno(app).associateBy { it.uri }
        val nuevas = ArrayList<PistaAudioFuente>(candidatos.size)
        var fallidos = 0

        for ((uStr, info) in candidatos) {
            val (nombre, tam, fecha) = info
            val prev = previas[uStr]
            if (prev != null && prev.tamBytes == tam && prev.fechaModMs == fecha && tam > 0L) {
                nuevas.add(prev)
                continue
            }
            val pista = analizarUri(app, Uri.parse(uStr), nombre, tam, fecha, dirCovers)
            if (pista != null) {
                nuevas.add(pista)
            } else {
                fallidos++
            }
        }

        nuevas.sortWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.tituloVisible() })
        guardarIndice(app, nuevas)
        limpiarCaratulasHuerfanas(app, nuevas)
        nuevas.forEach { ColaLabBus.actualizarCache(it) }

        ResumenEscaneo(
            total = nuevas.size,
            flacReales = nuevas.count { it.veredicto.esFlacReal },
            hiRes = nuevas.count { it.veredicto.estado == EstadoAutenticidad.VERIFICADO_HIRES },
            avisos = nuevas.count {
                it.veredicto.estado == EstadoAutenticidad.FALSO_CONTENEDOR ||
                    it.veredicto.estado == EstadoAutenticidad.POSIBLE_TRANSCODIFICADO ||
                    it.veredicto.estado == EstadoAutenticidad.ARCHIVO_DANADO
            },
            fallidos = fallidos
        )
    }

    /** Analiza un archivo concreto recién agregado (útil para mostrarlo enseguida). */
    fun analizarYGuardarUri(ctx: Context, uri: Uri): PistaAudioFuente? = synchronized(candado) {
        val app = ctx.applicationContext
        agregarArchivo(app, uri)
        val info = consultarArchivo(app, uri) ?: Triple(uri.lastPathSegment ?: "archivo", 0L, System.currentTimeMillis())
        val pista = analizarUri(app, uri, info.first, info.second, info.third, dirCaratulas(app)) ?: return@synchronized null
        val actual = listarInterno(app).filterNot { it.uri == pista.uri }.toMutableList()
        actual.add(pista)
        actual.sortWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.tituloVisible() })
        guardarIndice(app, actual)
        ColaLabBus.actualizarCache(pista)
        pista
    }

    private fun analizarUri(
        ctx: Context,
        uri: Uri,
        nombreArchivo: String,
        tamConocido: Long,
        fechaMs: Long,
        dirCovers: File
    ): PistaAudioFuente? {
        val cr = ctx.contentResolver
        val tamReal = if (tamConocido > 0L) tamConocido else try {
            cr.openFileDescriptor(uri, "r")?.use { it.statSize }.takeIf { it != null && it > 0L } ?: 0L
        } catch (_: Throwable) { 0L }
        val mime = try { cr.getType(uri) } catch (_: Throwable) { null }
        return try {
            cr.openInputStream(uri)?.use { stream ->
                val a = AnalizadorFlacLab.analizar(stream, nombreArchivo, tamReal, mime, extraerPortada = true)
                val coverUri = a.portadaBytes?.let { bytes -> guardarCaratula(bytes, dirCovers) }
                val id = sha256(uri.toString()).take(16)
                PistaAudioFuente(
                    id = id,
                    proveedorId = idProveedor(),
                    uri = uri.toString(),
                    nombreArchivo = nombreArchivo,
                    titulo = a.titulo,
                    artista = a.artista,
                    album = a.album,
                    anio = a.anio,
                    pistaNumero = a.pistaNumero,
                    isrc = a.isrc,
                    duracionMs = a.duracionMs,
                    caratulaUri = coverUri,
                    tieneLetra = a.tieneLetra,
                    letraIncrustada = a.letra,
                    rgTrackGainDb = a.rgTrackGainDb,
                    rgTrackPeak = a.rgTrackPeak,
                    rgAlbumGainDb = a.rgAlbumGainDb,
                    rgAlbumPeak = a.rgAlbumPeak,
                    calidadesDisponibles = listOf(a.calidad),
                    veredicto = a.veredicto,
                    tamBytes = tamReal,
                    fechaModMs = fechaMs,
                    md5Audio = a.md5Audio,
                    encoder = a.encoder,
                    espectro = null
                )
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun idProveedor() = id

    // ---------- Análisis espectral bajo demanda (MediaExtractor + MediaCodec -> FFT Radix-2 propia) ----------

    fun ejecutarAnalisisEspectro(ctx: Context, pistaId: String): PistaAudioFuente? {
        val pista = obtenerDetalle(ctx, pistaId) ?: return null
        val cal = pista.calidadPrincipal()
        if (cal == null || !cal.verificada || cal.codec == "No es audio") return pista

        val resultado = decodificarYAnalizar(ctx.applicationContext, Uri.parse(pista.uri), pista.duracionMs ?: 0L)
        val nuevoVeredicto = if (resultado.sospechaTranscodificado && pista.veredicto.esFlacReal) {
            pista.veredicto.copy(
                estado = EstadoAutenticidad.POSIBLE_TRANSCODIFICADO,
                tituloAviso = "Espectro sospechoso de transcodificación",
                detalleAviso = resultado.resumen,
                evidencias = (pista.veredicto.evidencias + "Análisis espectral: ${resultado.resumen}").distinct()
            )
        } else if (resultado.concluyente && !resultado.sospechaTranscodificado) {
            pista.veredicto.copy(
                evidencias = (pista.veredicto.evidencias + "Análisis espectral: ${resultado.resumen}").distinct()
            )
        } else {
            pista.veredicto.copy(
                evidencias = (pista.veredicto.evidencias + "Análisis espectral: ${resultado.resumen}").distinct()
            )
        }
        val actualizada = pista.copy(veredicto = nuevoVeredicto, espectro = resultado)
        synchronized(candado) {
            val lista = listarInterno(ctx).map { if (it.id == pistaId) actualizada else it }
            guardarIndice(ctx, lista)
        }
        ColaLabBus.actualizarCache(actualizada)
        return actualizada
    }

    private fun decodificarYAnalizar(ctx: Context, uri: Uri, durHintMs: Long): ResultadoEspectro {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(ctx, uri, null)
            var trackIdx = -1
            var format: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val f = extractor.getTrackFormat(i)
                if (f.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) {
                    trackIdx = i
                    format = f
                    break
                }
            }
            if (trackIdx < 0 || format == null) {
                return ResultadoEspectro(false, null, false, "No se encontró una pista de audio decodificable.", 0, -120.0, null, null, null)
            }
            val mime = format.getString(MediaFormat.KEY_MIME) ?: return ResultadoEspectro(false, null, false, "Formato de audio desconocido.", 0, -120.0, null, null, null)
            extractor.selectTrack(trackIdx)
            val durUs = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) else durHintMs * 1000L
            var sampleRate = if (format.containsKey(MediaFormat.KEY_SAMPLE_RATE)) format.getInteger(MediaFormat.KEY_SAMPLE_RATE) else 44100
            var channels = if (format.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) format.getInteger(MediaFormat.KEY_CHANNEL_COUNT) else 2
            var pcmEnc = if (Build.VERSION.SDK_INT >= 24 && format.containsKey(MediaFormat.KEY_PCM_ENCODING)) format.getInteger(MediaFormat.KEY_PCM_ENCODING) else 2

            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(format, null, null, 0)
            codec.start()

            val objetivoPorPunto = 8192
            val puntos = if (durUs > 6_000_000L) longArrayOf(durUs / 4, durUs / 2, (durUs * 3) / 4) else longArrayOf(0L)
            val muestras = ArrayList<Float>(objetivoPorPunto * puntos.size)
            val info = MediaCodec.BufferInfo()

            for (seekUs in puntos) {
                if (seekUs > 0L) {
                    extractor.seekTo(seekUs, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                    codec.flush()
                }
                var capturadas = 0
                var eosIn = false
                var intentos = 0
                while (capturadas < objetivoPorPunto && intentos++ < 180) {
                    if (!eosIn) {
                        val inIdx = codec.dequeueInputBuffer(10_000L)
                        if (inIdx >= 0) {
                            val inBuf = codec.getInputBuffer(inIdx)
                            if (inBuf != null) {
                                val read = extractor.readSampleData(inBuf, 0)
                                if (read < 0) {
                                    codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                    eosIn = true
                                } else {
                                    codec.queueInputBuffer(inIdx, 0, read, extractor.sampleTime, 0)
                                    extractor.advance()
                                }
                            }
                        }
                    }
                    val outIdx = codec.dequeueOutputBuffer(info, 10_000L)
                    if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        val outFmt = codec.outputFormat
                        if (outFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) sampleRate = outFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        if (outFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) channels = outFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
                        if (Build.VERSION.SDK_INT >= 24 && outFmt.containsKey(MediaFormat.KEY_PCM_ENCODING)) pcmEnc = outFmt.getInteger(MediaFormat.KEY_PCM_ENCODING)
                    } else if (outIdx >= 0) {
                        val outBuf = codec.getOutputBuffer(outIdx)
                        if (outBuf != null && info.size > 0) {
                            outBuf.position(info.offset)
                            outBuf.limit(info.offset + info.size)
                            outBuf.order(ByteOrder.LITTLE_ENDIAN)
                            when (pcmEnc) {
                                4 -> { // PCM Float
                                    val floats = outBuf.remaining() / 4
                                    val frames = floats / channels
                                    for (f in 0 until frames) {
                                        if (capturadas >= objetivoPorPunto) break
                                        var acc = 0f
                                        for (c in 0 until channels) acc += outBuf.float
                                        muestras.add(acc / channels)
                                        capturadas++
                                    }
                                }
                                else -> { // PCM 16-bit
                                    val shorts = outBuf.remaining() / 2
                                    val frames = shorts / channels
                                    for (f in 0 until frames) {
                                        if (capturadas >= objetivoPorPunto) break
                                        var acc = 0f
                                        for (c in 0 until channels) acc += outBuf.short / 32768f
                                        muestras.add(acc / channels)
                                        capturadas++
                                    }
                                }
                            }
                        }
                        codec.releaseOutputBuffer(outIdx, false)
                        if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break
                    }
                }
            }
            val arr = FloatArray(muestras.size) { muestras[it] }
            return AnalizadorFlacLab.analizarEspectroPcm(arr, sampleRate)
        } catch (t: Throwable) {
            return ResultadoEspectro(false, null, false, "El decodificador del aparato no pudo leer muestras PCM (${t.javaClass.simpleName}).", 0, -120.0, null, null, null)
        } finally {
            try { codec?.stop() } catch (_: Throwable) {}
            try { codec?.release() } catch (_: Throwable) {}
            try { extractor.release() } catch (_: Throwable) {}
        }
    }

    // ---------- SAF helpers ----------

    private fun recorrerCarpeta(ctx: Context, treeUri: Uri, out: MutableMap<String, Triple<String, Long, Long>>) {
        val rootId = try { DocumentsContract.getTreeDocumentId(treeUri) } catch (_: Throwable) { return }
        val proy = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED
        )
        val cola = ArrayDeque<String>()
        cola.add(rootId)
        var visitas = 0
        while (cola.isNotEmpty() && visitas < MAX_CARPETA_VISITAS) {
            val dirId = cola.removeFirst()
            visitas++
            try {
                ctx.contentResolver.query(DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, dirId), proy, null, null, null)?.use { cur ->
                    while (cur.moveToNext()) {
                        val docId = cur.getString(0) ?: continue
                        val nombre = cur.getString(1) ?: continue
                        val mime = cur.getString(2) ?: ""
                        if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                            if (!nombre.startsWith(".")) cola.add(docId)
                            continue
                        }
                        val ext = nombre.substringAfterLast('.', "").lowercase(Locale.ROOT)
                        if (ext !in EXTENSIONES_INTERES && !mime.startsWith("audio/", true)) continue
                        val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId).toString()
                        val tam = if (cur.isNull(3)) 0L else cur.getLong(3)
                        val fecha = if (cur.isNull(4)) 0L else cur.getLong(4)
                        out[docUri] = Triple(nombre, tam, fecha)
                    }
                }
            } catch (_: Throwable) { continue }
        }
    }

    private fun consultarArchivo(ctx: Context, uri: Uri): Triple<String, Long, Long>? {
        return try {
            ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { cur ->
                if (cur.moveToFirst()) {
                    val nombre = if (cur.isNull(0)) uri.lastPathSegment ?: "audio" else cur.getString(0)
                    val tam = if (cur.isNull(1)) 0L else cur.getLong(1)
                    Triple(nombre, tam, System.currentTimeMillis())
                } else null
            }
        } catch (_: Throwable) { null }
    }

    private fun nombreCarpeta(uriStr: String): String = try {
        val docId = DocumentsContract.getTreeDocumentId(Uri.parse(uriStr))
        docId.substringAfter(':', docId).trimEnd('/').substringAfterLast('/').ifBlank { "Carpeta local" }
    } catch (_: Throwable) { "Carpeta local" }

    // ---------- Carátulas aisladas ----------

    private fun guardarCaratula(bytes: ByteArray, dir: File): String? {
        return try {
            val name = "cov_" + sha256Bytes(bytes).take(18) + ".jpg"
            val dest = File(dir, name)
            if (dest.isFile && dest.length() > 0L) return "file://${dest.absolutePath}"
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= LADO_MAX_CARATULA) sample *= 2
            val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
            val lado = maxOf(bmp.width, bmp.height)
            val escalado = if (lado > LADO_MAX_CARATULA) {
                Bitmap.createScaledBitmap(
                    bmp,
                    (bmp.width * LADO_MAX_CARATULA / lado).coerceAtLeast(1),
                    (bmp.height * LADO_MAX_CARATULA / lado).coerceAtLeast(1),
                    true
                )
            } else bmp
            val tmp = File(dir, "$name.tmp")
            tmp.outputStream().use { escalado.compress(Bitmap.CompressFormat.JPEG, 86, it) }
            val ok = tmp.renameTo(dest) || (dest.delete() && tmp.renameTo(dest))
            if (escalado !== bmp) escalado.recycle()
            bmp.recycle()
            if (ok) "file://${dest.absolutePath}" else null
        } catch (_: Throwable) { null }
    }

    private fun limpiarCaratulasHuerfanas(ctx: Context, pistas: List<PistaAudioFuente>) {
        val usadas = pistas.mapNotNull { it.caratulaUri?.substringAfterLast('/') }.toHashSet()
        dirCaratulas(ctx).listFiles()?.forEach { f ->
            if (f.name !in usadas && !f.name.endsWith(".tmp")) f.delete()
        }
    }

    // ---------- Persistencia JSON aislada ----------

    private fun listarInterno(ctx: Context): List<PistaAudioFuente> {
        cache?.let { return it }
        val f = archivoIndice(ctx)
        if (!f.exists()) return emptyList()
        val res = try {
            val arr = JSONArray(f.readText())
            (0 until arr.length()).mapNotNull { aPista(arr.optJSONObject(it)) }
        } catch (_: Throwable) { emptyList() }
        cache = res
        return res
    }

    private fun guardarIndice(ctx: Context, lista: List<PistaAudioFuente>) {
        val arr = JSONArray()
        lista.forEach { arr.put(aJson(it)) }
        val dest = archivoIndice(ctx)
        val tmp = File(dest.parentFile, "${dest.name}.tmp")
        try {
            tmp.writeText(arr.toString())
            if (!tmp.renameTo(dest)) { dest.delete(); tmp.renameTo(dest) }
        } catch (_: Throwable) {}
        cache = lista
    }

    private fun aJson(p: PistaAudioFuente): JSONObject = JSONObject().apply {
        put("id", p.id)
        put("prov", p.proveedorId)
        put("uri", p.uri)
        put("nom", p.nombreArchivo)
        p.titulo?.let { put("ti", it) }
        p.artista?.let { put("ar", it) }
        p.album?.let { put("al", it) }
        p.anio?.let { put("an", it) }
        p.pistaNumero?.let { put("pn", it) }
        p.isrc?.let { put("isrc", it) }
        p.duracionMs?.let { put("dur", it) }
        p.caratulaUri?.let { put("cov", it) }
        put("tLet", p.tieneLetra)
        p.letraIncrustada?.let { put("let", it) }
        p.rgTrackGainDb?.let { put("rgG", it) }
        p.rgTrackPeak?.let { put("rgP", it) }
        p.rgAlbumGainDb?.let { put("rgAG", it) }
        p.rgAlbumPeak?.let { put("rgAP", it) }
        put("tam", p.tamBytes)
        put("fec", p.fechaModMs)
        p.md5Audio?.let { put("md5", it) }
        p.encoder?.let { put("enc", it) }
        put("cals", JSONArray().apply {
            p.calidadesDisponibles.forEach { c ->
                put(JSONObject().apply {
                    put("id", c.id)
                    put("et", c.etiqueta)
                    put("co", c.codec)
                    put("cn", c.contenedor)
                    put("ll", c.esLosslessReal)
                    put("hr", c.esHiResReal)
                    c.bitrateKbps?.let { put("br", it) }
                    c.bitsPorMuestra?.let { put("bi", it) }
                    c.frecuenciaHz?.let { put("sr", it) }
                    c.canales?.let { put("ch", it) }
                    put("tb", c.tamBytes)
                    put("ve", c.verificada)
                    put("no", c.notaHonesta)
                })
            }
        })
        put("ver", JSONObject().apply {
            put("es", p.veredicto.estado.name)
            put("ti", p.veredicto.tituloAviso)
            put("de", p.veredicto.detalleAviso)
            put("fl", p.veredicto.esFlacReal)
            put("ev", JSONArray(p.veredicto.evidencias))
        })
        p.espectro?.let { e ->
            put("esp", JSONObject().apply {
                put("co", e.concluyente)
                e.corteDetectadoHz?.let { put("cz", it) }
                put("so", e.sospechaTranscodificado)
                put("re", e.resumen)
                put("vn", e.ventanasAnalizadas)
                put("er", e.energiaRefDb)
                e.energia16kDb?.let { put("e16", it) }
                e.energia19kDb?.let { put("e19", it) }
                e.energia24kPlusDb?.let { put("e24", it) }
            })
        }
    }

    private fun aPista(o: JSONObject?): PistaAudioFuente? {
        if (o == null) return null
        return try {
            val calsArr = o.optJSONArray("cals") ?: JSONArray()
            val cals = (0 until calsArr.length()).mapNotNull { i ->
                val c = calsArr.optJSONObject(i) ?: return@mapNotNull null
                CalidadAudioOption(
                    id = c.optString("id"),
                    etiqueta = c.optString("et"),
                    codec = c.optString("co"),
                    contenedor = c.optString("cn"),
                    esLosslessReal = c.optBoolean("ll"),
                    esHiResReal = c.optBoolean("hr"),
                    bitrateKbps = if (c.has("br")) c.optInt("br") else null,
                    bitsPorMuestra = if (c.has("bi")) c.optInt("bi") else null,
                    frecuenciaHz = if (c.has("sr")) c.optInt("sr") else null,
                    canales = if (c.has("ch")) c.optInt("ch") else null,
                    tamBytes = c.optLong("tb"),
                    verificada = c.optBoolean("ve"),
                    notaHonesta = if (c.optString("co") == "FLAC" && c.optBoolean("ve"))
                        AnalizadorFlacLab.NOTA_FORMATO else c.optString("no")
                )
            }
            val vo = o.optJSONObject("ver") ?: return null
            val evArr = vo.optJSONArray("ev") ?: JSONArray()
            val evs = (0 until evArr.length()).map { evArr.optString(it) }
            val estado = try { EstadoAutenticidad.valueOf(vo.optString("es")) } catch (_: Throwable) { EstadoAutenticidad.NO_VERIFICADO }
            val cabeceraFlac = vo.optBoolean("fl") &&
                (estado == EstadoAutenticidad.VERIFICADO_HIRES || estado == EstadoAutenticidad.VERIFICADO_LOSSLESS)
            val ver = VeredictoAutenticidad(
                estado = estado,
                tituloAviso = if (cabeceraFlac) "Formato FLAC detectado" else vo.optString("ti"),
                detalleAviso = if (cabeceraFlac) AnalizadorFlacLab.NOTA_FORMATO else vo.optString("de"),
                evidencias = evs,
                esFlacReal = vo.optBoolean("fl")
            )
            val esp = o.optJSONObject("esp")?.let { e ->
                ResultadoEspectro(
                    concluyente = e.optBoolean("co"),
                    corteDetectadoHz = if (e.has("cz")) e.optInt("cz") else null,
                    sospechaTranscodificado = e.optBoolean("so"),
                    resumen = e.optString("re"),
                    ventanasAnalizadas = e.optInt("vn"),
                    energiaRefDb = e.optDouble("er", -120.0),
                    energia16kDb = if (e.has("e16")) e.optDouble("e16") else null,
                    energia19kDb = if (e.has("e19")) e.optDouble("e19") else null,
                    energia24kPlusDb = if (e.has("e24")) e.optDouble("e24") else null
                )
            }
            fun optStr(k: String) = if (o.has(k) && !o.isNull(k)) {
                o.optString(k).takeIf { it.isNotBlank() && it != "null" }
            } else null
            PistaAudioFuente(
                id = o.getString("id"),
                proveedorId = o.optString("prov", id),
                uri = o.getString("uri"),
                nombreArchivo = o.optString("nom"),
                titulo = optStr("ti"),
                artista = optStr("ar"),
                album = optStr("al"),
                anio = if (o.has("an")) o.optInt("an") else null,
                pistaNumero = if (o.has("pn")) o.optInt("pn") else null,
                isrc = optStr("isrc"),
                duracionMs = if (o.has("dur")) o.optLong("dur") else null,
                caratulaUri = optStr("cov"),
                tieneLetra = o.optBoolean("tLet"),
                letraIncrustada = optStr("let"),
                rgTrackGainDb = if (o.has("rgG")) o.optDouble("rgG") else null,
                rgTrackPeak = if (o.has("rgP")) o.optDouble("rgP") else null,
                rgAlbumGainDb = if (o.has("rgAG")) o.optDouble("rgAG") else null,
                rgAlbumPeak = if (o.has("rgAP")) o.optDouble("rgAP") else null,
                calidadesDisponibles = cals,
                veredicto = ver,
                tamBytes = o.optLong("tam"),
                fechaModMs = o.optLong("fec"),
                md5Audio = optStr("md5"),
                encoder = optStr("enc"),
                espectro = esp
            )
        } catch (_: Throwable) { null }
    }

    private fun normalizar(t: String): String =
        Normalizer.normalize(t.lowercase(Locale.ROOT), Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "").trim()

    private fun sha256(s: String): String = sha256Bytes(s.toByteArray(Charsets.UTF_8))
    private fun sha256Bytes(b: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }
}
