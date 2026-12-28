package app.seaofproblems

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import app.seaofproblems.data.Http
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.StreamInfo
import java.io.File
import java.io.RandomAccessFile
import java.security.KeyStore
import java.security.SecureRandom
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.CipherOutputStream
import javax.crypto.KeyGenerator
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Parte 23 — «Sin conexión»: almacén interno CIFRADO donde el algoritmo local de cada perfil guarda solo (WorkManager, solo con
 * red no medida) las pistas que ese perfil más escucha. Las descargas MANUALES no pasan por aquí.
 *  - Cifrado: AES-256-CTR por pista (permite saltar a cualquier punto al reproducir). La llave de cada perfil se genera al azar y
 *    se guarda envuelta con una llave AES-GCM del Android Keystore (la llave de envoltura no sale del almacén seguro del teléfono).
 *  - Aislado por perfil: carpeta, llave, índice y contador de escuchas propios; al eliminar el perfil todo se borra.
 *  - Sin compuerta de 64 bits: funciona igual en 32 bits.
 */
object SinConexion {
    private const val ALIAS = "sop_sinconexion_v1"
    const val ESQUEMA = "sinconexion"
    private const val MAX_POR_TANDA = 6

    data class Pista(
        val url: String, val titulo: String, val canal: String?, val miniatura: String?, val duracionSeg: Long,
        val archivo: String, val bytes: Long, val nonce: String, val guardadaMs: Long,
        val rgGananciaDb: Double = Double.NaN, val rgPico: Double = 0.0   // Parte 36
    )

    private val cerrojo = Any()

    // ---------- ajustes por perfil ----------
    /** SharedPreferences de un perfil por id (mismo esquema que MainActivity.prefsDe: «principal» sin sufijo). */
    fun prefsPerfil(ctx: Context, perfil: String, base: String) =
        ctx.getSharedPreferences(if (perfil == "principal") base else "${base}_$perfil", Context.MODE_PRIVATE)

    /** Tope en MB del perfil: 0 = apagado; por defecto 500. */
    fun topeMb(ctx: Context, perfil: String): Int = prefsPerfil(ctx, perfil, "ajustes").getInt("sc_tope_mb", 500)
    fun fijarTopeMb(ctx: Context, perfil: String, mb: Int) {
        prefsPerfil(ctx, perfil, "ajustes").edit().putInt("sc_tope_mb", mb).apply()
        if (mb > 0) limpiar(ctx, perfil)
        programar(ctx)
    }

    /** «Calidad sin conexión» por perfil: 0 = Alta (~160 kbps), 1 = Equilibrada (~96), 2 = Ligera (~64). Por defecto Alta. */
    private val ESCALONES_KBPS = intArrayOf(160, 96, 64)
    fun calidad(ctx: Context, perfil: String): Int = prefsPerfil(ctx, perfil, "ajustes").getInt("sc_calidad", 0).coerceIn(0, 2)
    fun fijarCalidad(ctx: Context, perfil: String, escalon: Int) { prefsPerfil(ctx, perfil, "ajustes").edit().putInt("sc_calidad", escalon.coerceIn(0, 2)).apply() }
    /** Descargas inteligentes activas = hay tope (0 = apagado). */
    fun activo(ctx: Context, perfil: String): Boolean = !true && topeMb(ctx, perfil) > 0

    /**
     * Elige entre las pistas que la propia fuente sirve el escalón pedido; NUNCA se recodifica. Alta = la mejor.
     * Equilibrada/Ligera = la mejor que no pase de su objetivo (con 15 % de holgura) o, si ninguna baja tanto, la más ligera.
     */
    fun elegirPorEscalon(streams: List<AudioStream>, escalon: Int): AudioStream? {
        fun kbps(a: AudioStream) = (a.averageBitrate.takeIf { it > 0 } ?: a.bitrate).takeIf { it > 0 } ?: 0
        if (streams.isEmpty()) return null
        if (escalon <= 0) return streams.maxByOrNull { kbps(it) }
        val objetivo = ESCALONES_KBPS[escalon.coerceIn(0, 2)] * 1.15
        return streams.filter { kbps(it) in 1..objetivo.toInt() }.maxByOrNull { kbps(it) }
            ?: streams.minByOrNull { kbps(it).let { k -> if (k == 0) Int.MAX_VALUE else k } }
    }

    fun perfilesDeLaApp(ctx: Context): List<String> = try {
        val a = JSONArray(ctx.getSharedPreferences("perfiles", Context.MODE_PRIVATE).getString("lista", "[]"))
        (0 until a.length()).map { a.getJSONObject(it).getString("id") }
    } catch (_: Exception) { emptyList() }

    // ---------- almacenamiento ----------
    private fun carpeta(ctx: Context, perfil: String) = File(File(ctx.filesDir, "sinconexion"), perfil).apply { mkdirs() }
    private fun archivoIndice(ctx: Context, perfil: String) = File(carpeta(ctx, perfil), "indice.json")
    private fun archivoEscuchas(ctx: Context, perfil: String) = File(carpeta(ctx, perfil), "escuchas.json")

    fun pistas(ctx: Context, perfil: String): List<Pista> = synchronized(cerrojo) { leerIndice(ctx, perfil) }

    private fun leerIndice(ctx: Context, perfil: String): List<Pista> = try {
        val f = archivoIndice(ctx, perfil)
        if (!f.exists()) emptyList() else {
            val a = JSONArray(f.readText())
            (0 until a.length()).map { val o = a.getJSONObject(it)
                Pista(o.getString("url"), o.optString("titulo"), o.optString("canal").ifBlank { null }, o.optString("miniatura").ifBlank { null },
                    o.optLong("duracionSeg"), o.getString("archivo"), o.optLong("bytes"), o.getString("nonce"), o.optLong("guardadaMs"),
                    if (o.has("rgGan")) o.optDouble("rgGan") else Double.NaN, o.optDouble("rgPico", 0.0))
            }.filter { File(carpeta(ctx, perfil), it.archivo).exists() }
        }
    } catch (_: Exception) { emptyList() }

    private fun escribirIndice(ctx: Context, perfil: String, l: List<Pista>) {
        val a = JSONArray()
        l.forEach { p -> a.put(JSONObject().put("url", p.url).put("titulo", p.titulo).put("canal", p.canal ?: "").put("miniatura", p.miniatura ?: "")
            .put("duracionSeg", p.duracionSeg).put("archivo", p.archivo).put("bytes", p.bytes).put("nonce", p.nonce).put("guardadaMs", p.guardadaMs)
            .apply { if (!p.rgGananciaDb.isNaN()) put("rgGan", p.rgGananciaDb).put("rgPico", p.rgPico) }) }
        val tmp = File(carpeta(ctx, perfil), "indice.json.tmp")
        tmp.writeText(a.toString()); tmp.renameTo(archivoIndice(ctx, perfil))
        versionMapa++
    }

    fun buscar(ctx: Context, perfil: String, url: String): Pista? = pistas(ctx, perfil).firstOrNull { it.url == url }

    fun usadoBytes(ctx: Context, perfil: String): Long = pistas(ctx, perfil).sumOf { it.bytes }

    fun borrar(ctx: Context, perfil: String, url: String) = synchronized(cerrojo) {
        val l = leerIndice(ctx, perfil)
        l.filter { it.url == url }.forEach { File(carpeta(ctx, perfil), it.archivo).delete(); archivoCaratula(ctx, perfil, it).delete(); archivoOnda(ctx, perfil, it).delete() }
        escribirIndice(ctx, perfil, l.filter { it.url != url })
    }

    fun vaciar(ctx: Context, perfil: String) = synchronized(cerrojo) {
        carpeta(ctx, perfil).listFiles { f -> f.name.endsWith(".bin") || f.name.endsWith(".part") || f.name.endsWith(".cov") || f.name.endsWith(".onda") || f.name.endsWith(".forma") }?.forEach { it.delete() }
        escribirIndice(ctx, perfil, emptyList())
    }

    fun olvidarPerfil(ctx: Context, perfil: String) = synchronized(cerrojo) {
        carpeta(ctx, perfil).deleteRecursively()
        ctx.getSharedPreferences("sinconexion_llaves", Context.MODE_PRIVATE).edit().remove(perfil).apply()
        llaves.remove(perfil)
    }

    // ---------- llaves: AES-256 por perfil envuelta con el Android Keystore ----------
    private val llaves = HashMap<String, ByteArray>()

    private fun llaveEnvoltura(): javax.crypto.SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? javax.crypto.SecretKey)?.let { return it }
        val g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        g.init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build())
        return g.generateKey()
    }

    internal fun llaveDe(ctx: Context, perfil: String): ByteArray = synchronized(llaves) {
        llaves[perfil]?.let { return it }
        val prefs = ctx.getSharedPreferences("sinconexion_llaves", Context.MODE_PRIVATE)
        val guardada = prefs.getString(perfil, null)
        val llave: ByteArray
        if (guardada != null) {
            val b = Base64.decode(guardada, Base64.NO_WRAP)
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, llaveEnvoltura(), GCMParameterSpec(128, b.copyOfRange(0, 12)))
            llave = c.doFinal(b, 12, b.size - 12)
        } else {
            llave = ByteArray(32).also { SecureRandom().nextBytes(it) }
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.ENCRYPT_MODE, llaveEnvoltura())
            prefs.edit().putString(perfil, Base64.encodeToString(c.iv + c.doFinal(llave), Base64.NO_WRAP)).apply()
        }
        llaves[perfil] = llave
        llave
    }

    internal fun cifradoCtr(modo: Int, llave: ByteArray, nonce8: ByteArray, bloque: Long): Cipher {
        val iv = ByteArray(16)
        System.arraycopy(nonce8, 0, iv, 0, 8)
        for (i in 0 until 8) iv[15 - i] = (bloque ushr (8 * i)).toByte()
        return Cipher.getInstance("AES/CTR/NoPadding").apply { init(modo, SecretKeySpec(llave, "AES"), IvParameterSpec(iv)) }
    }

    // ---------- red ----------
    fun hayRed(ctx: Context): Boolean = try {
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val c = cm.getNetworkCapabilities(cm.activeNetwork)
        c != null && c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) && c.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    } catch (_: Exception) { false }

    fun redNoMedida(ctx: Context): Boolean = try {
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        hayRed(ctx) && !cm.isActiveNetworkMetered
    } catch (_: Exception) { false }

    // ---------- escuchas (para el algoritmo local) ----------
    fun registrarEscucha(ctx: Context, perfil: String, url: String) = synchronized(cerrojo) {
        try {
            val f = archivoEscuchas(ctx, perfil)
            val o = if (f.exists()) JSONObject(f.readText()) else JSONObject()
            val prev = o.optJSONObject(url)
            o.put(url, JSONObject().put("n", (prev?.optInt("n") ?: 0) + 1).put("t", System.currentTimeMillis()))
            if (o.length() > 400) { // se recortan las más viejas
                val viejas = o.keys().asSequence().sortedBy { o.getJSONObject(it).optLong("t") }.take(o.length() - 400).toList()
                viejas.forEach { o.remove(it) }
            }
            f.writeText(o.toString())
        } catch (_: Exception) {}
    }

    /** Veces que se ha escuchado esta pista (0 si ninguna). */
    fun vecesEscuchada(ctx: Context, perfil: String, url: String?): Int = if (url == null) 0 else escuchasDe(ctx, perfil)[url]?.first ?: 0

    fun escuchasDeUrls(ctx: Context, perfil: String): Map<String, Pair<Int, Long>> = escuchasDe(ctx, perfil)

    private fun escuchasDe(ctx: Context, perfil: String): Map<String, Pair<Int, Long>> = try {
        val f = archivoEscuchas(ctx, perfil)
        if (!f.exists()) emptyMap() else JSONObject(f.readText()).let { o -> o.keys().asSequence().associateWith { o.getJSONObject(it).let { x -> x.optInt("n") to x.optLong("t") } } }
    } catch (_: Exception) { emptyMap() }

    class Candidata(val url: String, val titulo: String, val canal: String?, val miniatura: String?, val duracionSeg: Long, val puntos: Double)

    /** Ranking local del perfil: escuchas (×3), favorito (+6) y recencia en el historial (hasta +5). Solo música. */
    fun ranking(ctx: Context, perfil: String): List<Candidata> {
        val datos = LinkedHashMap<String, Candidata>()
        val esc = escuchasDe(ctx, perfil)
        val puntos = HashMap<String, Double>()
        fun leer(base: String): List<JSONObject> = try {
            val a = JSONArray(prefsPerfil(ctx, perfil, base).getString("lista", "[]"))
            (0 until a.length()).mapNotNull { a.optJSONObject(it) }
        } catch (_: Exception) { emptyList() }
        fun anotar(o: JSONObject, extra: Double) {
            val url = o.optString("url")
            if (url.isBlank() || !o.optBoolean("esMusica", false) || url.startsWith("content:") || url.startsWith("/") || url.startsWith("file:")) return
            puntos[url] = (puntos[url] ?: 0.0) + extra
            if (url !in datos) datos[url] = Candidata(url, o.optString("titulo"), o.optString("canal").ifBlank { null },
                o.optString("miniatura").ifBlank { null }, o.optLong("duracionSeg"), 0.0)
        }
        leer("historial").forEachIndexed { i, o -> anotar(o, (50 - i).coerceAtLeast(0) / 10.0) }
        leer("favoritos").forEach { anotar(it, 6.0) }
        return datos.values.map { c -> Candidata(c.url, c.titulo, c.canal, c.miniatura, c.duracionSeg, (puntos[c.url] ?: 0.0) + 3.0 * (esc[c.url]?.first ?: 0)) }
            .sortedByDescending { it.puntos }
    }

    private fun puntosDe(ctx: Context, perfil: String): Map<String, Double> = ranking(ctx, perfil).associate { it.url to it.puntos }

    // ---------- limpieza: lo menos escuchado sale primero ----------
    /** Libera hasta que lo guardado + [reservar] quepa en el tope. Solo expulsa pistas con menos puntos que [puntosMin] (si se da). */
    private fun hacerSitio(ctx: Context, perfil: String, topeBytes: Long, reservar: Long, puntosMin: Double? = null): Boolean = synchronized(cerrojo) {
        var l = leerIndice(ctx, perfil)
        val pts = puntosDe(ctx, perfil)
        val esc = escuchasDe(ctx, perfil)
        fun puntos(p: Pista) = (pts[p.url] ?: 0.0) + 3.0 * (esc[p.url]?.first ?: 0)
        val orden = l.sortedWith(compareBy<Pista>({ puntos(it) }, { esc[it.url]?.second ?: it.guardadaMs }))
        var usado = l.sumOf { it.bytes }
        for (p in orden) {
            if (usado + reservar <= topeBytes) break
            if (puntosMin != null && puntos(p) >= puntosMin) return@synchronized false
            File(carpeta(ctx, perfil), p.archivo).delete(); archivoCaratula(ctx, perfil, p).delete(); archivoOnda(ctx, perfil, p).delete()
            l = l.filter { it.url != p.url }
            usado -= p.bytes
        }
        escribirIndice(ctx, perfil, l)
        usado + reservar <= topeBytes
    }

    fun limpiar(ctx: Context, perfil: String) {
        val mb = topeMb(ctx, perfil)
        if (mb <= 0) return
        hacerSitio(ctx, perfil, mb * 1024L * 1024L, 0L)
    }

    // ---------- descarga cifrada de una pista ----------
    private fun elegirAudio(info: StreamInfo, escalon: Int): AudioStream? {
        val todos = (info.audioStreams ?: emptyList()).filter {
            it.isUrl && it.content.isNotBlank() && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP
        }
        val originales = todos.filter { it.audioTrackType == org.schabi.newpipe.extractor.stream.AudioTrackType.ORIGINAL }
        return elegirPorEscalon(originales.ifEmpty { todos }, escalon)
    }

    private fun bajarCifrado(ctx: Context, perfil: String, url: String, destino: File, nonce8: ByteArray, parar: () -> Boolean, tope: Long): Long {
        val cliente = app.seaofproblems.data.Http.cliente
        val cifrado = cifradoCtr(Cipher.ENCRYPT_MODE, llaveDe(ctx, perfil), nonce8, 0)
        var total = 0L
        var pos = 0L
        val paso = 2L * 1024 * 1024
        CipherOutputStream(destino.outputStream().buffered(), cifrado).use { salida ->
            while (true) {
                if (parar()) throw java.io.IOException("Detenido")
                val req = Request.Builder().url(url).header("User-Agent", "ExoPlayerLib/1.10.1").header("Range", "bytes=$pos-${pos + paso - 1}").build()
                val fin = cliente.newCall(req).execute().use { r ->
                    if (!r.isSuccessful) throw java.io.IOException("HTTP ${r.code}")
                    val cr = r.header("Content-Range")?.substringAfter('/')?.toLongOrNull()
                    val completo = r.code == 200
                    val buf = ByteArray(16384)
                    var leidos = 0L
                    r.body!!.byteStream().use { e ->
                        var n: Int
                        while (e.read(buf).also { n = it } != -1) {
                            salida.write(buf, 0, n); leidos += n; total += n
                            if (total > tope) throw java.io.IOException("Supera el tope")
                            if (parar()) throw java.io.IOException("Detenido")
                        }
                    }
                    pos += leidos
                    completo || (cr != null && pos >= cr) || leidos == 0L
                }
                if (fin) break
            }
        }
        if (total <= 0) throw java.io.IOException("Vacío")
        return total
    }

    /** Cierra una pista ya cifrada en [tmp]: mide la sonoridad, guarda la carátula (tamaño mediano) y la anota en el índice. */
    private fun cerrar(ctx: Context, perfil: String, c: Candidata, tmp: File, nonce: ByteArray, tamano: Long, candidatas: List<String>,
                       tituloInfo: String, canalInfo: String?, durInfo: Long, ext: String): Boolean {
        val nombre = java.util.UUID.randomUUID().toString().take(12) + ".bin"
        // Parte 36: se mide la sonoridad decodificando el archivo cifrado al vuelo (sin copia en claro en el disco)
        val medida = Conversor.medirConOnda({ ex -> ex.setDataSource(DatosCifrados(File(carpeta(ctx, perfil), tmp.name), llaveDe(ctx, perfil), nonce)) }, if (c.duracionSeg > 0) c.duracionSeg else durInfo)
        val rg = medida.sonoridad
        val bytesCov = guardarCaratula(ctx, perfil, candidatas, File(carpeta(ctx, perfil), nombre.removeSuffix(".bin") + ".cov"), nonce)
        synchronized(cerrojo) {
            if (!tmp.renameTo(File(carpeta(ctx, perfil), nombre))) return false
            // Si la pista ya estaba (se guardó dos veces), sus archivos viejos se borran: nada queda huérfano ocupando el tope
            leerIndice(ctx, perfil).filter { it.url == c.url }.forEach { File(carpeta(ctx, perfil), it.archivo).delete(); archivoCaratula(ctx, perfil, it).delete(); archivoOnda(ctx, perfil, it).delete() }
            medida.onda?.let { escribirOnda(File(carpeta(ctx, perfil), nombre.removeSuffix(".bin") + ".forma"), it) }
            val l = leerIndice(ctx, perfil).filter { it.url != c.url }
            escribirIndice(ctx, perfil, l + Pista(c.url, c.titulo.ifBlank { tituloInfo }, c.canal ?: canalInfo,
                c.miniatura ?: candidatas.firstOrNull(), if (c.duracionSeg > 0) c.duracionSeg else durInfo,
                nombre, tamano + bytesCov, Base64.encodeToString(nonce, Base64.NO_WRAP), System.currentTimeMillis(),
                rg?.gananciaDb ?: Double.NaN, rg?.pico ?: 0.0))
        }
        if (bytesCov == 0L) android.util.Log.w("SinConexion", "[$perfil] «${c.titulo}»: la carátula NO se pudo bajar (candidatas=$candidatas)")
        android.util.Log.i("SinConexion", "[$perfil] guardada «${c.titulo}» ${tamano / 1024} KB + carátula ${bytesCov / 1024} KB ($ext) ReplayGain=${rg?.let { "%.2f dB pico %.3f (LUFS %.1f)".format(it.gananciaDb, it.pico, it.lufs) } ?: "sin medida"}")
        return true
    }

    // ---------- «Lo que suena, se queda»: ingesta por reproducción ----------
    @Volatile private var cancelarSonando: java.util.concurrent.atomic.AtomicBoolean? = null

    /** Para lo que se estuviera completando de la canción anterior (cambio de pista). */
    fun dejarDeSeguir() { cancelarSonando?.set(true); cancelarSonando = null }

    /**
     * Una canción empieza a sonar por [urlFlujo] (progresivo). Mientras suena, en un hilo de fondo y sin tocar la reproducción:
     *  - con red no medida, completa en la caché los tramos que falten (tramos cortos: el reproductor espera como mucho uno);
     *  - en cuanto la caché tiene la pista entera, la cifra al almacén del perfil con su carátula y metadatos.
     * No gasta datos nuevos: es lo mismo que ya se descarga para sonar. Apagado (tope 0) = no hace nada.
     */
    fun alSonar(ctx: Context, perfil: String, item: Candidata, urlFlujo: String, candidatas: List<String>, ext: String) {
        dejarDeSeguir()
        if (Tv.esTv(ctx)) return   // en TV no se guarda nada sin conexión
        if (!activo(ctx, perfil) || buscar(ctx, perfil, item.url) != null) return
        val cancelar = java.util.concurrent.atomic.AtomicBoolean(false)
        cancelarSonando = cancelar
        Thread {
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
            try {
                val cache = Http.cacheDe(ctx)
                val limite = System.currentTimeMillis() + maxOf(item.duracionSeg, 60L) * 1000L * 3 + 120_000L
                var fuente: androidx.media3.datasource.cache.CacheDataSource? = null
                while (!cancelar.get() && System.currentTimeMillis() < limite) {
                    val total = androidx.media3.datasource.cache.ContentMetadata.getContentLength(cache.getContentMetadata(urlFlujo))
                    if (total > 0) {
                        if (cache.getCachedBytes(urlFlujo, 0, total) >= total) {
                            // La onda sale ya, directo de la cache (sin sonoridad ni cifrado): la barra no espera a que la cancion termine de guardarse
                            if (ondasRapidas[item.url] == null) {
                                // lo que el usuario esta mirando: se mide a prioridad normal (a la de fondo el sistema la frena hasta 10 veces)
                                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_DEFAULT)
                                val o = Conversor.medirConOnda({ ex -> ex.setDataSource(DatosDeCache(ctx, urlFlujo, total)) }, item.duracionSeg, conSonoridad = false).onda
                                if (o != null) { if (ondasRapidas.size > 12) ondasRapidas.clear(); ondasRapidas[item.url] = o }
                                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
                            }
                            if (cancelar.get()) return@Thread
                            ingerir(ctx, perfil, item, urlFlujo, total, candidatas, ext)
                            return@Thread
                        }
                        if (redNoMedida(ctx)) {
                            // Tramos de 1 MB repartidos entre 4 conexiones (el servidor limita cada conexion por separado): la pista entera llega en pocos segundos
                            val TRAMO = 1024L * 1024
                            val cuantos = ((total + TRAMO - 1) / TRAMO).toInt()
                            val siguiente = java.util.concurrent.atomic.AtomicInteger(0)
                            val hilos = (0 until 4).map {
                                Thread {
                                    val f = Http.fuenteConRed(ctx)
                                    while (!cancelar.get()) {
                                        val k = siguiente.getAndIncrement()
                                        if (k >= cuantos) break
                                        val ini = k * TRAMO
                                        val largo = minOf(TRAMO, total - ini)
                                        if (cache.getCachedBytes(urlFlujo, ini, largo) >= largo) continue
                                        try {
                                            androidx.media3.datasource.cache.CacheWriter(f,
                                                DataSpec.Builder().setUri(urlFlujo).setPosition(ini).setLength(largo).build(), null, null).cache()
                                        } catch (_: Exception) {}
                                    }
                                }.also { h -> h.start() }
                            }
                            hilos.forEach { h -> h.join() }
                            if (cache.getCachedBytes(urlFlujo, 0, total) < total) Thread.sleep(1500)
                            continue
                        }
                    }
                    Thread.sleep(2000)
                }
            } catch (_: InterruptedException) {
            } catch (e: Exception) { android.util.Log.w("SinConexion", "alSonar: $e") }
        }.start()
    }

    private fun ingerir(ctx: Context, perfil: String, item: Candidata, urlFlujo: String, total: Long, candidatas: List<String>, ext: String) {
        val topeBytes = topeMb(ctx, perfil) * 1024L * 1024L
        if (topeBytes <= 0 || total > topeBytes || buscar(ctx, perfil, item.url) != null) return
        val esc = escuchasDe(ctx, perfil)
        val puntos = maxOf((puntosDe(ctx, perfil)[item.url] ?: 0.0) + 3.0 * (esc[item.url]?.first ?: 0), 3.0)
        // Solo se ingiere lo COMPLETO; y solo expulsa a pistas con menos puntos que ella: una a medias nunca saca a una completa
        if (usadoBytes(ctx, perfil) + total > topeBytes && !hacerSitio(ctx, perfil, topeBytes, total, puntos)) return
        val tmp = File(carpeta(ctx, perfil), "${System.nanoTime()}.part")
        try {
            val nonce = ByteArray(8).also { SecureRandom().nextBytes(it) }
            val cifrado = cifradoCtr(Cipher.ENCRYPT_MODE, llaveDe(ctx, perfil), nonce, 0)
            val fuente = Http.fuenteSoloCache(ctx)
            var leidos = 0L
            try {
                fuente.open(DataSpec.Builder().setUri(urlFlujo).setPosition(0).setLength(total).build())
                CipherOutputStream(tmp.outputStream().buffered(), cifrado).use { salida ->
                    val buf = ByteArray(32768)
                    while (true) {
                        val n = fuente.read(buf, 0, buf.size)
                        if (n == C.RESULT_END_OF_INPUT) break
                        salida.write(buf, 0, n); leidos += n
                    }
                }
            } finally { try { fuente.close() } catch (_: Exception) {} }
            if (leidos != total) return
            cerrar(ctx, perfil, Candidata(item.url, item.titulo, item.canal, item.miniatura, item.duracionSeg, puntos), tmp, nonce, leidos, candidatas,
                item.titulo, item.canal, item.duracionSeg, ext)
        } catch (e: Exception) {
            android.util.Log.w("SinConexion", "[$perfil] no se ingirió «${item.titulo}»: $e")
        } finally { tmp.delete() }
    }

    /** Guarda una pista (resuelve la mejor pista progresiva y la cifra). false = no se pudo / no cabía. */
    fun guardar(ctx: Context, perfil: String, c: Candidata, parar: () -> Boolean = { false }): Boolean {
        if (true) return false
        if (Tv.esTv(ctx)) return false
        val mb = topeMb(ctx, perfil)
        if (mb <= 0) return false
        val topeBytes = mb * 1024L * 1024L
        if (buscar(ctx, perfil, c.url) != null) return true
        val tmp = File(carpeta(ctx, perfil), "${System.nanoTime()}.part")
        try {
            val info = StreamInfo.getInfo(Sitios.servicioDe(c.url), c.url)
            val audio = elegirAudio(info, calidad(ctx, perfil)) ?: return false
            val ext = audio.format?.suffix ?: "m4a"
            val nonce = ByteArray(8).also { SecureRandom().nextBytes(it) }
            // El tope se vigila durante la descarga con lo que queda libre; antes se hace sitio con lo menos escuchado
            if (!hacerSitio(ctx, perfil, topeBytes, 0L)) return false
            val libre = topeBytes - usadoBytes(ctx, perfil)
            val estimado = (audio.averageBitrate.takeIf { it > 0 } ?: audio.bitrate).let { kbps -> if (kbps > 0 && info.duration > 0) kbps * 125L * info.duration else 0L }
            if (estimado > topeBytes) return false
            if (estimado > libre && !hacerSitio(ctx, perfil, topeBytes, estimado, c.puntos)) return false
            val tamano = bajarCifrado(ctx, perfil, audio.content, tmp, nonce, parar, topeBytes - usadoBytes(ctx, perfil))
            if (!cerrar(ctx, perfil, c, tmp, nonce, tamano, Caratulas.candidatasGrandes(info.thumbnails, c.miniatura),
                    info.name ?: "", info.uploaderName, info.duration, ext)) return false
            return true
        } catch (e: Exception) {
            android.util.Log.w("SinConexion", "[$perfil] no se guardó «${c.titulo}»: $e")
            return false
        } finally { tmp.delete() }
    }

    /** Una tanda del algoritmo para todos los perfiles; solo con red no medida. Devuelve cuántas pistas nuevas guardó. */
    fun tanda(ctx: Context, parar: () -> Boolean): Int {
        var nuevas = 0
        for (perfil in perfilesDeLaApp(ctx)) {
            if (parar() || !redNoMedida(ctx)) break
            val mb = topeMb(ctx, perfil)
            if (mb <= 0) continue
            limpiar(ctx, perfil)
            var enPerfil = 0
            for (c in ranking(ctx, perfil).take(40)) {
                if (parar() || !redNoMedida(ctx) || enPerfil >= MAX_POR_TANDA) break
                if (buscar(ctx, perfil, c.url) != null) continue
                if (guardar(ctx, perfil, c, parar)) { enPerfil++; nuevas++ }
            }
        }
        return nuevas
    }

    // ---------- carátula cifrada (nonce distinto: nunca se reutiliza el mismo flujo de cifrado) ----------
    private fun nonceCaratula(n: ByteArray) = ByteArray(8) { (n[it].toInt() xor 0xFF).toByte() }
    // ---------- forma de onda de la pista (la silueta del audio: 120 picos de 1 byte; se guarda con la cancion y no sale en respaldos) ----------
    private fun archivoOnda(ctx: Context, perfil: String, p: Pista) = File(carpeta(ctx, perfil), p.archivo.removeSuffix(".bin") + ".forma")

    private fun escribirOnda(f: File, onda: FloatArray) {
        try { f.writeBytes(ByteArray(onda.size) { (onda[it].coerceIn(0f, 1f) * 255f).toInt().toByte() }) } catch (_: Exception) {}
    }

    /** Ondas de canciones que suenan por flujo y aun no estan guardadas: se miden en cuanto la cache tiene la pista entera, sin esperar a cifrarla. */
    private val ondasRapidas = java.util.concurrent.ConcurrentHashMap<String, FloatArray>()

    /** La onda guardada con la cancion, o null si aun no se aprendio (o la cancion no esta guardada). */
    fun onda(ctx: Context, perfil: String, url: String): FloatArray? = try {
        ondasRapidas[url]?.let { return it }
        val p = buscar(ctx, perfil, url) ?: return null
        val f = archivoOnda(ctx, perfil, p)
        if (!f.exists()) null else f.readBytes().takeIf { it.size >= 16 }?.let { b -> FloatArray(b.size) { (b[it].toInt() and 0xFF) / 255f } }
    } catch (_: Throwable) { null }

    /** Canciones guardadas ANTES de que existiera la onda: se aprende una vez, al abrirlas, decodificando el archivo cifrado (sin copia en claro). */
    fun aprenderOnda(ctx: Context, perfil: String, url: String): FloatArray? = try {
        val p = buscar(ctx, perfil, url) ?: return null
        val nonce = Base64.decode(p.nonce, Base64.NO_WRAP)
        val m = Conversor.medirConOnda({ ex -> ex.setDataSource(DatosCifrados(File(carpeta(ctx, perfil), p.archivo), llaveDe(ctx, perfil), nonce)) }, p.duracionSeg)
        m.onda?.also { escribirOnda(archivoOnda(ctx, perfil, p), it) }
    } catch (_: Throwable) { null }

    private fun archivoCaratula(ctx: Context, perfil: String, p: Pista) = File(carpeta(ctx, perfil), p.archivo.removeSuffix(".bin") + ".cov")

    /** Baja la carátula en el mayor tamaño disponible (≥ 640 px si la fuente lo sirve) y la guarda cifrada junto a la pista. */
    private fun guardarCaratula(ctx: Context, perfil: String, candidatas: List<String>, destino: File, nonce8: ByteArray): Long {
        val img = Caratulas.mayorDe(candidatas)?.first ?: return 0L
        return try {
            val c = cifradoCtr(Cipher.ENCRYPT_MODE, llaveDe(ctx, perfil), nonceCaratula(nonce8), 0)
            destino.writeBytes(c.doFinal(img)); img.size.toLong()
        } catch (_: Exception) { destino.delete(); 0L }
    }

    /** Lado largo de la carátula guardada (0 si no hay), sin decodificarla entera. */
    private fun ladoCaratula(ctx: Context, perfil: String, p: Pista): Int = try {
        val f = archivoCaratula(ctx, perfil, p)
        if (!f.exists()) 0 else {
            val c = cifradoCtr(Cipher.DECRYPT_MODE, llaveDe(ctx, perfil), nonceCaratula(Base64.decode(p.nonce, Base64.NO_WRAP)), 0)
            val b = c.doFinal(f.readBytes())
            val o = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
            android.graphics.BitmapFactory.decodeByteArray(b, 0, b.size, o)
            maxOf(o.outWidth, o.outHeight)
        }
    } catch (_: Exception) { 0 }

    /**
     * Cura sola: si la pista se guardó con la carátula pequeña, al abrirla con red se baja la grande y reemplaza a la chica.
     * Corre en un hilo de fondo; las vistas reciben la nueva desde la caché de imágenes.
     */
    fun curarCaratula(ctx: Context, perfil: String, url: String, candidatas: List<String>) {
        Thread {
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
            try {
                val p = buscar(ctx, perfil, url) ?: return@Thread
                if (ladoCaratula(ctx, perfil, p) >= 640) return@Thread
                val nueva = Caratulas.mayorDe(candidatas) ?: return@Thread
                if (nueva.second <= ladoCaratula(ctx, perfil, p)) return@Thread
                synchronized(cerrojo) {
                    val c = cifradoCtr(Cipher.ENCRYPT_MODE, llaveDe(ctx, perfil), nonceCaratula(Base64.decode(p.nonce, Base64.NO_WRAP)), 0)
                    val f = archivoCaratula(ctx, perfil, p)
                    val viejo = f.length()
                    val tmp = File(f.parentFile, f.name + ".tmp")
                    tmp.writeBytes(c.doFinal(nueva.first))
                    if (!tmp.renameTo(f)) { tmp.delete(); return@Thread }
                    escribirIndice(ctx, perfil, leerIndice(ctx, perfil).map { if (it.url == url) it.copy(bytes = it.bytes - viejo + nueva.first.size) else it })
                }
                caratula(ctx, perfil, buscar(ctx, perfil, url) ?: return@Thread)?.let { bmp ->
                    (p.miniatura ?: candidatas.firstOrNull())?.let { reemplazarImagenCacheada(it, bmp) }
                }
                android.util.Log.i("SinConexion", "[$perfil] carátula grande para «${p.titulo}» (${nueva.second} px)")
            } catch (e: Exception) { android.util.Log.w("SinConexion", "curarCaratula: $e") }
        }.start()
    }

    // ---------- las vistas leen la carátula desde el archivo guardado ----------
    @Volatile var perfilVigente: String = "principal"
    @Volatile private var mapaMiniaturas: Pair<String, Map<String, Pista>>? = null
    @Volatile private var versionMapa = 0

    /** Carátula guardada para la miniatura [url] del perfil vigente (null si esa imagen no es de una pista guardada). */
    fun caratulaGuardada(ctx: Context, url: String): android.graphics.Bitmap? {
        val perfil = perfilVigente
        val clave = perfil + "#" + versionMapa
        var m = mapaMiniaturas
        if (m == null || m.first != clave) {
            m = clave to pistas(ctx, perfil).filter { !it.miniatura.isNullOrBlank() }.associateBy { it.miniatura!! }
            mapaMiniaturas = m
        }
        val p = m.second[url] ?: return null
        return caratula(ctx, perfil, p)
    }

    /** Carátula guardada de la pista, descifrada (null si no hay). */
    fun caratula(ctx: Context, perfil: String, p: Pista): android.graphics.Bitmap? = try {
        val f = archivoCaratula(ctx, perfil, p)
        if (!f.exists()) null else {
            val c = cifradoCtr(Cipher.DECRYPT_MODE, llaveDe(ctx, perfil), nonceCaratula(Base64.decode(p.nonce, Base64.NO_WRAP)), 0)
            val b = c.doFinal(f.readBytes())
            android.graphics.BitmapFactory.decodeByteArray(b, 0, b.size)
        }
    } catch (_: Exception) { null }

    // ---------- reproducción desde el almacén ----------
    fun uriDe(perfil: String, p: Pista): Uri = Uri.Builder().scheme(ESQUEMA).authority(perfil).path("/" + p.archivo).build()

    // ---------- programación ----------
    fun programar(ctx: Context) {
        val wm = WorkManager.getInstance(ctx)
        val restricciones = Constraints.Builder().setRequiredNetworkType(NetworkType.UNMETERED).setRequiresBatteryNotLow(true).setRequiresStorageNotLow(true).build()
        wm.enqueueUniquePeriodicWork("sinconexion_periodico", ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<TrabajoSinConexion>(6, TimeUnit.HOURS).setConstraints(restricciones).build())
        // Una tanda pronto tras abrir la app (si no hay una corriendo): así la música reciente se guarda sin esperar a la periódica
        Thread {
            try {
                val corriendo = wm.getWorkInfosForUniqueWork("sinconexion_pronto").get().any { it.state == androidx.work.WorkInfo.State.RUNNING }
                if (!corriendo) wm.enqueueUniqueWork("sinconexion_pronto", ExistingWorkPolicy.REPLACE,
                    OneTimeWorkRequestBuilder<TrabajoSinConexion>().setConstraints(restricciones).setInitialDelay(1, TimeUnit.MINUTES).build())
            } catch (_: Exception) {}
        }.start()
    }

    class TrabajoSinConexion(ctx: Context, p: WorkerParameters) : Worker(ctx, p) {
        override fun doWork(): Result {
            try { tanda(applicationContext) { isStopped } } catch (e: Exception) { android.util.Log.w("SinConexion", "tanda: $e") }
            return Result.success()
        }
    }
}

/** MediaDataSource de un archivo cifrado AES-CTR (acceso aleatorio): permite decodificar sin dejar texto claro en el disco. */
/** Lee una pista ya completa de la cache de medios (solo cache, sin red) para decodificarla. */
@UnstableApi
class DatosDeCache(private val ctx: Context, private val url: String, private val total: Long) : android.media.MediaDataSource() {
    private var fuente: DataSource? = null
    private var pos = -1L
    override fun getSize(): Long = total
    @Synchronized
    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        if (position >= total) return -1
        if (fuente == null || pos != position) {
            try { fuente?.close() } catch (_: Exception) {}
            fuente = Http.fuenteSoloCache(ctx).also { it.open(DataSpec.Builder().setUri(url).setPosition(position).setLength(total - position).build()) }
            pos = position
        }
        val n = fuente!!.read(buffer, offset, size)
        if (n == C.RESULT_END_OF_INPUT || n <= 0) return -1
        pos += n
        return n
    }
    @Synchronized
    override fun close() { try { fuente?.close() } catch (_: Exception) {}; fuente = null }
}

class DatosCifrados(private val archivo: File, private val llave: ByteArray, private val nonce: ByteArray) : android.media.MediaDataSource() {
    private val raf = RandomAccessFile(archivo, "r")
    override fun getSize(): Long = raf.length()
    @Synchronized
    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        if (position >= raf.length()) return -1
        raf.seek(position)
        val n = raf.read(buffer, offset, size)
        if (n <= 0) return -1
        val c = SinConexion.cifradoCtr(Cipher.DECRYPT_MODE, llave, nonce, position / 16)
        val resto = (position % 16).toInt()
        if (resto != 0) c.update(ByteArray(resto))
        c.update(buffer, offset, n, buffer, offset)
        return n
    }
    override fun close() { raf.close() }
}

/** DataSource que sirve las pistas cifradas del almacén («sinconexion://perfil/archivo») y delega todo lo demás. */
@UnstableApi
class FuenteMixta(private val ctx: Context, private val conCache: DataSource, private val sinCache: DataSource? = null) : DataSource {
    // Las listas HLS (.m3u8) van SIEMPRE por red directa: las de un directo cambian cada pocos segundos y una copia en la caché las dejaría fijas
    private var delegada: DataSource = conCache
    private var raf: RandomAccessFile? = null
    private var cifrado: Cipher? = null
    private var restante = 0L
    private var uriPropia: Uri? = null
    private var propia = false

    override fun addTransferListener(t: TransferListener) { conCache.addTransferListener(t); sinCache?.addTransferListener(t) }

    override fun open(dataSpec: DataSpec): Long {
        if (dataSpec.uri.scheme != SinConexion.ESQUEMA) {
            propia = false
            val esLista = sinCache != null && (dataSpec.uri.path ?: "").endsWith(".m3u8", ignoreCase = true)
            delegada = when {
                dataSpec.uri.scheme == "sopsabr" -> PuenteSabr.fuente(dataSpec.uri)
                esLista -> sinCache!!
                else -> conCache
            }
            return delegada.open(dataSpec)
        }
        propia = true
        val perfil = dataSpec.uri.authority ?: throw java.io.IOException("Perfil ausente")
        val nombre = dataSpec.uri.lastPathSegment ?: throw java.io.IOException("Archivo ausente")
        val p = SinConexion.pistas(ctx, perfil).firstOrNull { it.archivo == nombre } ?: throw java.io.FileNotFoundException("Pista no guardada")
        val f = File(File(File(ctx.filesDir, "sinconexion"), perfil), nombre)
        val r = RandomAccessFile(f, "r")
        raf = r
        val pos = dataSpec.position
        val total = r.length()
        if (pos > total) throw java.io.IOException("Posición fuera de rango")
        r.seek(pos)
        val c = SinConexion.cifradoCtr(Cipher.DECRYPT_MODE, SinConexion.llaveDe(ctx, perfil), Base64.decode(p.nonce, Base64.NO_WRAP), pos / 16)
        if (pos % 16 != 0L) c.update(ByteArray((pos % 16).toInt()))
        cifrado = c
        restante = if (dataSpec.length == C.LENGTH_UNSET.toLong()) total - pos else minOf(dataSpec.length, total - pos)
        uriPropia = dataSpec.uri
        return restante
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (!propia) return delegada.read(buffer, offset, length)
        if (length == 0) return 0
        if (restante == 0L) return C.RESULT_END_OF_INPUT
        val n = raf!!.read(buffer, offset, minOf(length.toLong(), restante).toInt())
        if (n < 0) return C.RESULT_END_OF_INPUT
        cifrado!!.update(buffer, offset, n, buffer, offset)
        restante -= n
        return n
    }

    override fun getUri(): Uri? = if (propia) uriPropia else delegada.uri

    override fun getResponseHeaders(): Map<String, List<String>> = if (propia) emptyMap() else delegada.responseHeaders

    override fun close() {
        if (!propia) { delegada.close(); return }
        try { raf?.close() } finally { raf = null; cifrado = null; uriPropia = null }
    }
}
