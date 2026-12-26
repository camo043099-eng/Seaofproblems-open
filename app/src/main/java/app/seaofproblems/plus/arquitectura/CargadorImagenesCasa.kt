package app.seaofproblems.plus.arquitectura

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.util.LruCache
import android.widget.ImageView
import okhttp3.Cache
import okhttp3.Call
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.WeakHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Rol visual de una imagen para decodificar exactamente al tamaño mostrado. */
enum class RolImagen {
    AVATAR,
    MINI,
    FILA,
    TARJETA,
    NOTIFICACION,
    CABECERA,
    PORTADA
}

/** Utilidades puras de escalado, claves estables e higiene de portadas (probables en JVM). */
object EscaleraImagenes {
    fun ladoObjetivoPx(rol: RolImagen, presupuesto: PresupuestoVisual): Int {
        val base = when (rol) {
            RolImagen.AVATAR, RolImagen.MINI -> 160
            RolImagen.FILA -> if (presupuesto.nivel == NivelRendimiento.AHORRO) 360 else 480
            RolImagen.TARJETA -> if (presupuesto.nivel == NivelRendimiento.AHORRO) 480 else 544
            RolImagen.NOTIFICACION -> 512
            RolImagen.CABECERA -> 720
            RolImagen.PORTADA -> 1080
        }
        return minOf(base, presupuesto.ladoMaxImagenPx)
    }

    /** Calcula `inSampleSize` en potencia de 2 SIEMPRE (también en gama alta) para evitar decodificar HD en tarjetas pequeñas. */
    fun calcularInSampleSize(ancho: Int, alto: Int, ladoObjetivoPx: Int): Int {
        if (ancho <= 0 || alto <= 0) return 1
        val meta = ladoObjetivoPx.coerceAtLeast(64)
        var lado = maxOf(ancho, alto)
        var paso = 1
        while (lado / 2 >= meta) {
            lado /= 2
            paso *= 2
        }
        return paso
    }

    /** Descarta marcadores vacíos tipo `120×90` de portadas inexistentes. */
    fun esMarcadorNoExiste(ancho: Int, alto: Int): Boolean =
        ancho in 1..120 && alto in 1..90

    /**
     * Bloquea URIs `albumart` agrupadas por carpeta del índice del sistema, evitando que una pista
     * sin portada herede por error la carátula de otra canción de la misma carpeta.
     */
    fun esUriAlbumArtCarpeta(uri: String?): Boolean {
        val u = uri?.trim()?.lowercase().orEmpty()
        return u.startsWith("content://media/") && u.contains("/audio/albumart")
    }

    /** Genera claves únicas con ocurrencia para listas con elementos repetidos. */
    fun clavesConOcurrencia(ids: List<String>): List<String> {
        val conteo = HashMap<String, Int>()
        return ids.map { id ->
            val n = conteo[id] ?: 0
            conteo[id] = n + 1
            "${id.length}:$id#$n"
        }
    }
}

/**
 * Caché negativa acotada de respuestas HTTP 404 para no reintentar ni dormir hilos
 * por miniaturas de alta resolución inexistentes. Los errores temporales de red NO se guardan.
 */
class CacheNegativa404(private val capacidad: Int = 256) {
    private val mapa = object : LinkedHashMap<String, Boolean>(capacidad, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>?): Boolean =
            size > capacidad
    }

    @Synchronized
    fun registrar(url: String) {
        if (url.isNotBlank()) mapa[url] = true
    }

    @Synchronized
    fun contiene(url: String): Boolean = mapa[url] != null

    @Synchronized
    fun tamano(): Int = mapa.size

    @Synchronized
    fun limpiar() {
        mapa.clear()
    }
}

/**
 * Cargador de imágenes limpio de SOP Open:
 *  - Pool de red aislado (`Dispatcher` propio) + caché en disco OkHttp (64 MB en `cacheDir/sop_plus_img_http`).
 *  - Pool acotado de decodificación con `THREAD_PRIORITY_BACKGROUND` (adiós hilos ilimitados).
 *  - `inJustDecodeBounds` + `inSampleSize` siempre y `RGB_565` en miniaturas opacas bajo `EQUILIBRADO`/`AHORRO`.
 *  - Cancelación de peticiones en vuelo al reciclar vistas y recorte gradual en `onTrimMemory`.
 */
class CargadorImagenesCasa(
    context: Context,
    private val monitor: MonitorRendimiento,
    baseCliente: OkHttpClient? = null
) {
    private val appCtx = context.applicationContext
    private val ui = Handler(Looper.getMainLooper())
    private val cache404 = CacheNegativa404(256)
    private val tokensVista = WeakHashMap<ImageView, String>()
    private val llamadasEnVuelo = HashMap<String, Call>()

    private val presInicial get() = monitor.presupuestoActual

    private val cacheRam = object : LruCache<String, Bitmap>(presInicial.topeCacheImagenesBytes) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    private val dispatcherImg = Dispatcher(
        Executors.newFixedThreadPool(presInicial.hilosImagen.coerceIn(2, 4)) { r ->
            Thread({
                Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
                r.run()
            }, "sop-plus-img-net").apply { isDaemon = true }
        }
    ).apply {
        maxRequests = presInicial.maxPeticionesImagen
        maxRequestsPerHost = presInicial.maxPeticionesPorHost
    }

    private val poolDisco = Executors.newFixedThreadPool(presInicial.hilosImagen.coerceIn(2, 4)) { r ->
        Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            r.run()
        }, "sop-plus-img-io").apply { isDaemon = true }
    }

    private val clienteImg: OkHttpClient by lazy {
        val dirCache = File(appCtx.cacheDir, "sop_plus_img_http").apply { mkdirs() }
        val base = baseCliente ?: OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .callTimeout(20, TimeUnit.SECONDS)
            .build()
        base.newBuilder()
            .dispatcher(dispatcherImg)
            .cache(Cache(dirCache, 64L * 1024L * 1024L))
            .build()
    }

    fun aplicarPresupuesto(p: PresupuestoVisual) {
        cacheRam.resize(p.topeCacheImagenesBytes)
        dispatcherImg.maxRequests = p.maxPeticionesImagen
        dispatcherImg.maxRequestsPerHost = p.maxPeticionesPorHost
    }

    fun recortarMemoria(trimLevel: Int) {
        val pct = PoliticaRendimiento.porcentajeRetencionTrim(trimLevel)
        if (pct == 0) {
            cacheRam.evictAll()
            return
        }
        val tope = (cacheRam.maxSize().toLong() * pct / 100L).toInt().coerceAtLeast(0)
        cacheRam.trimToSize(tope)
    }

    fun cancelar(iv: ImageView) {
        val previa = synchronized(tokensVista) { tokensVista.remove(iv) } ?: return
        synchronized(llamadasEnVuelo) {
            if (tokensVista.values.none { it == previa }) {
                llamadasEnVuelo.remove(previa)?.cancel()
            }
        }
    }

    fun cargar(
        iv: ImageView,
        uriStr: String?,
        rol: RolImagen,
        opaca: Boolean = true,
        alCargar: ((Bitmap?) -> Unit)? = null
    ) {
        cancelar(iv)
        if (uriStr.isNullOrBlank() || EscaleraImagenes.esUriAlbumArtCarpeta(uriStr)) {
            iv.setImageBitmap(null)
            alCargar?.invoke(null)
            return
        }
        val pres = monitor.presupuestoActual
        val lado = EscaleraImagenes.ladoObjetivoPx(rol, pres)
        val clave = "$uriStr|$lado|${if (opaca && pres.usarRgb565) "565" else "8888"}"
        synchronized(tokensVista) { tokensVista[iv] = clave }

        cacheRam.get(clave)?.let { listo ->
            iv.setImageBitmap(listo)
            alCargar?.invoke(listo)
            return
        }

        iv.setImageBitmap(null)
        val esRemota = uriStr.startsWith("http://") || uriStr.startsWith("https://")
        if (esRemota && cache404.contiene(uriStr)) {
            alCargar?.invoke(null)
            return
        }

        val config = if (opaca && pres.usarRgb565) Bitmap.Config.RGB_565 else Bitmap.Config.ARGB_8888
        poolDisco.execute {
            val bmp = try {
                if (esRemota) descargarYDecodificar(uriStr, clave, lado, config)
                else leerLocalYDecodificar(uriStr, lado, config)
            } catch (_: Throwable) {
                null
            }
            if (bmp != null) cacheRam.put(clave, bmp)
            ui.post {
                val actual = synchronized(tokensVista) { tokensVista[iv] }
                if (actual == clave) {
                    if (bmp != null) iv.setImageBitmap(bmp)
                    alCargar?.invoke(bmp)
                }
            }
        }
    }

    private fun leerLocalYDecodificar(uriStr: String, lado: Int, config: Bitmap.Config): Bitmap? {
        val path = if (uriStr.startsWith("file://")) Uri.parse(uriStr).path else uriStr
        if (path.isNullOrBlank()) return null
        val f = File(path)
        if (!f.isFile) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val sample = EscaleraImagenes.calcularInSampleSize(bounds.outWidth, bounds.outHeight, lado)
        return BitmapFactory.decodeFile(
            f.absolutePath,
            BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = config
            }
        )
    }

    private fun descargarYDecodificar(url: String, clave: String, lado: Int, config: Bitmap.Config): Bitmap? {
        val call = clienteImg.newCall(Request.Builder().url(url).build())
        synchronized(llamadasEnVuelo) { llamadasEnVuelo[clave] = call }
        return try {
            call.execute().use { resp ->
                if (resp.code == 404) {
                    cache404.registrar(url)
                    return null
                }
                if (!resp.isSuccessful) return null
                val bytes = resp.body?.bytes() ?: return null
                if (bytes.isEmpty() || bytes.size > 6_000_000) return null
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
                if (EscaleraImagenes.esMarcadorNoExiste(bounds.outWidth, bounds.outHeight)) {
                    cache404.registrar(url)
                    return null
                }
                val sample = EscaleraImagenes.calcularInSampleSize(bounds.outWidth, bounds.outHeight, lado)
                BitmapFactory.decodeByteArray(
                    bytes,
                    0,
                    bytes.size,
                    BitmapFactory.Options().apply {
                        inSampleSize = sample
                        inPreferredConfig = config
                    }
                )
            }
        } finally {
            synchronized(llamadasEnVuelo) { llamadasEnVuelo.remove(clave) }
        }
    }

    fun liberar() {
        synchronized(llamadasEnVuelo) {
            llamadasEnVuelo.values.forEach { it.cancel() }
            llamadasEnVuelo.clear()
        }
        synchronized(tokensVista) { tokensVista.clear() }
        cacheRam.evictAll()
        cache404.limpiar()
        poolDisco.shutdownNow()
        dispatcherImg.executorService.shutdownNow()
    }
}
