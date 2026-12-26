package app.seaofproblems

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.MediaStore
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * «Tu música local» (Bloque L): la música que la persona ya tiene en el aparato, escaneando SOLO las carpetas que ella agrega
 * con el selector del sistema. Nunca se borra, mueve ni renombra un archivo: quitar una carpeta solo la saca de la lista.
 *
 * - Índice propio (ruta, tamaño, fecha) en `musica_local.json`: un reescaneo solo vuelve a leer lo que cambió.
 * - Los metadatos salen primero del índice del sistema (rápido, con el permiso de audio) y si no, del propio archivo.
 * - Fuera: audios cortos (notas de voz y similares), carpetas de notas de voz/mensajería/tonos, carpetas con `.nomedia`
 *   y lo que ya es una descarga de SOP (una sola casa por canción: Descargas).
 */
object MusicaLocal {
    /** Umbral de «audio corto»: por debajo no es una canción (notas de voz, tonos, avisos). */
    const val MIN_DUR_MS = 30_000L
    private const val PREFS = "musica_local"
    private const val INDICE = "musica_local.json"
    private val EXTENSIONES = setOf("mp3", "flac", "m4a", "ogg", "opus", "oga", "wav", "aac")
    /** Carpetas que nunca son música: notas de voz, grabaciones, llamadas, tonos del sistema. */
    private val CARPETAS_FUERA = setOf(
        "whatsapp voice notes", "voice notes", "voicenotes", "telegram voice", "recordings", "call recordings", "callrecordings",
        "call", "callrecord", "sound recorder", "soundrecorder", "voice recorder", "voicerecorder", "notas de voz", "grabaciones",
        "notifications", "ringtones", "alarms", "android"
    )

    data class Carpeta(val uri: String, val nombre: String)
    data class Pista(
        val uri: String, val carpeta: String, val nombre: String, val ruta: String, val tam: Long, val fecha: Long,
        val durMs: Long, val titulo: String, val artista: String, val album: String, val pistaN: Int = 0, val anio: Int = 0,
        /** null = visible; «corta» o «descarga» = queda en el índice (para no releerla) pero no se muestra */
        val fuera: String? = null,
        val artistaAlbum: String = "", val disco: Int = 0,
        /** Nombre del archivo de carátula en caché («» = sin carátula propia) */
        val caratula: String = "",
        /** Ya se leyeron las etiquetas del propio archivo (L2) */
        val etq: Boolean = false,
        /** El archivo trae la letra incrustada */
        val letra: Boolean = false
    )
    class Resumen(val total: Int, val altas: Int, val bajas: Int)

    @Volatile private var cache: List<Pista>? = null
    private val candado = Any()
    @Volatile var escaneando = false
        private set
    @Volatile var ultimoEscaneo = 0L
        private set

    // ---------- Permiso ----------

    fun permiso(): String = if (Build.VERSION.SDK_INT >= 33) android.Manifest.permission.READ_MEDIA_AUDIO else android.Manifest.permission.READ_EXTERNAL_STORAGE
    fun tienePermiso(ctx: Context) = androidx.core.content.ContextCompat.checkSelfPermission(ctx, permiso()) == android.content.pm.PackageManager.PERMISSION_GRANTED

    // ---------- Carpetas ----------

    fun carpetas(ctx: Context): List<Carpeta> {
        val s = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("carpetas", null) ?: return emptyList()
        return try {
            val a = JSONArray(s)
            (0 until a.length()).map { a.getJSONObject(it).let { o -> Carpeta(o.getString("u"), o.optString("n")) } }
        } catch (_: Exception) { emptyList() }
    }

    private fun guardarCarpetas(ctx: Context, l: List<Carpeta>) {
        val a = JSONArray(); l.forEach { a.put(JSONObject().put("u", it.uri).put("n", it.nombre)) }
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("carpetas", a.toString()).apply()
    }

    /** ¿La app conserva el acceso a esa carpeta? (la persona puede revocarlo desde los ajustes del sistema) */
    fun conAcceso(ctx: Context, c: Carpeta): Boolean =
        ctx.contentResolver.persistedUriPermissions.any { it.uri.toString() == c.uri && it.isReadPermission }

    private fun idArbol(uri: String): String = try { DocumentsContract.getTreeDocumentId(Uri.parse(uri)) } catch (_: Exception) { uri }
    /** «primary:Music/Telegram» contiene a «primary:Music/Telegram/Rock» */
    internal fun contiene(padre: String, hijo: String): Boolean = hijo == padre || hijo.startsWith(if (padre.endsWith(":")) padre else "$padre/")

    /** Nombre legible de la carpeta elegida («Música», «Telegram»…), sin la unidad. */
    fun nombreDe(uri: String): String {
        val id = idArbol(uri)
        val ruta = id.substringAfter(':', id).trimEnd('/')
        return ruta.substringAfterLast('/').ifBlank { if (id.startsWith("primary")) "Almacenamiento interno" else "Tarjeta" }
    }

    /** Dónde está la carpeta («SHAREit › files › Music»; «Tarjeta › …» si no es la memoria interna). null si está en la raíz (su nombre ya lo dice). */
    fun rutaDe(uri: String): String? {
        val id = idArbol(uri)
        val ruta = id.substringAfter(':', "").trim('/')
        val partes = ruta.split('/').filter { it.isNotEmpty() }
        val unidad = if (id.startsWith("primary")) "" else "Tarjeta › "
        return if (partes.size <= 1 && unidad.isEmpty()) null else unidad + partes.joinToString(" › ")
    }

    /** Resultado de agregar: null = agregada; si no, el motivo en palabras para la persona. */
    fun agregarCarpeta(ctx: Context, uri: Uri): String? {
        val cr = ctx.contentResolver
        try { cr.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) }
        catch (_: Exception) { try { cr.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Exception) { return "No se pudo conservar el acceso a esa carpeta." } }
        val nueva = Carpeta(uri.toString(), nombreDe(uri.toString()))
        val id = idArbol(nueva.uri)
        val actuales = carpetas(ctx)
        actuales.firstOrNull { contiene(idArbol(it.uri), id) }?.let { padre ->
            // Ya está dentro de otra: no se guarda, y el acceso que el sistema acaba de dar se devuelve (salvo que sea la misma carpeta)
            if (padre.uri != nueva.uri) try { cr.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) } catch (_: Exception) {}
            return if (padre.uri == nueva.uri) "Esa carpeta ya está agregada." else "Esa carpeta ya está incluida en «${padre.nombre}»."
        }
        // Una carpeta que contiene a otras ya agregadas las sustituye (sin repetir canciones)
        val quedan = actuales.filterNot { contiene(id, idArbol(it.uri)) }
        guardarCarpetas(ctx, quedan + nueva)
        if (quedan.size != actuales.size) synchronized(candado) {
            val fuera = actuales.filter { it !in quedan }.map { it.uri }.toSet()
            escribirIndice(ctx, pistasTodas(ctx).filter { it.carpeta !in fuera })
        }
        return null
    }

    /** Quitar = dejar de mirarla. El aparato no se toca. */
    fun quitarCarpeta(ctx: Context, c: Carpeta) {
        guardarCarpetas(ctx, carpetas(ctx).filter { it.uri != c.uri })
        try { ctx.contentResolver.releasePersistableUriPermission(Uri.parse(c.uri), Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) } catch (_: Exception) {
            try { ctx.contentResolver.releasePersistableUriPermission(Uri.parse(c.uri), Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Exception) {}
        }
        synchronized(candado) { escribirIndice(ctx, pistasTodas(ctx).filter { it.carpeta != c.uri }) }
    }

    // ---------- Índice ----------

    /** Solo las canciones visibles (sin cortas ni descargas). */
    fun pistas(ctx: Context): List<Pista> = pistasTodas(ctx).filter { it.fuera == null }
    fun cuantasEn(ctx: Context, c: Carpeta): Int = pistas(ctx).count { it.carpeta == c.uri }
    fun esLocal(url: String?): Boolean = url != null && url.startsWith("content://com.android.externalstorage.documents/")

    private fun pistasTodas(ctx: Context): List<Pista> {
        cache?.let { return it }
        synchronized(candado) {
            cache?.let { return it }
            val l = leerIndice(ctx)
            cache = l
            return l
        }
    }

    private fun leerIndice(ctx: Context): List<Pista> {
        val f = File(ctx.filesDir, INDICE)
        if (!f.exists()) return emptyList()
        return try {
            val a = JSONArray(f.readText())
            (0 until a.length()).map { i ->
                val o = a.getJSONObject(i)
                Pista(o.getString("u"), o.getString("c"), o.optString("n"), o.optString("r"), o.optLong("t"), o.optLong("f"),
                    o.optLong("d"), o.optString("ti"), o.optString("ar"), o.optString("al"), o.optInt("pn"), o.optInt("an"),
                    if (o.has("x")) o.getString("x") else null, o.optString("aa"), o.optInt("dn"), o.optString("ca"), o.optBoolean("e"), o.optBoolean("le"))
            }
        } catch (_: Exception) { emptyList() }
    }

    private fun escribirIndice(ctx: Context, l: List<Pista>) {
        val a = JSONArray()
        for (p in l) a.put(JSONObject().put("u", p.uri).put("c", p.carpeta).put("n", p.nombre).put("r", p.ruta).put("t", p.tam).put("f", p.fecha)
            .put("d", p.durMs).put("ti", p.titulo).put("ar", p.artista).put("al", p.album).put("pn", p.pistaN).put("an", p.anio)
            .apply {
                if (p.fuera != null) put("x", p.fuera)
                if (p.artistaAlbum.isNotEmpty()) put("aa", p.artistaAlbum)
                if (p.disco > 0) put("dn", p.disco)
                if (p.caratula.isNotEmpty()) put("ca", p.caratula)
                if (p.etq) put("e", true)
                if (p.letra) put("le", true)
            })
        val f = File(ctx.filesDir, INDICE); val tmp = File(ctx.filesDir, "$INDICE.tmp")
        tmp.writeText(a.toString()); if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
        cache = l
    }

    // ---------- Escaneo ----------

    private class Archivo(val carpeta: String, val docUri: String, val docId: String, val nombre: String, val ruta: String, val tam: Long, val fecha: Long)
    private class Meta(val durMs: Long, val titulo: String?, val artista: String?, val album: String?, val pistaN: Int, val anio: Int)

    /** Recorre las carpetas agregadas. Solo lee metadatos de lo nuevo o cambiado. Seguro de llamar desde un hilo de fondo. */
    fun escanear(ctx: Context): Resumen = synchronized(candado) {
        escaneando = true
        try {
            soltarAccesosSobrantes(ctx)
            val previas = pistasTodas(ctx).associateBy { it.uri }
            val archivos = ArrayList<Archivo>()
            for (c in carpetas(ctx)) if (conAcceso(ctx, c)) recorrer(ctx, c.uri, archivos)
            val descargas = clavesDescargas(ctx)
            val sistema = lazy { indiceSistema(ctx) }
            val nuevas = ArrayList<Pista>(archivos.size)
            var altas = 0
            for (a in archivos) {
                val esDescarga = esRutaDeDescargas(a.docId) || "${a.nombre.lowercase()}|${a.tam}" in descargas
                val prev = previas[a.docUri]
                val base = if (prev != null && prev.tam == a.tam && prev.fecha == a.fecha && prev.carpeta == a.carpeta) prev else {
                    val m = sistema.value[claveSistema(a.docId)] ?: leerMeta(ctx, a.docUri)
                    if (prev == null) altas++
                    armar(a, m)
                }
                val fuera = when { esDescarga -> "descarga"; base.durMs in 1 until MIN_DUR_MS -> "corta"; else -> null }
                nuevas.add(if (base.fuera == fuera) base else base.copy(fuera = fuera))
            }
            val vigentes = nuevas.map { it.uri }.toHashSet()
            val bajas = previas.values.count { it.fuera == null && it.uri !in vigentes }
            escribirIndice(ctx, nuevas)
            ultimoEscaneo = System.currentTimeMillis()
            Resumen(nuevas.count { it.fuera == null }, altas, bajas)
        } finally { escaneando = false }
    }

    /** Accesos de carpeta que la app conserva sin que estén en la lista (p. ej. una subcarpeta rechazada): se devuelven al sistema. */
    private fun soltarAccesosSobrantes(ctx: Context) {
        val nuestras = carpetas(ctx).map { it.uri }.toSet()
        for (p in ctx.contentResolver.persistedUriPermissions) {
            val u = p.uri.toString()
            if (u.startsWith("content://com.android.externalstorage.documents/tree/") && u !in nuestras) try {
                ctx.contentResolver.releasePersistableUriPermission(p.uri, (if (p.isReadPermission) Intent.FLAG_GRANT_READ_URI_PERMISSION else 0) or (if (p.isWritePermission) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else 0))
            } catch (_: Exception) {}
        }
    }

    private fun recorrer(ctx: Context, arbol: String, salida: MutableList<Archivo>) {
        val treeUri = Uri.parse(arbol)
        val raizId = try { DocumentsContract.getTreeDocumentId(treeUri) } catch (_: Exception) { return }
        val proy = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE, DocumentsContract.Document.COLUMN_SIZE, DocumentsContract.Document.COLUMN_LAST_MODIFIED)
        val pendientes = ArrayDeque<Pair<String, String>>()   // (docId, ruta legible)
        pendientes.add(raizId to "")
        var visitadas = 0
        while (pendientes.isNotEmpty() && visitadas < 5000) {
            val (dirId, ruta) = pendientes.removeFirst(); visitadas++
            val hijos = ArrayList<Archivo>(); val subdirs = ArrayList<Pair<String, String>>()
            var nomedia = false
            try {
                ctx.contentResolver.query(DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, dirId), proy, null, null, null)?.use { cur ->
                    while (cur.moveToNext()) {
                        val id = cur.getString(0) ?: continue
                        val nombre = cur.getString(1) ?: continue
                        val mime = cur.getString(2) ?: ""
                        if (nombre == ".nomedia") { nomedia = true; continue }
                        if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                            if (!nombre.startsWith(".") && nombre.lowercase() !in CARPETAS_FUERA) subdirs.add(id to (if (ruta.isEmpty()) nombre else "$ruta/$nombre"))
                            continue
                        }
                        if (nombre.substringAfterLast('.', "").lowercase() !in EXTENSIONES) continue
                        hijos.add(Archivo(arbol, DocumentsContract.buildDocumentUriUsingTree(treeUri, id).toString(), id, nombre, ruta,
                            if (cur.isNull(3)) 0L else cur.getLong(3), if (cur.isNull(4)) 0L else cur.getLong(4)))
                    }
                }
            } catch (_: Exception) { continue }
            if (nomedia && dirId != raizId) continue   // una carpeta marcada .nomedia no es música (salvo que la persona la eligiera a propósito)
            salida.addAll(hijos)
            pendientes.addAll(subdirs)
        }
    }

    /** Las descargas de SOP viven en Download/<CARPETA_DESCARGAS>: ahí nada entra como local. */
    private fun esRutaDeDescargas(docId: String): Boolean = docId.substringAfter(':').startsWith("Download/${Edicion.CARPETA_DESCARGAS}", ignoreCase = true)

    /** «nombre|tamaño» de cada descarga de SOP terminada, para no duplicarlas si viven en otra carpeta. */
    private fun clavesDescargas(ctx: Context): Set<String> {
        val s = HashSet<String>()
        val l = try { Descargador.getInstance(ctx).descargas.value.filter { it.estado == "COMPLETADO" && it.uriFinal != null } } catch (_: Exception) { emptyList() }
        for (d in l) try {
            ctx.contentResolver.query(Uri.parse(d.uriFinal), arrayOf(MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst() && !c.isNull(0)) s.add("${c.getString(0).lowercase()}|${if (c.isNull(1)) 0L else c.getLong(1)}")
            }
        } catch (_: Exception) {}
        return s
    }

    /** «primary:Music/Telegram/x.flac» → «external_primary|music/telegram/x.flac» (la misma clave que arma el índice del sistema) */
    private fun claveSistema(docId: String): String {
        val vol = docId.substringBefore(':')
        val ruta = docId.substringAfter(':')
        return "${if (vol == "primary") "external_primary" else vol.lowercase()}|${ruta.lowercase()}"
    }

    /** Lo que el sistema ya sabe de cada audio (duración y etiquetas), en una sola consulta. Requiere el permiso de audio. */
    private fun indiceSistema(ctx: Context): Map<String, Meta> {
        if (Build.VERSION.SDK_INT < 29 || !tienePermiso(ctx)) return emptyMap()
        val m = HashMap<String, Meta>()
        val proy = arrayOf(MediaStore.MediaColumns.VOLUME_NAME, MediaStore.MediaColumns.RELATIVE_PATH, MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.Audio.AudioColumns.DURATION, MediaStore.Audio.AudioColumns.TITLE, MediaStore.Audio.AudioColumns.ARTIST,
            MediaStore.Audio.AudioColumns.ALBUM, MediaStore.Audio.AudioColumns.TRACK, MediaStore.Audio.AudioColumns.YEAR)
        try {
            ctx.contentResolver.query(MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL), proy, null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    val vol = c.getString(0) ?: continue; val rel = c.getString(1) ?: continue; val nom = c.getString(2) ?: continue
                    fun txt(i: Int) = if (c.isNull(i)) null else c.getString(i)?.takeIf { it.isNotBlank() && it != "<unknown>" }
                    m["${vol.lowercase()}|${(rel + nom).lowercase()}"] = Meta(if (c.isNull(3)) 0L else c.getLong(3), txt(4), txt(5), txt(6),
                        if (c.isNull(7)) 0 else c.getInt(7) % 1000, if (c.isNull(8)) 0 else c.getInt(8))
                }
            }
        } catch (_: Exception) {}
        return m
    }

    /** Respaldo sin permiso o fuera del índice del sistema: el propio archivo. */
    private fun leerMeta(ctx: Context, docUri: String): Meta {
        val r = android.media.MediaMetadataRetriever()
        return try {
            r.setDataSource(ctx, Uri.parse(docUri))
            fun k(x: Int) = r.extractMetadata(x)?.takeIf { it.isNotBlank() }
            Meta(k(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L,
                k(android.media.MediaMetadataRetriever.METADATA_KEY_TITLE),
                k(android.media.MediaMetadataRetriever.METADATA_KEY_ARTIST) ?: k(android.media.MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST),
                k(android.media.MediaMetadataRetriever.METADATA_KEY_ALBUM),
                k(android.media.MediaMetadataRetriever.METADATA_KEY_CD_TRACK_NUMBER)?.substringBefore('/')?.trim()?.toIntOrNull() ?: 0,
                k(android.media.MediaMetadataRetriever.METADATA_KEY_YEAR)?.take(4)?.toIntOrNull() ?: 0)
        } catch (_: Exception) { Meta(0L, null, null, null, 0, 0) } finally { try { r.release() } catch (_: Exception) {} }
    }

    /** Texto de etiqueta sin marcas invisibles (BOM, nulos) ni espacios de más; vacío = null. */
    internal fun limpio(t: String?): String? = t?.replace("\uFEFF", "")?.replace('\u0000', ' ')?.replace(Regex("\\s+"), " ")?.trim()?.takeIf { it.isNotEmpty() }

    /** Sin etiquetas: el nombre del archivo limpio (sin extensión ni número de pista); «Artista - Título» se entiende como tal. */
    internal fun desdeNombre(nombre: String): Pair<String, String?> {
        val limpio = (Letras.variantes(nombre.replace('_', ' '), "").first.firstOrNull() ?: nombre).replace(Regex("\\s+"), " ").trim()
        val partes = limpio.split(" - ", limit = 2)
        return if (partes.size == 2 && partes[0].isNotBlank() && partes[1].isNotBlank()) partes[1].trim() to partes[0].trim() else limpio to null
    }

    private fun armar(a: Archivo, m: Meta): Pista {
        val (tituloArchivo, artistaArchivo) = desdeNombre(a.nombre)
        val base = a.nombre.substringBeforeLast('.')
        // El índice del sistema pone el nombre del archivo como título y el de la carpeta como álbum cuando no hay etiquetas: eso no cuenta
        val titulo = m.titulo?.takeIf { it != base && it != base.replace('_', ' ') } ?: tituloArchivo
        val artista = m.artista ?: artistaArchivo ?: "Desconocido"
        val carpetaPadre = a.docId.substringAfter(':').substringBeforeLast('/', "").substringAfterLast('/')
        val album = m.album?.takeIf { !it.equals(carpetaPadre, ignoreCase = true) } ?: ""
        return Pista(a.docUri, a.carpeta, a.nombre, a.ruta, a.tam, a.fecha, m.durMs, titulo, artista, album, m.pistaN, m.anio)
    }

    // ---------- L2: etiquetas del propio archivo y carátulas ----------

    private const val LADO_CARATULA = 512
    private val ocupado = java.util.concurrent.atomic.AtomicBoolean(false)
    private val prioridad: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    @Volatile var enriqueciendo = false
        private set

    fun dirCaratulas(ctx: Context): File = File(ctx.filesDir, "caratulas_local").apply { mkdirs() }
    /** Versión de la lectura de etiquetas: si cambia la forma de leer o guardar, todo se relee una vez. */
    private const val VERSION_ETQ = 2

    private fun migrarSiToca(ctx: Context) {
        val pr = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (pr.getInt("version_etq", 0) >= VERSION_ETQ) return
        synchronized(candado) { escribirIndice(ctx, pistasTodas(ctx).map { if (it.etq) it.copy(etq = false) else it }) }
        pr.edit().putInt("version_etq", VERSION_ETQ).apply()
    }

    fun pendientesEtiquetas(ctx: Context): Int { migrarSiToca(ctx); return pistas(ctx).count { !it.etq } }
    /** Estas canciones se leen antes que el resto (la persona las está mirando). */
    fun priorizar(uris: Collection<String>) { prioridad.addAll(uris) }

    /**
     * Lee las etiquetas del propio archivo (texto, carátula, letra incrustada, ReplayGain) de las canciones que aún no las tienen:
     * primero la lectura de la casa (MP3 ID3v2.3, FLAC) y lo que no lea (M4A, OGG, ID3v2.4…) el extractor del sistema.
     * La carátula se guarda reducida en caché, una por imagen distinta. Bloqueante (hilo de fondo). Devuelve cuántas leyó (-1 si ya había otra lectura en curso).
     */
    fun enriquecer(ctx: Context, alAvance: (hechas: Int, total: Int) -> Unit = { _, _ -> }): Int {
        if (!ocupado.compareAndSet(false, true)) return -1
        migrarSiToca(ctx)
        var leidasTotal = 0
        enriqueciendo = true
        try {
            val dir = dirCaratulas(ctx)
            val existentes = HashSet<String>(dir.list()?.toList() ?: emptyList())
            val pendientes = LinkedHashMap<String, Pista>()
            pistas(ctx).filter { !it.etq }.forEach { pendientes[it.uri] = it }
            val total = pendientes.size
            var hechas = 0
            while (pendientes.isNotEmpty()) {
                val tanda = pendientes.values.sortedBy { if (it.uri in prioridad) 0 else 1 }.take(30)
                val leidas = tanda.map { leerUna(ctx, it, dir, existentes) }
                tanda.forEach { pendientes.remove(it.uri); prioridad.remove(it.uri) }
                synchronized(candado) {
                    val mapa = leidas.associateBy { it.uri }
                    // Solo se aplica si el archivo no cambió entretanto (un escaneo pudo correr en medio)
                    escribirIndice(ctx, pistasTodas(ctx).map { p -> mapa[p.uri]?.takeIf { it.tam == p.tam && it.fecha == p.fecha && it.carpeta == p.carpeta } ?: p })
                }
                hechas += tanda.size
                leidasTotal = hechas
                alAvance(hechas, total)
            }
            // Carátulas que ya nadie usa (carpeta quitada, archivo borrado o cambiado): fuera de la caché
            synchronized(candado) {
                val usadas = pistasTodas(ctx).map { it.caratula }.toHashSet()
                dir.listFiles()?.forEach { if (it.name !in usadas && !it.name.endsWith(".tmp")) it.delete() }
            }
        } finally { enriqueciendo = false; ocupado.set(false) }
        return leidasTotal
    }

    private fun leerUna(ctx: Context, p: Pista, dir: File, existentes: MutableSet<String>): Pista {
        // Cada canción lleva su propia imagen (hay archivos con etiquetas de álbum que no son de verdad); la misma imagen se guarda una vez
        val quiere = { _: String?, _: String? -> true }
        val f = Etiquetas.leerFicha(ctx, p.uri, quiere) ?: fichaSistema(ctx, p.uri, quiere)
            ?: return p.copy(etq = true)   // no se pudo abrir: se marca para no insistir; el próximo escaneo lo quita si ya no está
        val (tituloArchivo, artistaArchivo) = desdeNombre(p.nombre)
        val album = limpio(f.album) ?: ""
        val aa = limpio(f.artistaAlbum) ?: ""
        // La carátula se nombra por su contenido: la misma imagen (un álbum entero) se guarda una sola vez
        val caratula = f.portada?.let { img ->
            val n = "i" + md5(img).take(20) + ".jpg"
            if (n in existentes || guardarCaratula(img, File(dir, n))) { existentes.add(n); n } else ""
        } ?: ""
        val dur = if (p.durMs > 0) p.durMs else f.durMs
        return p.copy(
            titulo = limpio(f.titulo) ?: tituloArchivo, artista = limpio(f.artista) ?: artistaArchivo ?: "Desconocido", album = album, artistaAlbum = aa,
            pistaN = f.pista, disco = f.disco, anio = f.anio, durMs = dur, caratula = caratula, etq = true, letra = f.tieneLetra,
            fuera = if (p.fuera == null && dur in 1 until MIN_DUR_MS) "corta" else p.fuera
        )
    }

    /** Respaldo: el extractor del sistema (M4A, OGG, ID3v2.4, WAV…). */
    private fun fichaSistema(ctx: Context, uri: String, quiere: (String?, String?) -> Boolean): Etiquetas.Ficha? {
        val r = android.media.MediaMetadataRetriever()
        return try {
            r.setDataSource(ctx, Uri.parse(uri))
            fun k(x: Int) = r.extractMetadata(x)?.trim()?.takeIf { it.isNotEmpty() && it != "<unknown>" }
            val album = k(android.media.MediaMetadataRetriever.METADATA_KEY_ALBUM)
            val aa = k(android.media.MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST)
            Etiquetas.Ficha(k(android.media.MediaMetadataRetriever.METADATA_KEY_TITLE), k(android.media.MediaMetadataRetriever.METADATA_KEY_ARTIST), album, aa,
                Etiquetas.entero(k(android.media.MediaMetadataRetriever.METADATA_KEY_CD_TRACK_NUMBER)), Etiquetas.entero(k(android.media.MediaMetadataRetriever.METADATA_KEY_DISC_NUMBER)),
                Etiquetas.anioDe(k(android.media.MediaMetadataRetriever.METADATA_KEY_YEAR) ?: k(android.media.MediaMetadataRetriever.METADATA_KEY_DATE)),
                k(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L, false, null,
                if (quiere(album, aa)) r.embeddedPicture else null)
        } catch (_: Exception) { null } finally { try { r.release() } catch (_: Exception) {} }
    }

    /** Clave de álbum: nombre + artista del álbum (o, si no lo declara, su carpeta). null = sin álbum. */
    internal fun claveAlbum(album: String, artistaAlbum: String, carpeta: String, ruta: String): String? {
        val a = album.trim().lowercase()
        if (a.isEmpty()) return null
        return "$a|" + artistaAlbum.trim().lowercase().ifEmpty { "dir:$carpeta|$ruta" }
    }
    fun claveAlbum(p: Pista): String? = claveAlbum(p.album, p.artistaAlbum, p.carpeta, p.ruta)

    private fun md5(b: ByteArray): String = java.security.MessageDigest.getInstance("MD5").digest(b).joinToString("") { "%02x".format(it) }

    private fun guardarCaratula(bytes: ByteArray, f: File): Boolean = try {
        val o = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
        var bien = false
        if (o.outWidth > 0 && o.outHeight > 0) {
            var m = 1
            while (maxOf(o.outWidth, o.outHeight) / (m * 2) >= LADO_CARATULA) m *= 2
            val b = android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, android.graphics.BitmapFactory.Options().apply { inSampleSize = m })
            if (b != null) {
                val lado = maxOf(b.width, b.height)
                val r = if (lado > LADO_CARATULA) android.graphics.Bitmap.createScaledBitmap(b, (b.width * LADO_CARATULA / lado).coerceAtLeast(1), (b.height * LADO_CARATULA / lado).coerceAtLeast(1), true) else b
                val tmp = File(f.path + ".tmp")
                tmp.outputStream().use { r.compress(android.graphics.Bitmap.CompressFormat.JPEG, 85, it) }
                bien = tmp.renameTo(f) || (f.delete() && tmp.renameTo(f))
                if (r !== b) r.recycle(); b.recycle()
            }
        }
        bien
    } catch (_: Throwable) { false }

    // ---------- Para la interfaz ----------

    class Album(val clave: String, val nombre: String, val artista: String, val anio: Int, val pistas: List<Pista>, val caratula: String?)
    class Artista(val nombre: String, val pistas: List<Pista>, val albumes: List<Album>, val caratula: String?)
    /** Todo lo que muestra la sección, armado una vez por versión del índice. */
    class Coleccion(val canciones: List<ItemLista>, val albumes: List<Album>, val artistas: List<Artista>, private val itemDe: Map<String, ItemLista>, val pistas: List<Pista> = emptyList()) {
        fun items(l: List<Pista>): List<ItemLista> = l.mapNotNull { itemDe[it.uri] }
        fun album(clave: String) = albumes.firstOrNull { it.clave == clave }
        fun artista(nombre: String) = artistas.firstOrNull { it.nombre.equals(nombre, ignoreCase = true) }
        /** Buscador de «Tu música local»: título, artista, álbum, artista del álbum y nombre de archivo, sin acentos. */
        fun cancionesBuscadas(consulta: String): List<ItemLista> {
            if (consulta.isBlank()) return canciones
            val uris = pistas.filter { pistaCoincideBusqueda(it, consulta) }.map { it.uri }.toHashSet()
            return canciones.filter { it.url in uris }
        }
        fun albumesBuscados(consulta: String): List<Album> =
            if (consulta.isBlank()) albumes else albumes.filter { a ->
                coincideBusquedaLocal(consulta, a.nombre, a.artista) || a.pistas.any { pistaCoincideBusqueda(it, consulta) }
            }
        fun artistasBuscados(consulta: String): List<Artista> =
            if (consulta.isBlank()) artistas else artistas.filter { r ->
                coincideBusquedaLocal(consulta, r.nombre) || r.albumes.any { coincideBusquedaLocal(consulta, it.nombre, it.artista) } ||
                    r.pistas.any { pistaCoincideBusqueda(it, consulta) }
            }
    }

    /** Minúsculas sin acentos ni marcas: «cancion» encuentra «Canción» y «album» encuentra «Álbum». */
    internal fun normalizarBusquedaLocal(t: String): String =
        java.text.Normalizer.normalize(t.lowercase(), java.text.Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "").replace(Regex("\\s+"), " ").trim()

    /** Cada palabra escrita debe aparecer en algún campo (título/artista/álbum), sin importar acentos ni orden. */
    internal fun coincideBusquedaLocal(consulta: String, vararg campos: String): Boolean {
        val palabras = normalizarBusquedaLocal(consulta).split(" ").filter { it.isNotBlank() }
        if (palabras.isEmpty()) return true
        val texto = campos.joinToString(" ") { normalizarBusquedaLocal(it) }
        return palabras.all { texto.contains(it) }
    }

    internal fun pistaCoincideBusqueda(p: Pista, consulta: String): Boolean =
        coincideBusquedaLocal(consulta, p.titulo, p.artista, p.album, p.artistaAlbum, p.nombre)
    @Volatile private var coleccionCache: Pair<List<Pista>, Coleccion>? = null

    /** «Uno, Dos/ Tres feat. Cuatro» → los artistas por separado. La barra solo separa con espacio al lado («AC/DC» queda entero). */
    internal fun separarArtistas(t: String): List<String> = (limpio(t) ?: "").let { s -> s.split(Regex("\\s*(?:,|;|\\s/|/\\s|\\s+feat\\.?\\s+|\\s+ft\\.?\\s+)\\s*", RegexOption.IGNORE_CASE)).map { it.trim() }.filter { it.isNotEmpty() }
            .distinctBy { it.lowercase() }.ifEmpty { listOf(s.ifEmpty { "Desconocido" }) } }

    private fun cotejador() = java.text.Collator.getInstance(java.util.Locale("es")).apply { strength = java.text.Collator.PRIMARY }

    fun coleccion(ctx: Context): Coleccion {
        val todas = pistasTodas(ctx)
        coleccionCache?.let { if (it.first === todas) return it.second }
        val vis = todas.filter { it.fuera == null }
        val hay = dirCaratulas(ctx).list()?.toHashSet() ?: hashSetOf()
        val dir = dirCaratulas(ctx).path
        fun url(n: String) = if (n.isNotEmpty() && n in hay) "file://$dir/$n" else null
        val porAlbum = vis.groupBy { claveAlbum(it) }
        // La del álbum: la de su primera canción que traiga imagen; la usan también las suyas que no traen ninguna
        val caraAlbum = porAlbum.mapValues { (_, l) -> l.sortedWith(compareBy({ it.disco }, { it.pistaN })).firstNotNullOfOrNull { url(it.caratula) } }
        val itemDe = HashMap<String, ItemLista>(vis.size * 2)
        for (p in vis) itemDe[p.uri] = ItemLista(limpio(p.titulo) ?: p.nombre, limpio(p.artista) ?: "Desconocido", if (p.durMs > 0) p.durMs / 1000 else -1L,
            url(p.caratula) ?: caraAlbum[claveAlbum(p)], p.uri, esMusica = true)
        val col = cotejador()
        val canciones = vis.sortedWith { x, y -> col.compare(x.titulo, y.titulo).takeIf { it != 0 } ?: col.compare(x.artista, y.artista) }.mapNotNull { itemDe[it.uri] }
        val ordenDisco = compareBy<Pista>({ it.disco }, { it.pistaN }).thenComparator { x, y -> col.compare(x.titulo, y.titulo) }
        val albumes = porAlbum.mapNotNull { (clave, l) ->
            if (clave == null) return@mapNotNull null
            val primeros = l.map { separarArtistas(it.artista).first() }.distinctBy { it.lowercase() }
            val artista = l.firstOrNull { it.artistaAlbum.isNotBlank() }?.artistaAlbum ?: if (primeros.size == 1) primeros[0] else "Varios artistas"
            Album(clave, limpio(l.first().album) ?: l.first().album, limpio(artista) ?: artista, l.maxOf { it.anio }, l.sortedWith(ordenDisco), caraAlbum[clave])
        }.sortedWith { x, y -> col.compare(x.nombre, y.nombre) }
        val albumDe = albumes.associateBy { it.clave }
        val porArtista = LinkedHashMap<String, Pair<String, MutableList<Pista>>>()
        for (p in vis) for (a in separarArtistas(p.artista)) porArtista.getOrPut(a.lowercase()) { a to ArrayList() }.second.add(p)
        val artistas = porArtista.values.map { (nombre, l) ->
            val suyos = l.mapNotNull { claveAlbum(it) }.distinct().mapNotNull { albumDe[it] }
                .sortedWith(compareByDescending<Album> { it.anio }.thenComparator { x, y -> col.compare(x.nombre, y.nombre) })
            val uris = l.map { it.uri }.toHashSet()
            val cara = suyos.filter { it.caratula != null }.maxByOrNull { a -> a.pistas.count { it.uri in uris } }?.caratula ?: l.firstNotNullOfOrNull { itemDe[it.uri]?.miniaturaUrl }
            val canc = l.sortedWith(compareBy<Pista> { it.album.isEmpty() }.thenComparator { x, y -> col.compare(x.album, y.album) }.then(ordenDisco))
            Artista(nombre, canc, suyos, cara)
        }.sortedWith { x, y -> if ((x.nombre == "Desconocido") != (y.nombre == "Desconocido")) (if (x.nombre == "Desconocido") 1 else -1) else col.compare(x.nombre, y.nombre) }
        val c = Coleccion(canciones, albumes, artistas, itemDe, vis)
        coleccionCache = todas to c
        return c
    }

    /** Canciones en orden alfabético por título (sin distinguir mayúsculas ni tildes). */
    fun items(ctx: Context): List<ItemLista> = coleccion(ctx).canciones
    /** Lo agregado más reciente primero (para la portada de Música). */
    fun recientes(ctx: Context, n: Int): List<ItemLista> = coleccion(ctx).items(pistas(ctx).sortedByDescending { it.fecha }.take(n))

    fun duracionTexto(ms: Long): String { val s = ms / 1000; return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60) }
}

/** Tarjeta de «Tu música local» (portada de Música y pantalla propia): icono, título, texto y, si hay, un botón. */
fun tarjetaMusicaLocal(ctx: Context, titulo: String, texto: String, boton: String?, alBoton: () -> Unit): android.view.View {
    val d = ctx.resources.displayMetrics.density
    fun px(v: Int) = (v * d).toInt()
    fun col(id: Int) = androidx.core.content.ContextCompat.getColor(ctx, id)
    val marco = android.widget.LinearLayout(ctx).apply {
        orientation = android.widget.LinearLayout.VERTICAL
        setPadding(px(16), px(16), px(16), px(14))
        background = android.graphics.drawable.GradientDrawable().apply { setColor(col(R.color.mar_elevada)); cornerRadius = 16 * d }
    }
    val fila = android.widget.LinearLayout(ctx).apply { orientation = android.widget.LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL }
    fila.addView(android.widget.ImageView(ctx).apply {
        setImageResource(R.drawable.ic_op_musica_local); setColorFilter(col(R.color.mar_acento)); setPadding(px(11), px(11), px(11), px(11))
        background = android.graphics.drawable.GradientDrawable().apply { shape = android.graphics.drawable.GradientDrawable.OVAL; setColor(col(R.color.mar_superficie)) }
    }, android.widget.LinearLayout.LayoutParams(px(48), px(48)).apply { marginEnd = px(14) })
    val textos = android.widget.LinearLayout(ctx).apply { orientation = android.widget.LinearLayout.VERTICAL }
    textos.addView(android.widget.TextView(ctx).apply { text = titulo; textSize = 17f; setTypeface(null, android.graphics.Typeface.BOLD); setTextColor(col(R.color.mar_texto)) })
    textos.addView(android.widget.TextView(ctx).apply { text = texto; textSize = 14f; setTextColor(col(R.color.mar_texto_suave)); setPadding(0, px(4), 0, 0); setLineSpacing(px(2).toFloat(), 1f) })
    fila.addView(textos, android.widget.LinearLayout.LayoutParams(0, -2, 1f))
    marco.addView(fila)
    if (boton != null) marco.addView(android.widget.TextView(ctx).apply {
        text = boton; textSize = 15f; setTypeface(null, android.graphics.Typeface.BOLD); setTextColor(col(R.color.mar_acento))
        setPadding(px(18), px(9), px(18), px(9)); setBackgroundResource(Estilo.buscador()); setOnClickListener { alBoton() }
    }, android.widget.LinearLayout.LayoutParams(-2, -2).apply { gravity = android.view.Gravity.END; topMargin = px(12) })
    return android.widget.FrameLayout(ctx).apply { setPadding(px(16), px(4), px(16), px(10)); addView(marco) }
}

/** La tarjeta que toca según el estado: 0 sin permiso, 1 sin carpetas, 2 con carpetas pero sin canciones. */
fun tarjetaLocalPara(ctx: Context, estado: Int, total: Int, buscando: Boolean, alBoton: () -> Unit): android.view.View = when {
    estado == 0 -> tarjetaMusicaLocal(ctx, "Tu música del aparato, aquí mismo",
        "Escucha las canciones que ya tienes en el teléfono con el mismo reproductor y el mismo sonido de SOP. Nada se borra ni se mueve.", "Activar", alBoton)
    estado == 1 -> tarjetaMusicaLocal(ctx, "Elige dónde guardas tu música",
        "Agrega la carpeta de tu música. Puedes sumar varias y quitarlas cuando quieras: quitar una no borra nada del aparato.", "Agregar carpeta", alBoton)
    buscando && total == 0 -> tarjetaMusicaLocal(ctx, "Buscando canciones…", "Estamos revisando tus carpetas. Puedes seguir usando SOP mientras tanto.", null, alBoton)
    else -> tarjetaMusicaLocal(ctx, "No encontramos canciones",
        "Tus carpetas no tienen canciones. Las notas de voz, los audios cortos y lo que ya está en Descargas no cuentan.", "Carpetas", alBoton)
}
