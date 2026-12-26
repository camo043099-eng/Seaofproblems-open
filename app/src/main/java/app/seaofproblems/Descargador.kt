package app.seaofproblems

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.content.ContentValues
import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.MediaStore
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicLongArray
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.VideoStream

/** Lo que baja «Descargar todo» en una lista traída: una sola fuente para lo que se anuncia en pantalla y lo que se descarga. */
object FormatoDescargaLista {
    const val TIPO = "MP3"
    const val EXTENSION = "mp3"
    const val ETIQUETA = "MP3 · calidad máxima (VBR V0)"
}

data class DescargaLocal(
    val id: String,
    val titulo: String,
    val urlAudio: String,
    val urlVideo: String? = null,
    var progreso: Int = 0,
    var estado: String = "EN_COLA", // EN_COLA, DESCARGANDO, PAUSADO, COMPLETADO, ERROR
    var errorMsg: String? = null,
    var uriFinal: String? = null,
    val tipo: String = "MP4", // MP4, FLAC, WEBM
    val calidad: String? = null, // para desambiguar el nombre si ya existe («Título [1080p].mp4»)
    val caratulaUrl: String? = null, // miniatura de mayor resolución (Parte 24): lista de Descargados y archivo
    val perfil: String = "principal", // dueño del registro dentro de la app (los archivos del teléfono son del dispositivo)
    val extension: String? = null, // si viene, el archivo se guarda tal cual con esta extensión (p. ej. mp3 de SoundCloud)
    // Parte 35: para renovar enlaces caducados. Sin urlPagina la descarga se comporta como antes (sin renovación).
    val urlPagina: String? = null,      // URL de la página del video/pista (no la del flujo)
    val idAudio: IdFlujo? = null,       // identidad del flujo de audio elegido
    val idVideo: IdFlujo? = null,       // identidad del flujo de video elegido
    val refrescos: Int = 0,             // renovaciones de enlace usadas en esta tanda (no se persiste)
    val renovando: Boolean = false,     // transitorio: la fila muestra «Renovando enlace…»
    // Parte 37: veredicto del análisis espectral de un FLAC terminado (null = sin analizar). Ver Espectro.
    val verificacion: String? = null,
    val corteHz: Int = 0,
    // Parte 39: si viene, al terminar el audio NO se guarda como archivo nuevo: sustituye el de esa descarga (id) conservando sus etiquetas
    val reemplazaId: String? = null,
    // Pieza 1 (SOP 2.2): progreso REAL en bytes, solo en memoria (no se persiste). Una sola fuente para la notificación y la pantalla de Descargas.
    val bytesHechos: Long = 0L,
    val bytesTotal: Long = 0L,          // 0 = tamaño aún desconocido
    val velocidad: Long = 0L,           // bytes por segundo, suavizada
    val reiniciada: Boolean = false,    // la parte volvió a empezar de cero: se avisa en lugar de retroceder en silencio
    // Pieza 2 (SOP 2.2): duración en segundos de la pista (0 = desconocida; las descargas viejas se miden del archivo al comparar)
    val duracionSeg: Long = 0L,
    // Descarga inteligente (música): la hizo la app sola al oír la canción entera. Solo estas rotan; las fijadas no rotan nunca.
    val inteligente: Boolean = false,
    val fijada: Boolean = false,
    val creadaMs: Long = 0L
)

/** Identidad de un flujo: permite re-elegir el equivalente en un StreamInfo fresco, incluso tras reiniciar la app. */
data class IdFlujo(
    val formato: String, val entrega: String,
    val alto: Int = 0, val fps: Int = 0, val codec: String? = null,
    val bitrate: Int = 0, val pista: String? = null, val soloVideo: Boolean = false
) {
    fun aJson() = JSONObject().apply {
        put("formato", formato); put("entrega", entrega); put("alto", alto); put("fps", fps)
        codec?.let { put("codec", it) }; put("bitrate", bitrate); pista?.let { put("pista", it) }; put("soloVideo", soloVideo)
    }
    companion object {
        fun deJson(o: JSONObject?): IdFlujo? = o?.let {
            IdFlujo(it.optString("formato"), it.optString("entrega"), it.optInt("alto"), it.optInt("fps"),
                if (it.has("codec")) it.getString("codec") else null, it.optInt("bitrate"),
                if (it.has("pista")) it.getString("pista") else null, it.optBoolean("soloVideo"))
        }
    }
}

class Descargador private constructor(private val context: Context) {
    private val prefs = context.getSharedPreferences("descargas_prefs", Context.MODE_PRIVATE)
    // Cliente propio derivado del compartido (mismo pool y dispatcher) y SIN callTimeout: el de 35 s mataba llamadas sanas pero lentas.
    // Los estancamientos reales los corta el vigilante de 20 s sin bytes (intento()).
    private val client: OkHttpClient = app.seaofproblems.data.Http.cliente.newBuilder().callTimeout(0, java.util.concurrent.TimeUnit.MILLISECONDS).build()
    private val agente = "ExoPlayerLib/1.10.1"
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val semaphore = Semaphore(3) // Max 3 concurrent downloads

    private val _descargas = MutableStateFlow<List<DescargaLocal>>(emptyList())
    val descargas: StateFlow<List<DescargaLocal>> = _descargas.asStateFlow()

    // Deben existir antes del init: al recrearse el proceso, init ya retoma las descargas en cola
    private val trabajos = ConcurrentHashMap<String, Job>()
    private val enEspera: MutableSet<String> = java.util.Collections.synchronizedSet(HashSet())

    // B) Mientras haya descargas activas (DESCARGANDO o EN_COLA) el CPU no se duerme: sin esto MIUI mata el proceso al apagar la pantalla
    private var wakeLock: android.os.PowerManager.WakeLock? = null
    private val TOPE_WAKELOCK_MS = 3L * 60 * 60 * 1000   // seguridad: 3 h; se vuelve a pedir en cada cambio mientras siga habiendo trabajo

    private fun revisarWakeLock(lista: List<DescargaLocal>) {
        try {
            val activas = lista.any { it.estado == "DESCARGANDO" || it.estado == "EN_COLA" }
            val wl = wakeLock ?: (context.getSystemService(Context.POWER_SERVICE) as android.os.PowerManager)
                .newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "SOP:descargas").apply { setReferenceCounted(false) }.also { wakeLock = it }
            if (activas) { if (!wl.isHeld) wl.acquire(TOPE_WAKELOCK_MS) }
            else if (wl.isHeld) wl.release()
        } catch (e: Exception) {
            android.util.Log.w("Descargador", "wakelock: $e")
        }
    }

    init {
        cargarEstado()
        scope.launch { _descargas.collect { revisarWakeLock(it) } }
        // Huerfanas: figura DESCARGANDO pero ningun trabajo la ejecuta (el trabajo murio sin dejar estado, p. ej. al congelar MIUI el proceso): vuelve a la cola sola
        scope.launch {
            val vistas = HashMap<String, Int>()
            while (true) {
                delay(15_000)
                for (d in _descargas.value) {
                    if (d.estado != "DESCARGANDO") { vistas.remove(d.id); continue }
                    val activo = trabajos[d.id]?.isActive == true
                    if (activo) { vistas.remove(d.id); continue }
                    // dos revisiones seguidas (~30 s) sin trabajo: no se confunde con el instante entre trabajos
                    if ((vistas[d.id] ?: 0) >= 1) { vistas.remove(d.id); actualizarEstado(d.id, "EN_COLA"); procesarCola() }
                    else vistas[d.id] = 1
                }
            }
        }
        // A) lo que quedo en cola al recrearse el proceso se retoma solo desde su punto de control (y la notificacion vuelve a pintarse)
        if (_descargas.value.any { it.estado == "EN_COLA" }) iniciarServicio()
        procesarCola()
    }

    fun agregarDescarga(titulo: String, urlAudio: String, urlVideo: String? = null, tipo: String = "MP4", extension: String? = null, perfil: String = "principal", caratulaUrl: String? = null, calidad: String? = null,
                       urlPagina: String? = null, idAudio: IdFlujo? = null, idVideo: IdFlujo? = null, reemplazaId: String? = null, duracionSeg: Long = 0L, inteligente: Boolean = false, avisarDuplicada: Boolean = true): Boolean {
        if (!inteligente && avisarDuplicada) android.os.Handler(android.os.Looper.getMainLooper()).post {
            android.widget.Toast.makeText(context, "Para guardar, usa una extensión de descarga desde la reproducción.", android.widget.Toast.LENGTH_LONG).show()
        }
        return false
    }

    // ---------- Descarga inteligente de música ----------
    fun inteligenteActiva() = prefs.getBoolean("int_activa", true)
    fun fijarInteligenteActiva(v: Boolean) { prefs.edit().putBoolean("int_activa", v).apply() }
    fun inteligenteSoloWifi() = prefs.getBoolean("int_solo_wifi", true)
    fun fijarInteligenteSoloWifi(v: Boolean) { prefs.edit().putBoolean("int_solo_wifi", v).apply() }
    fun inteligenteTopeMb() = prefs.getInt("int_tope_mb", 500)
    fun fijarInteligenteTopeMb(v: Int) { prefs.edit().putInt("int_tope_mb", v).apply() }

    fun fijar(id: String, v: Boolean) { actualizar(id) { it.copy(fijada = v) }; guardarEstado() }

    /** ¿Hay ya una copia de AUDIO de esta pista (manual o inteligente, hecha o en curso, de cualquier formato)? Manda el mismo criterio del anti-duplicados. */
    fun yaTieneAudio(titulo: String, perfil: String, durSeg: Long, urlPagina: String?): Boolean =
        _descargas.value.filter { it.perfil == perfil && it.reemplazaId == null && it.estado != "ERROR" && it.urlVideo == null }.any { a ->
            val mismaPagina = urlPagina != null && a.urlPagina == urlPagina
            if (!mismaPagina && normalizar(a.titulo) != normalizar(titulo)) return@any false
            if (a.estado == "COMPLETADO" && !archivoExiste(a)) return@any false
            if (!mismaPagina && durSeg > 0) { val dA = if (a.estado == "COMPLETADO") duracionDe(a) else a.duracionSeg; if (dA > 0 && Math.abs(durSeg - dA) > 4) return@any false }
            true
        }

    private fun pesoInteligente(d: DescargaLocal): Long =
        if (d.estado == "COMPLETADO") tamanoArchivo(d).takeIf { it > 0 } ?: (d.duracionSeg * 245_000L / 8) else maxOf(d.bytesTotal, d.duracionSeg * 245_000L / 8)

    /** Espacio que ocupan las inteligentes de este perfil (hechas y en curso). */
    fun usoInteligente(perfil: String): Long = _descargas.value.filter { it.perfil == perfil && it.inteligente }.sumOf { pesoInteligente(it) }

    /**
     * Hace sitio para [necesario] bytes dentro del presupuesto de las inteligentes: borra primero las MENOS escuchadas y, a igualdad, las más antiguas.
     * No toca manuales ni fijadas. false = no se puede (la pista no cabe aunque se borre todo lo borrable).
     */
    fun liberarParaInteligente(perfil: String, necesario: Long, escuchas: (String?) -> Int): Boolean {
        val tope = inteligenteTopeMb() * 1024L * 1024L
        val propias = _descargas.value.filter { it.perfil == perfil && it.inteligente }
        var uso = propias.sumOf { pesoInteligente(it) }
        if (uso + necesario <= tope) return true
        val borrables = propias.filter { !it.fijada && it.estado == "COMPLETADO" }
            .sortedWith(compareBy<DescargaLocal> { escuchas(it.urlPagina) }.thenBy { it.creadaMs })
        val fijas = propias.filter { it.fijada || it.estado != "COMPLETADO" }.sumOf { pesoInteligente(it) }
        if (fijas + necesario > tope) return false
        for (d in borrables) {
            if (uso + necesario <= tope) break
            uso -= pesoInteligente(d)
            cancelarOBorrar(d.id)
        }
        return uso + necesario <= tope
    }

    private fun normalizar(t: String): String =
        java.text.Normalizer.normalize(t.lowercase(), java.text.Normalizer.Form.NFD).replace(Regex("\\p{Mn}+"), "").replace(Regex("[^a-z0-9]+"), " ").trim()

    /** Duración en segundos: la guardada o, para descargas viejas, la leída del archivo (0 = no se pudo). */
    private fun duracionDe(d: DescargaLocal): Long {
        if (d.duracionSeg > 0) return d.duracionSeg
        val uri = d.uriFinal ?: return 0L
        val r = android.media.MediaMetadataRetriever()
        return try {
            if (uri.startsWith("content://")) r.setDataSource(context, android.net.Uri.parse(uri)) else r.setDataSource(uri)
            (r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L) / 1000
        } catch (_: Exception) { 0L } finally { try { r.release() } catch (_: Exception) {} }
    }

    private fun archivoExiste(d: DescargaLocal): Boolean {
        val uri = d.uriFinal ?: return false
        return try {
            if (uri.startsWith("content://")) context.contentResolver.openFileDescriptor(android.net.Uri.parse(uri), "r")?.use { true } ?: false
            else File(uri).exists()
        } catch (_: Exception) { false }
    }

    /** ¿Son la misma pista? Mismo nombre (sin mayúsculas, tildes ni signos; el nombre ya lleva al artista), mismo tipo y duración con ±4 s de margen. */
    private fun mismaPista(a: DescargaLocal, titulo: String, esVideo: Boolean, tipo: String, durSeg: Long, urlPagina: String?, durA: Long): Boolean {
        if ((a.urlVideo != null) != esVideo || a.tipo != tipo) return false
        val mismaPagina = urlPagina != null && a.urlPagina == urlPagina
        if (!mismaPagina && normalizar(a.titulo) != normalizar(titulo)) return false
        if (!mismaPagina && durSeg > 0 && durA > 0 && Math.abs(durSeg - durA) > 4) return false   // mismo nombre pero otra versión
        return true
    }

    /** Descarga ya hecha (archivo presente) o en curso que coincide con la pedida; null si no hay. */
    fun buscarDuplicada(titulo: String, esVideo: Boolean, tipo: String, perfil: String, durSeg: Long, urlPagina: String?): DescargaLocal? =
        _descargas.value.filter { it.perfil == perfil && it.reemplazaId == null && it.estado != "ERROR" }.firstOrNull { a ->
            // las comprobaciones baratas primero: la duración solo se mide si el nombre coincide
            if ((a.urlVideo != null) != esVideo || a.tipo != tipo) return@firstOrNull false
            val mismaPagina = urlPagina != null && a.urlPagina == urlPagina
            if (!mismaPagina && normalizar(a.titulo) != normalizar(titulo)) return@firstOrNull false
            if (a.estado == "COMPLETADO" && !archivoExiste(a)) return@firstOrNull false   // registro huérfano: el archivo ya no está
            mismaPista(a, titulo, esVideo, tipo, durSeg, urlPagina, if (a.estado == "COMPLETADO") duracionDe(a) else a.duracionSeg)
        }

    /** Descargas (hechas o en curso) de estas páginas en este perfil: lo que bajó una lista traída. Solo coincide por página, nunca por nombre. */
    fun descargasDePaginas(urls: Set<String>, perfil: String): List<DescargaLocal> {
        val claves = urls.map { clavePagina(it) }.toSet()
        return _descargas.value.filter { d -> d.perfil == perfil && d.reemplazaId == null && d.estado != "ERROR" && d.urlPagina != null && clavePagina(d.urlPagina) in claves }
    }

    /** La misma página puede escribirse distinto (www / música / youtu.be): se compara por el id del video, o por la URL tal cual si no hay. */
    private fun clavePagina(url: String): String =
        Regex("""(?:[?&]v=|youtu\.be/|/shorts/|/embed/)([A-Za-z0-9_-]{11})""").find(url)?.groupValues?.get(1) ?: url.trim().trimEnd('/')

    /** La descarga completada de esta página en este perfil (null si no hay). */
    fun descargaCompletadaDe(urlPagina: String, perfil: String): DescargaLocal? =
        _descargas.value.firstOrNull { it.perfil == perfil && it.estado == "COMPLETADO" && it.urlPagina == urlPagina && archivoExiste(it) }

    /** ¿Esta página ya está descargada (con su archivo presente) en este perfil? Para la fila «Ya descargado» del menú. */
    fun yaDescargada(urlPagina: String, perfil: String): Boolean =
        _descargas.value.any { it.perfil == perfil && it.estado == "COMPLETADO" && it.urlPagina == urlPagina && archivoExiste(it) }

    /** Grupos de copias repetidas ya descargadas, cada uno con la MEJOR primero; las demás son las sobrantes (peor copia = más pequeña, y la más reciente si empatan). */
    fun gruposDuplicados(perfil: String): List<List<DescargaLocal>> {
        val hechas = _descargas.value.filter { it.perfil == perfil && it.estado == "COMPLETADO" && it.reemplazaId == null && archivoExiste(it) }
        val grupos = mutableListOf<MutableList<DescargaLocal>>()
        for (d in hechas) {
            val dd = duracionDe(d)
            val g = grupos.firstOrNull { gr -> mismaPista(gr[0], d.titulo, d.urlVideo != null, d.tipo, dd, null, duracionDe(gr[0])) }
            if (g != null) g.add(d) else grupos.add(mutableListOf(d))
        }
        return grupos.filter { it.size > 1 }.map { g ->
            g.sortedWith(compareByDescending<DescargaLocal> { tamanoArchivo(it) }.thenBy { hechas.indexOf(it) })
        }
    }

    private fun tamanoArchivo(d: DescargaLocal): Long {
        val uri = d.uriFinal ?: return 0L
        return try {
            if (uri.startsWith("content://")) context.contentResolver.openAssetFileDescriptor(android.net.Uri.parse(uri), "r")?.use { it.length } ?: 0L
            else File(uri).length()
        } catch (_: Exception) { 0L }
    }

    // Servicio en primer plano (notificación con progreso). Si el sistema lo impide, la descarga sigue igual
    private fun iniciarServicio() {
        try {
            androidx.core.content.ContextCompat.startForegroundService(
                context, android.content.Intent(context, ServicioDescargas::class.java)
            )
        } catch (e: Exception) {
            android.util.Log.w("Descargador", "No se pudo iniciar el servicio: $e")
        }
    }

    /** Borra el registro en la app de un perfil eliminado (no toca los archivos ya descargados en el teléfono). */
    fun olvidarPerfil(idPerfil: String) {
        _descargas.value.filter { it.perfil == idPerfil && (it.estado == "DESCARGANDO" || it.estado == "EN_COLA") }
            .forEach { actualizarEstado(it.id, "PAUSADO") }
        _descargas.value = _descargas.value.filter { it.perfil != idPerfil }
        guardarEstado()
    }

    fun pausar(id: String) {
        actualizarEstado(id, "PAUSADO")
        trabajos[id]?.cancel()   // pausa real: detiene los segmentos; los bytes ya bajados quedan en el punto de control
    }

    fun reanudar(id: String) {
        val target = _descargas.value.find { it.id == id }
        if (target != null && (target.estado == "PAUSADO" || target.estado == "ERROR")) {
            actualizar(id) { it.copy(estado = "EN_COLA", errorMsg = null, refrescos = 0, renovando = false) }
            iniciarServicio()
            procesarCola()
        }
    }

    fun cancelarOBorrar(id: String) {
        val target = _descargas.value.find { it.id == id } ?: return
        if (target.estado == "DESCARGANDO" || target.estado == "EN_COLA") {
            actualizarEstado(id, "PAUSADO") // Pause first to stop the job
        }
        trabajos[id]?.cancel()
        borrarTemporales(id)
        if (target.uriFinal != null) {
            try {
                if (target.uriFinal!!.startsWith("content://")) {
                    context.contentResolver.delete(android.net.Uri.parse(target.uriFinal), null, null)
                } else {
                    File(target.uriFinal!!).delete()
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
        _descargas.value = _descargas.value.filter { it.id != id }
        guardarEstado()
        procesarCola()
    }

    private val cerrojo = Any()

    private fun actualizar(id: String, f: (DescargaLocal) -> DescargaLocal) {
        synchronized(cerrojo) {
            _descargas.value = _descargas.value.map { if (it.id == id) f(it) else it }
            guardarEstado()
        }
    }

    private fun actualizarEstado(id: String, estado: String, progreso: Int? = null, errorMsg: String? = null, uriFinal: String? = null) {
        if (estado != "DESCARGANDO") medidores.remove(id)
        actualizar(id) {
            it.copy(
                estado = estado,
                progreso = progreso ?: it.progreso,
                errorMsg = errorMsg ?: it.errorMsg,
                uriFinal = uriFinal ?: it.uriFinal,
                renovando = if (estado == "DESCARGANDO") it.renovando else false
            )
        }
    }

    // Un avance tardío de un segmento ya cancelado no debe devolver a DESCARGANDO una descarga pausada
    private fun actualizarProgreso(id: String, progreso: Int) {
        actualizar(id) { if (it.estado == "DESCARGANDO") it.copy(progreso = progreso) else it }
    }

    /** Medidor de bytes reales por descarga: suma las partes (audio, video) y calcula porcentaje, falta y velocidad. */
    private class Medidor(var topeDescarga: Int) {
        val hecho = LongArray(2)
        val total = LongArray(2)
        var ultEmision = 0L
        var ultT = 0L
        var ultB = 0L
        var vel = 0.0
        var pctMostrado = 0
        var bytesMostrados = 0L
    }
    private val medidores = ConcurrentHashMap<String, Medidor>()

    /** parte 0 = audio, 1 = video. total 0 = desconocido (el total de esa parte no cuenta hasta saberse). */
    private fun reportarBytes(id: String, parte: Int, hecho: Long, total: Long) {
        val m = medidores[id] ?: return
        var emitir = false
        var pct = 0; var h = 0L; var t = 0L; var v = 0L; var reinicio = false
        synchronized(m) {
            m.hecho[parte] = hecho
            if (total > 0) m.total[parte] = total
            h = m.hecho[0] + m.hecho[1]
            t = maxOf(m.total[0] + m.total[1], h)
            if (h < m.bytesMostrados) {
                // Nunca retrocede salvo que la parte haya vuelto a empezar de cero (entonces se avisa)
                if (h * 100 <= maxOf(t, 1L)) { reinicio = true; m.bytesMostrados = h; m.pctMostrado = 0 } else return
            }
            val ahora = System.currentTimeMillis()
            if (m.ultT == 0L) { m.ultT = ahora; m.ultB = h }
            val dt = ahora - m.ultT
            if (dt >= 1000) {
                val inst = (h - m.ultB) * 1000.0 / dt
                m.vel = if (m.vel <= 0.0) inst else m.vel * 0.6 + inst * 0.4
                m.ultT = ahora; m.ultB = h
            }
            val bruto = if (t > 0) (h * 100 / t).toInt() else 0
            pct = minOf(bruto, m.topeDescarga)       // nunca llega a 100 antes de estar completo y verificado
            if (pct < m.pctMostrado) pct = m.pctMostrado
            m.pctMostrado = pct; m.bytesMostrados = h
            v = m.vel.toLong()
            if (ahora - m.ultEmision >= 500 || reinicio) { m.ultEmision = ahora; emitir = true }
        }
        if (emitir) actualizar(id) {
            if (it.estado != "DESCARGANDO") it
            else it.copy(progreso = pct, bytesHechos = h, bytesTotal = t, velocidad = v, reiniciada = reinicio || it.reiniciada)
        }
    }

    private fun procesarCola() = Unit  // Las transferencias pertenecen a la extensión elegida.

    private suspend fun ejecutarDescarga(descarga: DescargaLocal, reintentoArchivo: Boolean = false) {
        actualizarEstado(descarga.id, "DESCARGANDO")
        try {
            val cacheDir = File(context.cacheDir, "descargas").apply { mkdirs() }
            val audioFile = File(cacheDir, "${descarga.id}_audio.tmp")
            val videoFile = if (descarga.urlVideo != null) File(cacheDir, "${descarga.id}_video.tmp") else null

            // Progreso REAL en bytes. Con conversión (mp3/flac) la bajada ocupa hasta el 90 % y la conversión el resto; con mezcla, hasta el 99 %
            val conversion = descarga.urlVideo == null && (descarga.extension == "mp3" || descarga.extension == "flac")
            val medidor = Medidor(if (conversion) 90 else 99)
            medidores[descarga.id] = medidor
            // Se sondea el tamaño de cada parte antes de empezar para que el total sea real desde el primer momento (si no se puede, se va sabiendo)
            if (!esHls(descarga.urlAudio) && descarga.tipo != "ARCHIVO") try { medidor.total[0] = sondear(descarga.urlAudio).first } catch (_: Exception) {}
            if (descarga.urlVideo != null && !esHls(descarga.urlVideo)) try { medidor.total[1] = sondear(descarga.urlVideo).first } catch (_: Exception) {}

            // 1. Download Audio
            val avance = AtomicLong(0)                 // bytes que han llegado: lo mira el vigilante de progreso cero
            bajarParte(descarga.id, false, audioFile, avance) { h, t -> reportarBytes(descarga.id, 0, h, t) }

            // 2. Download Video if exists
            if (descarga.urlVideo != null && videoFile != null) {
                bajarParte(descarga.id, true, videoFile, avance) { h, t -> reportarBytes(descarga.id, 1, h, t) }
            }
            actualizar(descarga.id) { it.copy(velocidad = 0L) }

            // 3. Mux or prepare final file (E-001: si el sistema vació la caché, lo bajado ya no está: se rehace desde cero)
            exigir(audioFile)
            videoFile?.let { exigir(it) }
            val extension = descarga.extension ?: if (videoFile != null) "mp4" else "m4a"
            val finalTmp = File(cacheDir, "${descarga.id}_final.$extension")

            if (videoFile != null && extension == "mkv") {
                Mkv.unir(videoFile.absolutePath, audioFile.absolutePath, finalTmp)   // VP9 + Opus sin recodificar, en Matroska
                videoFile.delete()
                audioFile.delete()
            } else if (videoFile != null) {
                muxFiles(videoFile.absolutePath, audioFile.absolutePath, finalTmp.absolutePath, extension == "webm")
                if (extension != "webm") restituirRetardoDeVideo(finalTmp)
                videoFile.delete()
                audioFile.delete()
            } else if (extension == "m4a" && esHls(descarga.urlAudio)) {
                // HLS fMP4 concatenado -> M4A normal con índice y duración (copia de muestras, sin recodificar)
                remuxarAudio(audioFile.absolutePath, finalTmp.absolutePath)
                audioFile.delete()
            } else if (extension == "mp3" || extension == "flac") {
                // Orden del dueño: YouTube -> MP3, SoundCloud -> FLAC. Se decodifica la mejor pista que entrega el sitio y se codifica.
                var fuente = audioFile
                if (esHls(descarga.urlAudio)) {
                    fuente = File(cacheDir, "${descarga.id}_src.m4a")
                    remuxarAudio(audioFile.absolutePath, fuente.absolutePath)
                    audioFile.delete()
                }
                val prog: (Int) -> Unit = { p -> actualizarProgreso(descarga.id, 90 + p / 10) }   // la conversión sí es un porcentaje
                try {
                    if (extension == "mp3") {
                        // Parte 36: la sonoridad se mide en la misma pasada de decodificación y se escribe como ReplayGain (ID3 TXXX)
                        val rg = Conversor.aMp3(fuente, finalTmp, prog)
                        val ok = rg?.let { Etiquetas.ponerReplayGainMp3(finalTmp, it) } ?: false
                        android.util.Log.d("ReplayGain", "${descarga.titulo}: mp3 ${rg?.let { "LUFS=%.2f ganancia=%s pico=%s".format(it.lufs, Sonoridad.textoGanancia(it), Sonoridad.textoPico(it)) } ?: "sin medida"} escrito=$ok")
                    } else Conversor.aFlac(fuente, finalTmp, descarga.tipo == "FLAC24",
                        descarga.caratulaUrl?.let { Caratulas.bytesDe(it) }, prog)
                } finally { fuente.delete() }
            } else {
                exigir(audioFile)
                if (!audioFile.renameTo(finalTmp)) { audioFile.copyTo(finalTmp, overwrite = true); audioFile.delete() }
            }

            // Parte 39: reemplazo de audio: se escribe dentro del archivo viejo (nombre, etiquetas, carátula y fecha se conservan) y no queda registro nuevo
            if (descarga.reemplazaId != null) {
                val viejo = _descargas.value.find { it.id == descarga.reemplazaId }?.uriFinal
                val ok = viejo != null && Biblioteca.aplicarReemplazo(context, viejo, finalTmp, extension)
                finalTmp.delete(); borrarTemporales(descarga.id)
                if (!ok) throw IOException("No se pudo reemplazar el audio")
                synchronized(cerrojo) { _descargas.value = _descargas.value.filter { it.id != descarga.id }; guardarEstado() }
                return
            }

            // 3b. Carátula incrustada en el audio (el sonido no se toca: solo se añade la imagen). Si falla, el archivo queda como estaba.
            if (videoFile == null && descarga.caratulaUrl != null && extension != "flac") {
                val img = Caratulas.bytesDe(descarga.caratulaUrl)
                if (img != null) {
                    val ok = Caratulas.incrustar(finalTmp, img, extension)
                    android.util.Log.d("CARATULA", "${descarga.titulo}: incrustada=$ok ($extension)")
                }
            }

            // 3c. La letra dentro del propio archivo (etiqueta de letra, USLT): viaja con él. Sincronizada si la hay; sin letra, el archivo queda como estaba.
            if (videoFile == null && extension == "mp3") {
                try {
                    val letra = withTimeoutOrNull(9000) { withContext(Dispatchers.IO) { letraDeDescarga(descarga) } }
                    val txt = letra?.sincronizada?.takeIf { it.isNotBlank() } ?: letra?.plana?.takeIf { it.isNotBlank() }
                    if (txt != null) {
                        val antes = finalTmp.length()
                        val ok = Etiquetas.aplicarMp3(finalTmp, listOf(Etiquetas.marcoLetra(txt)))
                        android.util.Log.d("LETRA_ARCHIVO", "${descarga.titulo}: incrustada=$ok ${antes}B -> ${finalTmp.length()}B (${if (letra?.sincronizada.isNullOrBlank()) "plana" else "sincronizada"})")
                    }
                } catch (_: Throwable) {}
            }

            // 4. Save to MediaStore
            val isVideo = videoFile != null
            val finalUriStr = moveToMediaStore(finalTmp, nombreLibre(descarga.titulo, extension, descarga.calidad ?: extension.uppercase()), extension, isVideo)

            borrarTemporales(descarga.id)
            medidores.remove(descarga.id)
            actualizarEstado(descarga.id, "COMPLETADO", progreso = 100, uriFinal = finalUriStr)
            if (extension == "flac") verificarFlac(descarga.id, finalUriStr)   // Parte 37: en segundo plano; nunca bloquea ni retrasa la descarga
            guardarLetraSiEsCancion(descarga, finalUriStr)   // la letra viaja con la descarga: en segundo plano, en silencio
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            if (!currentCoroutineContext().isActive) throw CancellationException("Descarga pausada") // un call.cancel() llega como IOException
            // E-001: un temporal desaparecido (el sistema vacía la caché) no deja la descarga muerta: se rehace una vez desde cero
            if (!reintentoArchivo && archivoPerdido(e)) {
                android.util.Log.w("Descargador", "[${descarga.id}] temporal perdido ($e); se rehace desde cero")
                borrarTemporales(descarga.id)
                medidores.remove(descarga.id)
                val actual = _descargas.value.find { it.id == descarga.id }
                if (actual != null && actual.estado == "DESCARGANDO") { ejecutarDescarga(actual, reintentoArchivo = true); return }
            }
            android.util.Log.e("Descargador", "Descarga fallida: ${descarga.titulo}", e)
            val errorMsg = when {
                e is ErrorEnlaceCaducado -> "El enlace caducó y no se pudo renovar"
                e is ErrorHttp && (e.codigo == 401 || e.codigo == 403 || e.codigo == 410) -> "El enlace del video caducó. Inténtalo de nuevo."
                e is ErrorHttp -> "El servidor no respondió bien (${e.codigo}). Inténtalo de nuevo."
                e.message?.contains("ENOSPC") == true -> "No hay espacio suficiente en el teléfono."
                archivoPerdido(e) -> "Se perdió el archivo temporal de la descarga. Inténtalo de nuevo."
                e is java.net.UnknownHostException || e is java.net.SocketTimeoutException || e is java.net.ConnectException -> "Sin conexión. Revisa tu internet e inténtalo de nuevo."
                else -> "No se pudo descargar. Inténtalo de nuevo."
            }
            RegistroLocal.registrar("descargas", e, "Descargas")
            actualizarEstado(descarga.id, "ERROR", errorMsg = errorMsg)
        }
    }

    /** La letra se busca al terminar la descarga (hay red) y queda en la caché del reproductor, bajo la URI final: así se ve sin conexión. */
    /** La letra de esta descarga (título «Artista - Título» o solo título); null si no hay. Llamar fuera del hilo de pantalla. */
    fun letraDeDescarga(descarga: DescargaLocal): Letras.Letra? {
        val t = descarga.titulo
        val i = t.indexOf(" - ")
        val artista = if (i >= 0) t.substring(0, i).trim() else ""
        val titulo = if (i >= 0) t.substring(i + 3).trim() else t
        return try { Letras.buscar(titulo, artista, descarga.duracionSeg.toDouble()) } catch (_: Exception) { null }
    }

    fun guardarLetraSiEsCancion(descarga: DescargaLocal, uriFinal: String?) {
        if (descarga.urlVideo != null || uriFinal == null) return
        scope.launch(Dispatchers.IO) {
            try {
                val prefs = context.getSharedPreferences(if (descarga.perfil == "principal") "letras" else "letras_" + descarga.perfil, Context.MODE_PRIVATE)
                val clave = "letra4:$uriFinal"
                if (!prefs.getString(clave, null).isNullOrBlank()) return@launch
                val t = descarga.titulo
                val i = t.indexOf(" - ")
                val artista = if (i >= 0) t.substring(0, i).trim() else ""
                val titulo = if (i >= 0) t.substring(i + 3).trim() else t
                val letra = try { Letras.buscar(titulo, artista, descarga.duracionSeg.toDouble()) } catch (_: Exception) { null } ?: return@launch
                prefs.edit().putString(clave, Letras.aJson(letra)).apply()
            } catch (_: Throwable) {}
        }
    }

    /** Parte 37: decodifica ~30 s, estima el corte espectral por FFT y guarda el veredicto. Si algo falla, no pasa nada. */
    fun verificarFlac(id: String, uri: String) {
        scope.launch(Dispatchers.Default) {
            try {
                Thread.currentThread().priority = Thread.MIN_PRIORITY
                val abrir: (MediaExtractor) -> Unit = { ex ->
                    if (uri.startsWith("content://")) ex.setDataSource(context, android.net.Uri.parse(uri), null) else ex.setDataSource(uri)
                }
                var m = Conversor.muestraMono(abrir, 0.25, 30)
                if (m == null || m.first.size < 4096 * 40) m = Conversor.muestraMono(abrir, 0.0, 30) ?: m   // pista corta: desde el principio
                val med = m?.let { Espectro.analizar(it.first, it.first.size, it.second) }
                android.util.Log.d("VerificarFlac", "$id: corte=${med?.corteHz} Hz veredicto=${med?.veredicto}")
                if (med != null) actualizar(id) { it.copy(verificacion = med.veredicto, corteHz = med.corteHz) }
            } catch (_: Throwable) {}
        }
    }

    class ErrorHttp(val codigo: Int) : IOException("HTTP $codigo")
    class ErrorEnlaceCaducado : IOException("El enlace caducó y no se pudo renovar")
    private class EnlaceEstancado : IOException("Sin avance durante 20 s")
    private class ErrorTransitorio(m: String) : IOException(m)

    // ---------- Parte 35: resistencia ante enlaces caducados (patrón de Mornye: transfer_policy + segments/chunked) ----------
    private val MAX_REFRESCOS = 3
    private val MAX_REINTENTOS = 5
    private val SIN_AVANCE_MS = 20_000L
    private val ESTADOS_CADUCADO = setOf(401, 403, 410)

    private fun retraso(n: Int): Long = minOf(500L shl n.coerceIn(0, 4), 8000L) // 500 ms → 1 s → 2 s → 4 s → 8 s (tope)

    private fun transitorio(e: Throwable): Boolean = when (e) {
        is ErrorHttp -> e.codigo == 408 || e.codigo == 425 || e.codigo == 429 || e.codigo >= 500
        is ErrorTransitorio, is java.net.SocketException, is java.net.SocketTimeoutException, is java.io.EOFException,
        is javax.net.ssl.SSLException, is java.net.UnknownHostException -> true
        else -> false
    }

    // Un intento con vigilante: si no entra ni un byte en 20 s y no hay error, aborta el intento con EnlaceEstancado
    private suspend fun intento(avance: AtomicLong, bloque: suspend () -> Unit) = coroutineScope {
        val libre = AtomicBoolean(true)   // bandera de un solo disparo NUEVA en cada intento: cada estancamiento de 20 s se corta siempre
        val vigilante = launch {
            var ultimo = avance.get()
            var desde = System.currentTimeMillis()
            while (true) {
                delay(1000)
                val a = avance.get()
                if (a != ultimo) { ultimo = a; desde = System.currentTimeMillis() }
                else if (System.currentTimeMillis() - desde >= SIN_AVANCE_MS && libre.compareAndSet(true, false)) throw EnlaceEstancado()
            }
        }
        try { bloque() } finally { vigilante.cancel() }
    }

    // Baja audio o video con reintentos con espera creciente y renovación de enlace ante 401/403/410 o progreso cero
    private suspend fun bajarParte(id: String, esVideo: Boolean, destino: File, avance: AtomicLong, progreso: (Long, Long) -> Unit) {
        var transitorios = 0
        var espera = 0
        var perdidos = 0
        while (true) {
            val d = _descargas.value.find { it.id == id } ?: throw CancellationException("Descarga eliminada")
            val url = (if (esVideo) d.urlVideo else d.urlAudio) ?: return
            val antes = avance.get()
            try {
                intento(avance) {
                    if (!esVideo && d.tipo == "ARCHIVO") descargarSimple(url, destino, progreso, avance)
                    else if (esHls(url)) descargarHls(url, destino, progreso, avance)
                    else descargarPorChunks(url, destino, progreso, avance)
                }
                actualizar(id) { it.copy(renovando = false) }
                return
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive() // pausa/cancelación: un call.cancel() llega como IOException
                if (avance.get() != antes) { transitorios = 0; espera = 0 }
                if (archivoPerdido(e) && perdidos++ == 0) {
                    // E-001: el parcial o su carpeta desaparecieron a mitad: esta parte empieza de nuevo
                    android.util.Log.w("Descargador", "[$id] ${if (esVideo) "video" else "audio"}: $e; la parte empieza de nuevo")
                    destino.delete(); archivoPunto(destino).delete()
                    continue
                }
                val caducado = e is EnlaceEstancado || (e is ErrorHttp && e.codigo in ESTADOS_CADUCADO)
                if (caducado) {
                    android.util.Log.w("Descargador", "[$id] ${if (esVideo) "video" else "audio"}: ${e.message}; se intenta renovar el enlace")
                    if (d.urlPagina == null) { // sin URL de página (estado viejo o archivo suelto): como antes
                        if (e is EnlaceEstancado) { delay(retraso(espera++)); continue }
                        throw e
                    }
                    if (!refrescarEnlace(id, e.message ?: "")) throw ErrorEnlaceCaducado()
                } else {
                    if (!transitorio(e) || ++transitorios > MAX_REINTENTOS) throw e
                    android.util.Log.w("Descargador", "[$id] reintento $transitorios/$MAX_REINTENTOS tras: $e")
                }
                delay(retraso(espera++))
            }
        }
    }

    /** Re-resuelve la página, re-elige el flujo equivalente y sustituye la URL. false = refrescos agotados. */
    private suspend fun refrescarEnlace(id: String, motivo: String): Boolean {
        val d = _descargas.value.find { it.id == id } ?: return false
        val pagina = d.urlPagina ?: return false
        if (d.refrescos >= MAX_REFRESCOS) return false
        val n = d.refrescos + 1
        actualizar(id) { it.copy(refrescos = n, renovando = true) }
        android.util.Log.i("Descargador", "[$id] REFRESCO $n/$MAX_REFRESCOS de «${d.titulo}» ($motivo) → $pagina")
        try {
            val info = withContext(Dispatchers.IO) { StreamInfo.getInfo(Sitios.servicioDe(pagina), pagina) }
            val nuevoAudio = d.idAudio?.let { elegirAudio(info, it) }
            val nuevoVideo = d.idVideo?.let { elegirVideo(info, it) }
            if ((d.idAudio != null && nuevoAudio == null) || (d.idVideo != null && nuevoVideo == null)) {
                android.util.Log.w("Descargador", "[$id] REFRESCO $n: no hay flujo equivalente en la información nueva")
            } else {
                actualizar(id) { it.copy(urlAudio = nuevoAudio?.content ?: it.urlAudio, urlVideo = nuevoVideo?.content ?: it.urlVideo) }
                android.util.Log.i("Descargador", "[$id] REFRESCO $n: enlace renovado, se reanuda desde los bytes ya descargados")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            android.util.Log.w("Descargador", "[$id] REFRESCO $n falló: $e")
        }
        return true // el refresco se gastó; si no sirvió, el siguiente 401/403/410 gasta otro hasta agotar los 3
    }

    private fun elegirAudio(info: StreamInfo, id: IdFlujo): AudioStream? {
        val c = (info.audioStreams ?: emptyList()).filter {
            it.isUrl && it.content.isNotBlank() && it.format?.name == id.formato && it.deliveryMethod.name == id.entrega
        }
        return c.minWithOrNull(compareBy<AudioStream>({ if (id.pista != null && it.audioTrackId == id.pista) 0 else 1 },
            { Math.abs(maxOf(it.averageBitrate, it.bitrate) - id.bitrate) }))
    }

    private fun elegirVideo(info: StreamInfo, id: IdFlujo): VideoStream? {
        val todos = (if (id.soloVideo) info.videoOnlyStreams else info.videoStreams) ?: emptyList()
        val c = todos.filter { it.isUrl && it.content.isNotBlank() && it.format?.name == id.formato && it.deliveryMethod.name == id.entrega && it.height == id.alto }
        return c.minWithOrNull(compareBy<VideoStream>({ if (id.codec != null && (it.codec ?: "").take(4) == id.codec.take(4)) 0 else 1 },
            { Math.abs(it.fps - id.fps) }, { Math.abs(it.bitrate - id.bitrate) }))
    }

    // ---------- Punto de control en disco (por archivo temporal): bytes hechos por trozo, o segmentos HLS hechos ----------
    private fun archivoPunto(destino: File) = File(destino.path + ".json")
    private fun leerPunto(destino: File): JSONObject? = try {
        archivoPunto(destino).takeIf { it.exists() }?.readText()?.let { JSONObject(it) }
    } catch (_: Exception) { null }
    private fun guardarPunto(destino: File, o: JSONObject) {
        try { archivoPunto(destino).writeText(o.toString()) } catch (_: Exception) {}
    }
    // ---------- E-001: archivos temporales que desaparecen (el sistema vacía la caché en aparatos con poco espacio) ----------
    private class ParcialPerdido(f: File) : IOException("Temporal perdido: ${f.name}")
    private fun asegurarCarpeta(f: File) { f.parentFile?.let { if (!it.exists()) it.mkdirs() } }
    private fun exigir(f: File) { if (!f.exists()) throw ParcialPerdido(f) }
    private fun archivoPerdido(e: Throwable): Boolean =
        e is ParcialPerdido || (e is java.io.FileNotFoundException && e.message?.contains("ENOENT") == true)

    private fun borrarTemporales(id: String) {
        File(context.cacheDir, "descargas").listFiles { f -> f.name.startsWith(id) }?.forEach { it.delete() }
    }

    // Petición cancelable: al cancelar la corrutina (pausa, vigilante) se cancela la llamada de OkHttp aunque esté bloqueada
    private suspend fun <T> llamar(req: Request, bloque: (okhttp3.Response) -> T): T = withContext(Dispatchers.IO) {
        val call = client.newCall(req)
        val vigia = launch { try { awaitCancellation() } finally { call.cancel() } } // al cancelar la corrutina se aborta la llamada bloqueada
        try { call.execute().use(bloque) } finally { vigia.cancel() }
    }

    private fun esHls(url: String) = android.net.Uri.parse(url).path.orEmpty().endsWith(".m3u8", ignoreCase = true)

    // Lista HLS de medios (SoundCloud): se baja la inicialización (EXT-X-MAP) y los segmentos EN ORDEN y se concatenan tal cual,
    // sin recodificar (fMP4/AAC -> .m4a, MP3 -> .mp3). Si el flujo está cifrado o es una lista maestra, error visible.
    private suspend fun descargarHls(url: String, destFile: File, onProgress: (Long, Long) -> Unit, avance: AtomicLong) = withContext(Dispatchers.IO) {
        val base = java.net.URI(url)
        val texto = llamar(Request.Builder().url(url).header("User-Agent", agente).build()) { r ->
            if (!r.isSuccessful) throw ErrorHttp(r.code)
            r.body?.string() ?: throw IOException("Lista vacía")
        }
        if (!texto.startsWith("#EXTM3U")) throw IOException("Lista HLS no válida")
        if (texto.contains("#EXT-X-STREAM-INF")) throw IOException("Lista HLS maestra no soportada")
        if (Regex("#EXT-X-KEY:(?!METHOD=NONE)").containsMatchIn(texto)) throw IOException("HLS cifrado no soportado")
        fun absoluta(u: String) = base.resolve(u).toString()
        val partes = mutableListOf<String>()
        Regex("#EXT-X-MAP:.*URI=\"([^\"]+)\"").find(texto)?.let { partes.add(absoluta(it.groupValues[1])) }
        texto.lineSequence().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }.forEach { partes.add(absoluta(it)) }
        if (partes.isEmpty()) throw IOException("Lista HLS sin segmentos")
        // Reanudar: segmentos completos ya concatenados (la lista nueva debe tener el mismo número de partes)
        val punto = leerPunto(destFile)
        var primero = 0
        var bytes = 0L
        if (punto != null && punto.optInt("n", -1) == partes.size && destFile.exists() && punto.optLong("bytes") <= destFile.length()) {
            primero = punto.optInt("hechos"); bytes = punto.optLong("bytes")
        }
        asegurarCarpeta(destFile)
        java.io.FileOutputStream(destFile, true).use { salida ->
            if (salida.channel.size() < bytes) throw ParcialPerdido(destFile)   // lo ya bajado desapareció: no se sigue encima de un hueco
            salida.channel.truncate(bytes)
            for (i in primero until partes.size) {
                llamar(Request.Builder().url(partes[i]).header("User-Agent", agente).build()) { r ->
                    if (!r.isSuccessful) throw ErrorHttp(r.code)
                    val cuerpo = r.body ?: throw IOException("Segmento vacío")
                    val buf = ByteArray(16384)
                    cuerpo.byteStream().use { entrada ->
                        var n: Int
                        while (entrada.read(buf).also { n = it } != -1) { salida.write(buf, 0, n); avance.addAndGet(n.toLong()) }
                    }
                }
                salida.flush()
                bytes = salida.channel.size()
                guardarPunto(destFile, JSONObject().put("n", partes.size).put("hechos", i + 1).put("bytes", bytes))
                onProgress(bytes, bytes * partes.size / (i + 1))   // total estimado por la media de los segmentos ya bajados
            }
        }
        if (destFile.length() <= 0L) throw IOException("Descarga vacía")
    }

    // Tamaño total: GET Range 0-0 (los HEAD de googlevideo fallan a menudo); Content-Range manda
    private suspend fun tamanoTotal(url: String): Long {
        val req = Request.Builder().url(url).header("User-Agent", agente).header("Range", "bytes=0-0").build()
        val medido = llamar(req) { r ->
            if (!r.isSuccessful) throw ErrorHttp(r.code)
            val cr = r.header("Content-Range")?.substringAfter('/')?.toLongOrNull()
            val cl = r.header("Content-Length")?.toLongOrNull()
            if (cr != null && cr > 0) cr else if (r.code == 200 && cl != null && cl > 0) cl else null
        }
        if (medido != null) return medido
        val clen = android.net.Uri.parse(url).getQueryParameter("clen")?.toLongOrNull()
        return clen ?: throw IOException("Unknown length")
    }

    // Parte 49: el archivo se parte en SEGMENTOS de SEGMENTO_BYTES y se bajan 4 a la vez (2 con datos móviles); cada uno se escribe en su
    // posición exacta del archivo final (sin temporales por segmento). El punto de control guarda los bytes hechos de CADA segmento, así
    // que reanudar (pausa, corte de red, enlace caducado, reinicio de la app) no repite lo ya bajado. Cada segmento reintenta solo con el
    // backoff de la Parte 35; si el enlace caduca (401/403/410) el error sube a bajarParte, que lo renueva UNA vez para todos.
    // Sin rangos (la respuesta no es 206), tamaño desconocido o archivo chico (< 1 MB): una sola conexión, como antes.
    // Medido en el teléfono: una canción típica de YouTube pesa ~2,5 MB (con rangos=true) y con el umbral de 4 MB se bajaba con UNA
    // conexión. Segmentos de 512 KB y umbral de 1 MB: una pista de 2,5 MB queda en 5 segmentos repartidos entre los trabajadores.
    private val SEGMENTO_BYTES = 512L * 1024
    private val MINIMO_SEGMENTAR = 1L * 1024 * 1024

    private fun hayDatosMoviles(): Boolean = try {
        (context.getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager).isActiveNetworkMetered
    } catch (_: Exception) { false }

    /** (tamaño total, ¿acepta rangos?). Tamaño 0 = desconocido. Los errores HTTP reales se propagan (para el refresco de enlace). */
    private suspend fun sondear(url: String): Pair<Long, Boolean> {
        val req = Request.Builder().url(url).header("User-Agent", agente).header("Range", "bytes=0-0").build()
        val medido = llamar(req) { r ->
            if (!r.isSuccessful) throw ErrorHttp(r.code)
            val cr = r.header("Content-Range")?.substringAfter('/')?.toLongOrNull()
            val cl = r.header("Content-Length")?.toLongOrNull()
            if (r.code == 206 && cr != null && cr > 0) cr to true
            else (cl ?: 0L) to false
        }
        if (medido.second) return medido
        val clen = android.net.Uri.parse(url).getQueryParameter("clen")?.toLongOrNull() ?: 0L
        return (if (medido.first > 0) medido.first else clen) to false
    }

    private suspend fun descargarPorChunks(url: String, destFile: File, onProgress: (Long, Long) -> Unit, avance: AtomicLong) = coroutineScope {
        val (size, rangos) = sondear(url)
        if (!rangos || size < MINIMO_SEGMENTAR) {
            android.util.Log.d("Descargador", "una conexión (rangos=$rangos, tamaño=$size)")
            destFile.parentFile?.let { File(it, destFile.name + ".json").delete() }
            descargarSimple(url, destFile, onProgress, avance)
            return@coroutineScope
        }
        val n = ((size + SEGMENTO_BYTES - 1) / SEGMENTO_BYTES).toInt()
        val hechos = AtomicLongArray(n)
        val punto = leerPunto(destFile)
        val valido = punto != null && punto.optLong("total") == size && punto.optLong("seg") == SEGMENTO_BYTES && destFile.exists() &&
            destFile.length() == size && punto.optJSONArray("hechos")?.length() == n
        withContext(Dispatchers.IO) {
            if (valido) {
                val arr = punto!!.getJSONArray("hechos")
                for (i in 0 until n) hechos.set(i, arr.getLong(i))
            } else {
                verificarEspacio(size)
                asegurarCarpeta(destFile)
                RandomAccessFile(destFile, "rw").use { it.setLength(0); it.setLength(size) }
            }
        }
        fun guardar() = guardarPunto(destFile, JSONObject().put("total", size).put("seg", SEGMENTO_BYTES).put("hechos", JSONArray((0 until n).map { hechos.get(it) })))
        var totalRead = (0 until n).sumOf { hechos.get(it) }
        onProgress(totalRead, size)
        guardar()

        val siguiente = java.util.concurrent.atomic.AtomicInteger(0)
        val trabajadores = if (hayDatosMoviles()) 2 else 4
        android.util.Log.d("Descargador", "segmentado: ${size} bytes, $n segmentos, $trabajadores en paralelo")
        var ultimoGuardado = System.currentTimeMillis()

        suspend fun bajarSegmento(i: Int) {
            val inicio = i * SEGMENTO_BYTES
            val fin = minOf(inicio + SEGMENTO_BYTES, size) - 1
            val esperado = fin - inicio + 1
            var fallos = 0
            while (hechos.get(i) < esperado) {
                val desde = inicio + hechos.get(i)
                val req = Request.Builder().url(url).header("User-Agent", agente).header("Range", "bytes=$desde-$fin").build()
                try {
                    llamar(req) { response ->
                        if (response.code != 206) throw ErrorHttp(response.code)   // sin 206 no hay garantía de que el trozo sea el pedido
                        val stream = (response.body ?: throw IOException("Empty body")).byteStream()
                        exigir(destFile)   // "rw" crearía uno vacío y los trozos ya bajados se perderían en silencio
                        RandomAccessFile(destFile, "rw").use { raf ->
                            raf.seek(desde)
                            val buffer = ByteArray(16384)
                            var read: Int
                            while (stream.read(buffer).also { read = it } != -1) {
                                val tope = (esperado - hechos.get(i)).toInt()
                                val k = minOf(read, tope)
                                if (k <= 0) break
                                raf.write(buffer, 0, k)
                                hechos.addAndGet(i, k.toLong())
                                avance.addAndGet(k.toLong())
                                synchronized(this@Descargador) {
                                    totalRead += k
                                    onProgress(totalRead, size)
                                    if (System.currentTimeMillis() - ultimoGuardado > 1000) { ultimoGuardado = System.currentTimeMillis(); guardar() }
                                }
                            }
                        }
                    }
                    if (hechos.get(i) < esperado) throw ErrorTransitorio("Segmento incompleto (${hechos.get(i)} de $esperado)")
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    currentCoroutineContext().ensureActive()
                    // Caducidad/estancamiento: sube a bajarParte (renueva el enlace una vez para todos). Fallo transitorio: reintenta SOLO este segmento
                    if (!transitorio(e) || ++fallos > MAX_REINTENTOS) throw e
                    android.util.Log.w("Descargador", "segmento $i reintento $fallos/$MAX_REINTENTOS tras: $e")
                    delay(retraso(fallos - 1))
                }
            }
        }

        try {
            (0 until trabajadores).map {
                async(Dispatchers.IO) {
                    while (true) {
                        val i = siguiente.getAndIncrement()
                        if (i >= n) break
                        bajarSegmento(i)
                    }
                }
            }.awaitAll()
        } finally {
            synchronized(this@Descargador) { guardar() }
        }
    }

    // Archivo suelto de una URL directa (enlaces de la descripción): una sola petición en flujo, sin exigir Range
    private suspend fun descargarSimple(url: String, destFile: File, onProgress: (Long, Long) -> Unit, avance: AtomicLong) = withContext(Dispatchers.IO) {
        // Reanuda: si el destino ya trae bytes de un intento anterior se pide con Range desde ahi (206 = sigue; 200 = el servidor no sabe, recomienza)
        val ya = if (destFile.exists()) destFile.length() else 0L
        val peticion = Request.Builder().url(url).header("User-Agent", agente).apply { if (ya > 0) header("Range", "bytes=$ya-") }.build()
        llamar(peticion) { r ->
            if (r.code == 416 && ya > 0) { onProgress(ya, ya); return@llamar }   // ya estaba completo
            if (!r.isSuccessful) throw ErrorHttp(r.code)
            val body = r.body ?: throw IOException("Empty body")
            val reanuda = ya > 0 && r.code == 206
            val previo = if (reanuda) ya else 0L
            val resto = body.contentLength()
            val total = if (resto > 0) resto + previo else -1L
            if (resto > 0) verificarEspacio(resto)
            var leido = previo
            onProgress(previo, maxOf(total, 0L))   // arranca donde iba, no en 0
            if (reanuda) exigir(destFile) else asegurarCarpeta(destFile)
            body.byteStream().use { entrada ->
                java.io.FileOutputStream(destFile, reanuda).use { salida ->
                    val buf = ByteArray(16384)
                    var n: Int
                    while (entrada.read(buf).also { n = it } != -1) {
                        salida.write(buf, 0, n)
                        leido += n
                        avance.addAndGet(n.toLong())
                        onProgress(leido, maxOf(total, 0L))
                    }
                }
            }
        }
    }

    private fun verificarEspacio(requiredBytes: Long) {
        val stat = StatFs(Environment.getDataDirectory().path)
        val available = stat.availableBlocksLong * stat.blockSizeLong
        if (available < requiredBytes) throw IOException("ENOSPC: No space left")
    }

    private fun remuxarAudio(entrada: String, salida: String) {
        val ex = MediaExtractor().apply { setDataSource(entrada) }
        var pista = -1
        for (i in 0 until ex.trackCount) if (ex.getTrackFormat(i).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) { pista = i; break }
        if (pista < 0) { ex.release(); throw IOException("Sin pista de audio") }
        ex.selectTrack(pista)
        val muxer = MediaMuxer(salida, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        try {
            val idx = muxer.addTrack(ex.getTrackFormat(pista))
            muxer.start()
            val buf = ByteBuffer.allocate(1024 * 1024)
            val info = MediaCodec.BufferInfo()
            var muestras = 0
            while (true) {
                val n = ex.readSampleData(buf, 0)
                if (n < 0) break
                info.offset = 0; info.size = n; info.presentationTimeUs = ex.sampleTime; info.flags = ex.sampleFlags
                muxer.writeSampleData(idx, buf, info)
                muestras++
                ex.advance()
            }
            if (muestras == 0) throw IOException("Audio vacío")
            muxer.stop()
        } finally {
            ex.release()
            try { muxer.release() } catch (_: Exception) {}
        }
    }

    /**
     * El escritor MP4 del sistema ajusta la lista de edición del video para que su primer fotograma caiga en el instante 0 (descarta el
     * retardo de composición de los B-frames, ~80 ms o más) mientras el audio ya arranca en 0: el audio queda atrasado de forma constante
     * respecto a la imagen. Aquí se devuelve ese retardo: media_time de la pista de video pasa a 0 y su duración se compensa, de modo que
     * el primer fotograma se muestra donde lo tenía el flujo original, alineado con el audio. Si algo no cuadra, el archivo no se toca.
     */
    private fun restituirRetardoDeVideo(archivo: File) {
        try {
            java.io.RandomAccessFile(archivo, "rw").use { f ->
                fun hijos(ini: Long, fin: Long): List<Triple<String, Long, Long>> {
                    val r = ArrayList<Triple<String, Long, Long>>()
                    var p = ini
                    while (p + 8 <= fin) {
                        f.seek(p)
                        var tam = f.readInt().toLong() and 0xFFFFFFFFL
                        val tipoB = ByteArray(4); f.readFully(tipoB)
                        var cab = 8L
                        if (tam == 1L) { tam = f.readLong(); cab = 16L } else if (tam == 0L) tam = fin - p
                        if (tam < cab || p + tam > fin) break
                        r.add(Triple(String(tipoB, Charsets.ISO_8859_1), p + cab, p + tam))
                        p += tam
                    }
                    return r
                }
                fun u32(pos: Long): Long { f.seek(pos); return f.readInt().toLong() and 0xFFFFFFFFL }
                fun escala(c: Long): Long { f.seek(c); val v = f.readUnsignedByte(); return u32(c + if (v == 0) 12 else 20) }
                val moov = hijos(0, f.length()).firstOrNull { it.first == "moov" } ?: return
                val movHijos = hijos(moov.second, moov.third)
                val mvhd = movHijos.firstOrNull { it.first == "mvhd" } ?: return
                val escalaPelicula = escala(mvhd.second)
                if (escalaPelicula <= 0) return
                for (trak in movHijos.filter { it.first == "trak" }) {
                    val th = hijos(trak.second, trak.third)
                    val mdia = th.firstOrNull { it.first == "mdia" } ?: continue
                    val mh = hijos(mdia.second, mdia.third)
                    val hdlr = mh.firstOrNull { it.first == "hdlr" } ?: continue
                    f.seek(hdlr.second + 8); val tb = ByteArray(4); f.readFully(tb)
                    if (String(tb, Charsets.ISO_8859_1) != "vide") continue
                    val mdhd = mh.firstOrNull { it.first == "mdhd" } ?: continue
                    val escalaMedio = escala(mdhd.second)
                    val edts = th.firstOrNull { it.first == "edts" } ?: return
                    val elst = hijos(edts.second, edts.third).firstOrNull { it.first == "elst" } ?: return
                    f.seek(elst.second); val ver = f.readUnsignedByte()
                    if (u32(elst.second + 4) != 1L) return   // solo el caso simple: una única entrada
                    val e = elst.second + 8
                    if (ver == 0) {
                        val dur = u32(e); f.seek(e + 4); val mt = f.readInt().toLong()
                        if (mt <= 0 || escalaMedio <= 0) return
                        f.seek(e); f.writeInt((dur + mt * escalaPelicula / escalaMedio).toInt()); f.writeInt(0)
                    } else {
                        f.seek(e); val dur = f.readLong(); val mt = f.readLong()
                        if (mt <= 0 || escalaMedio <= 0) return
                        f.seek(e); f.writeLong(dur + mt * escalaPelicula / escalaMedio); f.writeLong(0L)
                    }
                    return
                }
            }
        } catch (_: Throwable) { /* el archivo queda como lo dejó el escritor */ }
    }

    private fun muxFiles(videoPath: String, audioPath: String, outputPath: String, webm: Boolean = false) {
        val muxer = MediaMuxer(outputPath, if (webm) MediaMuxer.OutputFormat.MUXER_OUTPUT_WEBM else MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)

        val videoExtractor = MediaExtractor().apply { setDataSource(videoPath) }
        var videoTrackIndex = -1
        for (i in 0 until videoExtractor.trackCount) {
            val format = videoExtractor.getTrackFormat(i)
            if (format.getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true) {
                videoExtractor.selectTrack(i)
                videoTrackIndex = muxer.addTrack(format)
                break
            }
        }

        val audioExtractor = MediaExtractor().apply { setDataSource(audioPath) }
        var audioTrackIndex = -1
        for (i in 0 until audioExtractor.trackCount) {
            val format = audioExtractor.getTrackFormat(i)
            if (format.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) {
                audioExtractor.selectTrack(i)
                audioTrackIndex = muxer.addTrack(format)
                break
            }
        }

        muxer.start()

        val buffer = ByteBuffer.allocate(1024 * 1024 * 2)
        val bufferInfo = MediaCodec.BufferInfo()

        // Las muestras entran intercaladas por tiempo (la pista que va más atrasada escribe primero), como en un archivo de origen:
        // escribir todo el video y luego todo el audio dejaba al escritor MP4 fijar el origen con el video y perder el desfase real
        // entre las dos pistas (el audio terminaba atrasado por el retardo de composición del primer fotograma).
        val v = if (videoTrackIndex != -1) videoExtractor else null
        val a = if (audioTrackIndex != -1) audioExtractor else null
        while (true) {
            val tv = v?.sampleTime ?: -1L
            val ta = a?.sampleTime ?: -1L
            if (tv < 0 && ta < 0) break
            val usaVideo = ta < 0 || (tv in 0..ta)
            val ex = if (usaVideo) v!! else a!!
            val pista = if (usaVideo) videoTrackIndex else audioTrackIndex
            val sampleSize = ex.readSampleData(buffer, 0)
            if (sampleSize < 0) break
            bufferInfo.offset = 0
            bufferInfo.size = sampleSize
            @SuppressLint("WrongConstant")
            val flags = ex.sampleFlags
            bufferInfo.flags = flags
            bufferInfo.presentationTimeUs = ex.sampleTime
            muxer.writeSampleData(pista, buffer, bufferInfo)
            ex.advance()
        }

        videoExtractor.release()
        audioExtractor.release()
        muxer.stop()
        muxer.release()
    }

    // Si ya existe «Título.ext» en la carpeta de la app, se añade la calidad entre corchetes: «Título [1080p].ext»
    private fun nombreLibre(titulo: String, extension: String, calidad: String): String {
        fun existe(n: String): Boolean = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                context.contentResolver.query(MediaStore.Downloads.EXTERNAL_CONTENT_URI, arrayOf(MediaStore.MediaColumns._ID),
                    "${MediaStore.MediaColumns.DISPLAY_NAME}=? AND ${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?",
                    arrayOf("$n.$extension", "%${Edicion.CARPETA_DESCARGAS}%"), null)?.use { it.count > 0 } ?: false
            } else File(File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), Edicion.CARPETA_DESCARGAS), "$n.$extension").exists()
        } catch (_: Exception) { false }
        if (!existe(titulo)) return titulo
        val conCalidad = "$titulo [$calidad]"
        if (!existe(conCalidad)) return conCalidad
        var i = 2
        while (existe("$conCalidad ($i)")) i++
        return "$conCalidad ($i)"
    }

    private suspend fun moveToMediaStore(file: File, titulo: String, extension: String, isVideo: Boolean): String = withContext(Dispatchers.IO) {
        exigir(file)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val mimeType = when(extension) {
                "flac" -> "audio/flac"
                "webm" -> "video/webm"
                "mkv" -> "video/x-matroska"
                "mp4" -> "video/mp4"
                "m4a" -> "audio/mp4"
                "opus", "ogg" -> "audio/ogg"
                "mp3" -> "audio/mpeg"
                else -> android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension) ?: "application/octet-stream"
            }
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, "$titulo.$extension")
                put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
                put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/" + Edicion.CARPETA_DESCARGAS)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }

            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: throw IOException("Failed to create MediaStore entry")

            try {
                resolver.openOutputStream(uri).use { outStream ->
                    file.inputStream().use { inStream ->
                        inStream.copyTo(outStream ?: throw IOException("Sin salida en MediaStore"))
                    }
                }
            } catch (e: Throwable) {
                try { resolver.delete(uri, null, null) } catch (_: Throwable) {}   // sin entrada a medias en Descargas
                throw e
            }

            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            file.delete()
            uri.toString()
        } else {
            val downloadsDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            val appFolder = File(downloadsDir, Edicion.CARPETA_DESCARGAS)
            if (!appFolder.exists()) appFolder.mkdirs()
            val destFile = File(appFolder, "$titulo.$extension")
            file.copyTo(destFile, overwrite = true)
            file.delete()
            destFile.absolutePath
        }
    }

    private fun guardarEstado() {
        val array = JSONArray()
        _descargas.value.forEach { d ->
            val obj = JSONObject().apply {
                put("id", d.id)
                put("titulo", d.titulo)
                put("urlAudio", d.urlAudio)
                d.urlVideo?.let { put("urlVideo", it) }
                put("progreso", d.progreso)
                put("estado", d.estado)
                d.errorMsg?.let { put("errorMsg", it) }
                d.uriFinal?.let { put("uriFinal", it) }
                put("tipo", d.tipo)
                d.extension?.let { put("extension", it) }
                put("perfil", d.perfil)
                d.caratulaUrl?.let { put("caratula", it) }
                d.calidad?.let { put("calidad", it) }
                d.urlPagina?.let { put("urlPagina", it) }
                d.idAudio?.let { put("idAudio", it.aJson()) }
                d.idVideo?.let { put("idVideo", it.aJson()) }
                d.verificacion?.let { put("verificacion", it); put("corteHz", d.corteHz) }
                d.reemplazaId?.let { put("reemplazaId", it) }
                if (d.duracionSeg > 0) put("duracionSeg", d.duracionSeg)
                if (d.inteligente) put("inteligente", true)
                if (d.fijada) put("fijada", true)
                if (d.creadaMs > 0) put("creadaMs", d.creadaMs)
            }
            array.put(obj)
        }
        prefs.edit().putString("lista", array.toString()).apply()
    }

    private fun cargarEstado() {
        val jsonStr = prefs.getString("lista", null) ?: return
        try {
            val array = JSONArray(jsonStr)
            val lista = mutableListOf<DescargaLocal>()
            for (i in 0 until array.length()) {
                val obj = array.getJSONObject(i)
                lista.add(
                    DescargaLocal(
                        id = obj.getString("id"),
                        titulo = obj.getString("titulo"),
                        urlAudio = obj.getString("urlAudio"),
                        urlVideo = if (obj.has("urlVideo")) obj.getString("urlVideo") else null,
                        progreso = obj.getInt("progreso"),
                        estado = obj.getString("estado"),
                        errorMsg = if (obj.has("errorMsg")) obj.getString("errorMsg") else null,
                        uriFinal = if (obj.has("uriFinal")) obj.getString("uriFinal") else null,
                        tipo = if (obj.has("tipo")) obj.getString("tipo") else "MP4",
                        extension = if (obj.has("extension")) obj.getString("extension") else null,
                        perfil = obj.optString("perfil", "principal"),
                        caratulaUrl = if (obj.has("caratula")) obj.getString("caratula") else null,
                        calidad = if (obj.has("calidad")) obj.getString("calidad") else null,
                        // Parte 35: el estado viejo no trae estos campos; sin urlPagina la descarga se comporta como antes
                        urlPagina = if (obj.has("urlPagina")) obj.getString("urlPagina") else null,
                        idAudio = IdFlujo.deJson(obj.optJSONObject("idAudio")),
                        idVideo = IdFlujo.deJson(obj.optJSONObject("idVideo")),
                        verificacion = if (obj.has("verificacion")) obj.getString("verificacion") else null,
                        corteHz = obj.optInt("corteHz", 0),
                        reemplazaId = if (obj.has("reemplazaId")) obj.getString("reemplazaId") else null,
                        duracionSeg = obj.optLong("duracionSeg", 0L),
                        inteligente = obj.optBoolean("inteligente", false),
                        fijada = obj.optBoolean("fijada", false),
                        creadaMs = obj.optLong("creadaMs", 0L)
                    )
                )
            }
            // Lo que estaba descargando o en cola cuando el proceso murio vuelve a la cola y sigue solo desde su punto de control.
            // El PAUSADO puesto por el usuario se respeta; completadas y en error no cambian.
            _descargas.value = lista.map {
                if (it.estado == "DESCARGANDO") it.copy(estado = "EN_COLA", errorMsg = null) else it
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    companion object {
        /** Tamaño legible: «120,5 MB», «842 KB». */
        fun tamano(b: Long): String = when {
            b >= 1024L * 1024 * 1024 -> "%.2f GB".format(java.util.Locale("es"), b / 1073741824.0)
            b >= 1024L * 1024 -> "%.1f MB".format(java.util.Locale("es"), b / 1048576.0)
            else -> "${maxOf(b, 0L) / 1024} KB"
        }

        /** Texto de progreso real, el MISMO en la notificación y en la pantalla de Descargas: porcentaje · hecho de total · falta · velocidad. */
        fun textoProgreso(pct: Int, hechos: Long, total: Long, velocidad: Long, reiniciada: Boolean = false): String {
            val partes = mutableListOf("$pct%")
            if (total > 0) {
                partes.add("${tamano(hechos)} de ${tamano(total)}")
                partes.add("faltan ${tamano(maxOf(total - hechos, 0L))}")
            }
            if (velocidad > 0) partes.add("${tamano(velocidad)}/s")
            if (reiniciada) partes.add("parte reiniciada")
            return partes.joinToString(" · ")
        }

        @SuppressLint("StaticFieldLeak")
        @Volatile private var instance: Descargador? = null
        
        lateinit var appContext: Context

        fun idDe(a: AudioStream) = IdFlujo(a.format?.name ?: "", a.deliveryMethod.name, bitrate = maxOf(a.averageBitrate, a.bitrate), pista = a.audioTrackId)
        fun idDe(v: VideoStream) = IdFlujo(v.format?.name ?: "", v.deliveryMethod.name, alto = v.height, fps = v.fps, codec = v.codec, bitrate = v.bitrate, soloVideo = v.isVideoOnly)

        fun init(context: Context) {
            appContext = context.applicationContext
            getInstance(appContext)
        }
        
        val compuertaAbierta: Boolean
            get() {
                if (!::appContext.isInitialized) return false
                if (Tv.esTv(appContext)) return false   // en TV no hay descargas, ni manuales ni automáticas
                val am = appContext.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
                return Build.SUPPORTED_64_BIT_ABIS.isNotEmpty() && !am.isLowRamDevice
            }
            
        fun getInstance(context: Context): Descargador {
            return instance ?: synchronized(this) {
                instance ?: Descargador(context.applicationContext).also { instance = it }
            }
        }
    }
}
