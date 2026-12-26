package app.seaofproblems.data

import android.content.Context
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import java.io.File
import java.net.Inet6Address
import java.util.concurrent.TimeUnit
import okhttp3.ConnectionPool
import okhttp3.Dns
import okhttp3.OkHttpClient

// UN solo cliente para toda la app: extractor, imágenes, SponsorBlock y los reproductores
@UnstableApi
object Http {
    val cliente: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .dns(object : Dns {
                override fun lookup(hostname: String) = Dns.SYSTEM.lookup(hostname).sortedBy { it is Inet6Address }
            })
            .addInterceptor { chain ->
                val req = chain.request()
                val uaLab = app.seaofproblems.LabRutasClientes.uaMediosActual
                if (!uaLab.isNullOrBlank() && req.url.host.endsWith(".googlevideo.com")) {
                    chain.proceed(req.newBuilder().header("User-Agent", uaLab).build())
                } else {
                    chain.proceed(req)
                }
            }
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(20, TimeUnit.SECONDS)
            .callTimeout(35, TimeUnit.SECONDS)
            .connectionPool(ConnectionPool(10, 5, TimeUnit.MINUTES))
            .build()
    }

    // Reproductores sobre el mismo cliente (conexiones reutilizables); DefaultDataSource conserva data:, file:, etc.
    @Volatile
    private var cacheMedios: SimpleCache? = null

    // UNA sola instancia de SimpleCache (LRU 512 MB) compartida por todos los reproductores
    @Synchronized
    private fun cache(context: Context): SimpleCache =
        cacheMedios ?: SimpleCache(
            File(context.applicationContext.cacheDir, "medios"),
            LeastRecentlyUsedCacheEvictor(512L * 1024 * 1024),
            StandaloneDatabaseProvider(context.applicationContext)
        ).also { cacheMedios = it }

    // Reproductores sobre el mismo cliente (conexiones reutilizables); DefaultDataSource conserva data:, file:, etc.
    fun fabricaMedios(context: Context, resolutor: ((android.net.Uri) -> android.net.Uri)? = null): DefaultMediaSourceFactory {
        // E-038: la red va envuelta en FuenteRenovable (una dirección de la TV que caduca a mitad se cambia sin parar)
        val okhttp = OkHttpDataSource.Factory(cliente).setUserAgent("ExoPlayerLib/1.10.1")
        val red = DefaultDataSource.Factory(
            context,
            androidx.media3.datasource.DataSource.Factory { FuenteRenovable(okhttp.createDataSource()) }
        )
        val conCache = CacheDataSource.Factory()
            .setCache(cache(context))
            .setUpstreamDataSourceFactory(red)
            .setFlags(CacheDataSource.FLAG_BLOCK_ON_CACHE or CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
        val appCtx = context.applicationContext
        // Parte 23: «sinconexion://» se sirve descifrando el almacén; todo lo demás sigue por la caché/red de siempre
        val mixta = androidx.media3.datasource.DataSource.Factory { app.seaofproblems.FuenteMixta(appCtx, conCache.createDataSource(), red.createDataSource()) }
        // Con [resolutor] (el carro), los marcadores se vuelven la dirección real del audio justo al abrirse
        val fuente = if (resolutor == null) mixta else androidx.media3.datasource.ResolvingDataSource.Factory(mixta) { spec -> spec.withUri(resolutor(spec.uri)) }
        return DefaultMediaSourceFactory(fuente)
    }

    /** Caché de medios compartida (la misma que usan los reproductores): «Lo que suena, se queda» lee de ella lo ya cargado. */
    fun cacheDe(context: Context): SimpleCache = cache(context)

    /** Fuente que solo lee de la caché (sin red): falla si falta un tramo. */
    fun fuenteSoloCache(context: Context): androidx.media3.datasource.DataSource =
        CacheDataSource.Factory().setCache(cache(context)).setUpstreamDataSourceFactory(null).createDataSource()

    /** Fuente con red que escribe en la caché (para completar una canción mientras suena, por tramos cortos). */
    fun fuenteConRed(context: Context): CacheDataSource {
        val red = DefaultDataSource.Factory(context, OkHttpDataSource.Factory(cliente).setUserAgent("ExoPlayerLib/1.10.1"))
        return CacheDataSource.Factory().setCache(cache(context)).setUpstreamDataSourceFactory(red).createDataSource()
    }

    /** Pieza 7: nivel de buffer elegido por el perfil activo (0 = Bajo, 1 = Medio, 2 = Máximo). Medio es el comportamiento de siempre. */
    @Volatile var nivelBuffer: Int = 1

    // ---------- Memoria del búfer (cacería del OOM al reproducir) ----------
    // El búfer de medios vive en el heap de Java (bloques de 64 KB con new byte[]), y el tope de la librería con video es de
    // 144 MB: más que TODO el heap de la app en algunas TV (128 MB) y más de la mitad en teléfonos de 256 MB. Con red rápida y
    // video de alto bitrate (4K), el búfer, los 30 s hacia atrás y la prioridad del tiempo sobre el tamaño llenaban el heap y la
    // app caía (OutOfMemoryError en MediaCodec.getOutputBuffer, un pedido de 64 bytes con el heap lleno). Ahora el tope de bytes
    // sale del heap real; la calidad no se toca: con bitrate alto, el búfer simplemente cubre menos segundos.
    /** Heap máximo de la app (el «growth limit» de los reportes: 128 MB en la TV, 256 MB en el POCO y el Motorola). */
    val heapApp: Long get() = Runtime.getRuntime().maxMemory()
    /** Con heap holgado (384 MB o más) se mantienen el búfer hacia atrás y la prioridad del tiempo de siempre. */
    private val heapHolgado: Boolean get() = heapApp >= (384L shl 20)
    /** Bytes del búfer: una fracción del heap, entre 12 MB y el tope de la librería (144 MB). */
    private fun bytesBufer(fraccion: Double): Int = (heapApp * fraccion).toLong().coerceIn(12L shl 20, 144L shl 20).toInt()

    private fun cargaDe(nivel: Int): DefaultLoadControl {
        val holgado = heapHolgado
        // Heap justo: sin búfer hacia atrás (contaría dentro del tope y podría no dejar cargar hacia delante; el retroceso lo
        // sirve la caché de medios en disco) y sin pasar del tope por tiempo
        fun control(min: Int, max: Int, arranque: Int, trasCorte: Int, prioridadTiempo: Boolean, atrasMs: Int) =
            DefaultLoadControl.Builder()
                .setBufferDurationsMs(min, max, arranque, trasCorte)
                .setTargetBufferBytes(bytesBufer(0.30))
                .setPrioritizeTimeOverSizeThresholds(prioridadTiempo && holgado)
                .setBackBuffer(if (holgado) atrasMs else 0, true)
                .build()
        return when (nivel) {
            // Bajo: arranca antes, guarda menos
            0 -> control(5_000, 20_000, 500, 1_500, true, 10_000)
            // Máximo: mucha más resistencia a cortes; sin priorizar el tiempo sobre el tamaño para no comerse la memoria con video grande
            2 -> control(60_000, 150_000, 2_500, 5_000, false, 30_000)
            // Medio: arranque rápido, buffers cortos al inicio, 50 s máx., 30 s hacia atrás (el de la 2.1)
            else -> control(15_000, 50_000, 1_000, 2_500, true, 30_000)
        }
    }

    /** Control de carga del nivel elegido por el perfil. Se lee al crear el reproductor, así que un cambio de ajuste se nota al reabrir la app. */
    fun controlCarga(): DefaultLoadControl = cargaDe(nivelBuffer.coerceIn(0, 2))

    /** Vista previa en vivo del feed: un video mudo en bucle; le basta un búfer corto y no debe competir con el reproductor. */
    fun controlCargaPrevia(): DefaultLoadControl = DefaultLoadControl.Builder()
        .setBufferDurationsMs(2_500, 15_000, 500, 1_000)
        .setTargetBufferBytes((heapApp * 0.08).toLong().coerceIn(8L shl 20, 24L shl 20).toInt())
        .setPrioritizeTimeOverSizeThresholds(false)
        .setBackBuffer(0, false)
        .build()
}
