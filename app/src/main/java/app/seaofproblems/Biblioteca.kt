package app.seaofproblems

import android.content.ContentValues
import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.MediaStore
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import org.json.JSONArray
import org.json.JSONObject
import org.schabi.newpipe.extractor.InfoItem
import org.schabi.newpipe.extractor.stream.StreamInfo
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Parte 39 — cuidado de la biblioteca de Descargados:
 *  (a) reparar archivos sin carátula o con etiquetas pobres (sobre una copia; conserva la fecha del archivo);
 *  (b) reemplazar SOLO el audio de un descargado (conserva nombre, etiquetas, carátula y lugar en las listas);
 *  (c) vigilar listas/canales de YouTube y descargar solos los videos nuevos (al abrir la app y con un trabajo periódico).
 */
object Biblioteca {
    // ------------------------------------------------------------------ utilidades de archivo
    private fun copiarACache(ctx: Context, uri: String, ext: String): File {
        val f = File(File(ctx.cacheDir, "biblioteca").apply { mkdirs() }, "copia_${System.nanoTime()}.$ext")
        val entrada = if (uri.startsWith("content://")) ctx.contentResolver.openInputStream(Uri.parse(uri)) else File(uri).inputStream()
        (entrada ?: throw java.io.IOException("No se pudo abrir el archivo")).use { i -> f.outputStream().use { o -> i.copyTo(o) } }
        return f
    }

    /** Sustituye el contenido del archivo original conservando su fecha de modificación. */
    fun escribirDeVuelta(ctx: Context, uri: String, nuevo: File) {
        if (uri.startsWith("content://")) {
            val u = Uri.parse(uri)
            val vieja = ctx.contentResolver.query(u, arrayOf(MediaStore.MediaColumns.DATE_MODIFIED), null, null, null)?.use { if (it.moveToFirst()) it.getLong(0) else null }
            (ctx.contentResolver.openOutputStream(u, "rwt") ?: throw java.io.IOException("Sin acceso de escritura")).use { o -> nuevo.inputStream().use { it.copyTo(o) } }
            // Además de la columna, se fija la fecha del archivo en disco (su ruta real) y se pide reindexar
            val ruta = ctx.contentResolver.query(u, arrayOf(MediaStore.MediaColumns.DATA), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
            if (vieja != null && ruta != null) try {
                File(ruta).setLastModified(vieja * 1000)
                android.media.MediaScannerConnection.scanFile(ctx, arrayOf(ruta), null, null)
            } catch (_: Exception) {}
            // MediaStore reescribe la fecha al cerrar y otra vez al reindexar: se restaura hasta que se queda
            if (vieja != null) for (intento in 0 until 6) {
                try {
                    ctx.contentResolver.update(u, ContentValues().apply { put(MediaStore.MediaColumns.DATE_MODIFIED, vieja) }, null, null)
                    val ahora = ctx.contentResolver.query(u, arrayOf(MediaStore.MediaColumns.DATE_MODIFIED), null, null, null)?.use { if (it.moveToFirst()) it.getLong(0) else null }
                    if (ahora == vieja && intento >= 2) break
                } catch (_: Exception) {}
                Thread.sleep(700)
            }
        } else {
            val f = File(uri); val t = f.lastModified()
            nuevo.copyTo(f, overwrite = true); f.setLastModified(t)
        }
    }

    private fun leerBytes(ctx: Context, uri: String): ByteArray? = try {
        (if (uri.startsWith("content://")) ctx.contentResolver.openInputStream(Uri.parse(uri)) else File(uri).inputStream())?.use { it.readBytes() }
    } catch (_: Exception) { null }

    private fun portadaIncrustada(ctx: Context, uri: String): ByteArray? {
        val r = MediaMetadataRetriever()
        return try {
            if (uri.startsWith("content://")) r.setDataSource(ctx, Uri.parse(uri)) else r.setDataSource(uri)
            r.embeddedPicture
        } catch (_: Exception) { null } finally { try { r.release() } catch (_: Exception) {} }
    }

    private fun duracionMs(ctx: Context, uri: String): Long {
        val r = MediaMetadataRetriever()
        return try {
            if (uri.startsWith("content://")) r.setDataSource(ctx, Uri.parse(uri)) else r.setDataSource(uri)
            r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        } catch (_: Exception) { 0L } finally { try { r.release() } catch (_: Exception) {} }
    }

    private fun tieneTexto(tag: Etiquetas.Id3?, id: String) = tag?.marcos?.any { it.id == id && !Etiquetas.textoDe(it).isNullOrBlank() } == true

    // ------------------------------------------------------------------ (a) reparar
    class Informe(val revisados: Int, val reparados: List<String>, val noReparables: List<String>, val yaBien: Int)

    private fun esAudioReparable(d: DescargaLocal) = d.estado == "COMPLETADO" && d.uriFinal != null && d.urlVideo == null && (d.extension ?: "") in listOf("mp3", "m4a")

    fun necesitaReparar(ctx: Context, d: DescargaLocal): Boolean {
        if (!esAudioReparable(d)) return false
        return if (d.extension == "mp3") {
            val tag = leerBytes(ctx, d.uriFinal!!)?.let { Etiquetas.leerId3(it) }
            tag == null || tag.marcos.none { it.id == "APIC" } || !tieneTexto(tag, "TIT2") || !tieneTexto(tag, "TPE1")
        } else portadaIncrustada(ctx, d.uriFinal!!) == null
    }

    private fun separar(d: DescargaLocal, info: StreamInfo): Pair<String, String> {
        val i = d.titulo.indexOf(" - ")
        if (i > 0) return d.titulo.substring(i + 3).trim() to d.titulo.substring(0, i).trim()
        val art = (info.uploaderName ?: "").replace(Regex("""\s*-\s*Topic$""", RegexOption.IGNORE_CASE), "").replace(Regex("""VEVO$""", RegexOption.IGNORE_CASE), "").trim()
        return (info.name ?: d.titulo) to art
    }

    private fun sinTiempos(lrc: String) = lrc.lines().joinToString("\n") { it.replace(Regex("""\[[^\]]*]"""), "").trim() }.trim()

    /** URL de página guardada o, si no hay, la mejor coincidencia de YouTube para el nombre («Artista - Título») y la duración del archivo. */
    private fun resolverUrl(ctx: Context, d: DescargaLocal): String? {
        d.urlPagina?.let { return it }
        val i = d.titulo.indexOf(" - ")
        val art = if (i > 0) d.titulo.substring(0, i).trim() else ""
        val tit = if (i > 0) d.titulo.substring(i + 3).trim() else d.titulo
        val cands = Spotify.buscarYt("$art $tit".trim(), true).ifEmpty { Spotify.buscarYt("$art $tit".trim(), false) }
        if (cands.isEmpty()) return null
        val dur = d.uriFinal?.let { duracionMs(ctx, it) } ?: 0L
        val (ok, primero) = Spotify.elegir(Spotify.Pista("", tit, art.ifBlank { cands.first().canal ?: "" }, dur, null), cands)
        return (ok?.candidato ?: primero)?.url
    }

    /** true = reparado; false = no se pudo; null = no hacía falta. */
    fun repararUno(ctx: Context, d: DescargaLocal): Boolean? {
        if (!necesitaReparar(ctx, d)) return null
        val uri = d.uriFinal!!; val ext = d.extension!!
        var copia: File? = null
        return try {
            val url = resolverUrl(ctx, d) ?: return false
            val info = StreamInfo.getInfo(Sitios.servicioDe(url), url)
            val (titulo, artista) = separar(d, info)
            copia = copiarACache(ctx, uri, ext)
            val img = (d.caratulaUrl?.let { Caratulas.bytesDe(it) }) ?: Caratulas.bytesDe(Caratulas.mejorUrl(info.thumbnails))
            if (ext == "mp3") {
                val tag = Etiquetas.leerId3(copia.readBytes())
                val agregar = ArrayList<Etiquetas.Marco>()
                if (!tieneTexto(tag, "TIT2")) agregar.add(Etiquetas.marcoTexto("TIT2", titulo))
                if (!tieneTexto(tag, "TPE1") && artista.isNotBlank()) agregar.add(Etiquetas.marcoTexto("TPE1", artista))
                if (tag?.marcos?.none { it.id == "USLT" } != false) {
                    val l = Letras.buscar(titulo, artista, info.duration.toDouble())
                    val txt = l?.plana?.takeIf { it.isNotBlank() } ?: l?.sincronizada?.takeIf { it.isNotBlank() }?.let { sinTiempos(it) }
                    if (!txt.isNullOrBlank()) agregar.add(Etiquetas.marcoLetra(txt))
                }
                if (agregar.isNotEmpty() && !Etiquetas.aplicarMp3(copia, agregar)) return false
                if (tag?.marcos?.none { it.id == "APIC" } != false && img != null) Caratulas.incrustar(copia, img, "mp3")
                val despues = Etiquetas.leerId3(copia.readBytes())
                val mejoro = despues != null && (despues.marcos.any { it.id == "APIC" } || agregar.isNotEmpty()) &&
                    tieneTexto(despues, "TIT2")
                if (!mejoro) return false
            } else {
                if (img == null || !Caratulas.incrustar(copia, img, "m4a")) return false
            }
            escribirDeVuelta(ctx, uri, copia)
            true
        } catch (e: Throwable) {
            android.util.Log.w("Biblioteca", "No se pudo reparar ${d.titulo}: $e"); false
        } finally { copia?.delete() }
    }

    fun repararTodo(ctx: Context, perfil: String, progreso: (Int, Int) -> Unit): Informe {
        val lista = Descargador.getInstance(ctx).descargas.value.filter { it.perfil == perfil && esAudioReparable(it) }
        val ok = ArrayList<String>(); val mal = ArrayList<String>(); var bien = 0
        lista.forEachIndexed { i, d ->
            progreso(i, lista.size)
            when (repararUno(ctx, d)) { true -> ok.add(d.titulo); false -> mal.add(d.titulo); null -> bien++ }
        }
        progreso(lista.size, lista.size)
        return Informe(lista.size, ok, mal, bien)
    }

    // ------------------------------------------------------------------ (b) reemplazar audio
    /** Encola la descarga del audio nuevo; al terminar, [aplicarReemplazo] lo pone dentro del archivo viejo. Devuelve un mensaje de error o null. */
    fun reemplazarAudio(ctx: Context, d: DescargaLocal): String? {
        val ext = d.extension ?: ""
        if (d.urlVideo != null || ext !in listOf("mp3", "m4a") || d.uriFinal == null) return "Solo se puede reemplazar el audio de archivos MP3 o M4A."
        if (!Descargador.compuertaAbierta) return "Las descargas no están disponibles en este teléfono."
        return try {
            val url = resolverUrl(ctx, d) ?: return "No se encontró el mismo tema."
            val info = StreamInfo.getInfo(Sitios.servicioDe(url), url)
            val audio = info.audioStreams?.filter { it.format == org.schabi.newpipe.extractor.MediaFormat.M4A && it.isUrl && it.content.isNotBlank() }?.maxByOrNull { it.averageBitrate }
                ?: return "No hay un audio descargable para ese tema."
            Descargador.getInstance(ctx).agregarDescarga(d.titulo, audio.content, null, d.tipo, ext, d.perfil, null, d.calidad, info.url, Descargador.idDe(audio), reemplazaId = d.id)
            null
        } catch (e: Exception) { "No se pudo preparar el reemplazo." }
    }

    /** Pone el audio nuevo [nuevo] en el archivo del descargado [viejoUri] conservando sus etiquetas y su carátula. */
    fun aplicarReemplazo(ctx: Context, viejoUri: String, nuevo: File, ext: String): Boolean = try {
        if (ext == "mp3") {
            val previas = leerBytes(ctx, viejoUri)?.let { Etiquetas.leerId3(it) }?.marcos ?: emptyList()
            val conservar = previas.filter { !(it.id == "TXXX" && Etiquetas.txxxDe(it)?.first?.uppercase()?.startsWith("REPLAYGAIN") == true) }   // el ReplayGain nuevo ya viene medido
            if (conservar.isNotEmpty() && !Etiquetas.aplicarMp3(nuevo, conservar)) throw java.io.IOException("etiquetas")
        } else {
            portadaIncrustada(ctx, viejoUri)?.let { Caratulas.incrustar(nuevo, it, ext) }
        }
        escribirDeVuelta(ctx, viejoUri, nuevo)
        true
    } catch (e: Throwable) { android.util.Log.w("Biblioteca", "Reemplazo fallido: $e"); false }

    // ------------------------------------------------------------------ (c) vigilancia
    private fun prefs(ctx: Context, perfil: String) = SinConexion.prefsPerfil(ctx, perfil, "vigilancia")

    class Vigilada(val url: String, val nombre: String, val vistos: Set<String>)

    fun vigiladas(ctx: Context, perfil: String): List<Vigilada> = try {
        val a = JSONArray(prefs(ctx, perfil).getString("lista", "[]"))
        (0 until a.length()).map { a.getJSONObject(it) }.map { o ->
            Vigilada(o.getString("url"), o.optString("nombre"), o.optJSONArray("vistos")?.let { v -> (0 until v.length()).map { v.getString(it) }.toSet() } ?: emptySet())
        }
    } catch (_: Exception) { emptyList() }

    private fun guardar(ctx: Context, perfil: String, l: List<Vigilada>) {
        val a = JSONArray()
        l.forEach { a.put(JSONObject().put("url", it.url).put("nombre", it.nombre).put("vistos", JSONArray(it.vistos.toList()))) }
        prefs(ctx, perfil).edit().putString("lista", a.toString()).apply()
    }

    fun vigilando(ctx: Context, perfil: String, url: String) = vigiladas(ctx, perfil).any { it.url == url }

    fun soloWifi(ctx: Context, perfil: String) = prefs(ctx, perfil).getBoolean("solo_wifi", true)
    fun fijarSoloWifi(ctx: Context, perfil: String, v: Boolean) { prefs(ctx, perfil).edit().putBoolean("solo_wifi", v).apply() }

    /** Videos actuales de un canal (pestaña Videos) o de una lista (primera página). Esto es lo que se considera «ya visto» al marcar. */
    fun videosDe(url: String): List<String> {
        val servicio = Sitios.servicioDe(url)
        return if (url.contains("list=") || url.contains("/playlist")) {
            org.schabi.newpipe.extractor.playlist.PlaylistInfo.getInfo(servicio, url).relatedItems.filter { it.infoType == InfoItem.InfoType.STREAM }.map { it.url }
        } else {
            val info = org.schabi.newpipe.extractor.channel.ChannelInfo.getInfo(servicio, url)
            val tab = info.tabs?.firstOrNull { it.contentFilters?.contains("videos") == true } ?: return emptyList()
            org.schabi.newpipe.extractor.channel.tabs.ChannelTabInfo.getInfo(servicio, tab).relatedItems.filter { it.infoType == InfoItem.InfoType.STREAM }.map { it.url }
        }
    }

    /** Marca/desmarca. Al marcar, lo que ya existe cuenta como visto: solo se bajan los videos que aparezcan DESPUÉS. Devuelve true si queda vigilado. */
    fun alternar(ctx: Context, perfil: String, url: String, nombre: String): Boolean {
        val l = vigiladas(ctx, perfil).toMutableList()
        if (l.any { it.url == url }) { l.removeAll { it.url == url }; guardar(ctx, perfil, l); return false }
        val vistos = try { videosDe(url).toSet() } catch (_: Exception) { emptySet() }
        l.add(Vigilada(url, nombre, vistos)); guardar(ctx, perfil, l)
        return true
    }

    private fun redPermitida(ctx: Context, perfil: String): Boolean {
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
        val red = cm.activeNetwork ?: return false
        val cap = cm.getNetworkCapabilities(red) ?: return false
        if (!cap.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)) return false
        return !soloWifi(ctx, perfil) || cap.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }

    private const val MAX_POR_REVISION = 5

    /** Revisa lo vigilado de un perfil y encola lo nuevo (audio MP3). Devuelve cuántos videos nuevos se pusieron a descargar. */
    fun revisar(ctx: Context, perfil: String): Int {
        if (!Descargador.compuertaAbierta || !redPermitida(ctx, perfil)) return 0
        val l = vigiladas(ctx, perfil)
        if (l.isEmpty()) return 0
        var puestas = 0
        val nuevas = ArrayList<Vigilada>()
        for (v in l) {
            var vistos = v.vistos
            try {
                val actuales = videosDe(v.url)
                val nuevos = actuales.filter { it !in v.vistos }.take(MAX_POR_REVISION - minOf(puestas, MAX_POR_REVISION))
                for (u in nuevos) {
                    try {
                        val info = StreamInfo.getInfo(Sitios.servicioDe(u), u)
                        val audio = info.audioStreams?.filter { it.format == org.schabi.newpipe.extractor.MediaFormat.M4A && it.isUrl && it.content.isNotBlank() }?.maxByOrNull { it.averageBitrate } ?: continue
                        Descargador.getInstance(ctx).agregarDescarga(nombreArchivoLimpio(info.name, info.uploaderName), audio.content, null, "MP3", "mp3", perfil, Caratulas.mejorUrl(info.thumbnails), "MP3", info.url, Descargador.idDe(audio), duracionSeg = info.duration)
                        vistos = vistos + u; puestas++
                    } catch (_: Exception) { /* se reintenta en la próxima revisión */ }
                }
                // Lo que no se alcanzó a bajar por el tope de la revisión sigue siendo «nuevo»; lo demás ya cuenta como visto
                vistos = vistos + actuales.filter { it in v.vistos }
            } catch (_: Exception) {}
            nuevas.add(Vigilada(v.url, v.nombre, vistos))
        }
        guardar(ctx, perfil, nuevas)
        return puestas
    }

    private fun avisar(ctx: Context, n: Int) {
        if (n <= 0) return
        try {
            val nm = androidx.core.app.NotificationManagerCompat.from(ctx)
            if (!nm.areNotificationsEnabled()) return
            if (android.os.Build.VERSION.SDK_INT >= 26) {
                val m = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager
                m.createNotificationChannel(android.app.NotificationChannel("VigilanciaChannel", "Novedades", android.app.NotificationManager.IMPORTANCE_LOW))
            }
            val noti = androidx.core.app.NotificationCompat.Builder(ctx, "VigilanciaChannel")
                .setSmallIcon(android.R.drawable.stat_sys_download_done).setContentTitle("Novedades descargadas: $n")
                .setPriority(androidx.core.app.NotificationCompat.PRIORITY_LOW).setAutoCancel(true).build()
            @Suppress("MissingPermission") nm.notify(2101, noti)
        } catch (_: Throwable) {}
    }

    fun programar(ctx: Context) {
        val r = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).setRequiresStorageNotLow(true).build()
        WorkManager.getInstance(ctx).enqueueUniquePeriodicWork("vigilancia_periodico", ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<TrabajoVigilancia>(12, TimeUnit.HOURS).setConstraints(r).build())
    }

    class TrabajoVigilancia(ctx: Context, p: WorkerParameters) : Worker(ctx, p) {
        override fun doWork(): Result {
            var total = 0
            for (perfil in SinConexion.perfilesDeLaApp(applicationContext)) total += try { revisar(applicationContext, perfil) } catch (_: Exception) { 0 }
            avisar(applicationContext, total)
            return Result.success()
        }
    }
}
