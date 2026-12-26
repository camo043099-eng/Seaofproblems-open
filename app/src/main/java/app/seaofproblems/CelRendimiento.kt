package app.seaofproblems

import android.content.Context

/**
 * «Modo rendimiento» para el celular (PRO y AVANZADO, apagado por defecto).
 * Es un ajuste del aparato (vale para todos los perfiles). Cuando está encendido:
 *  - limita la reproducción de video a 1080p por el lado corto (incluidos Shorts), sin limitar las descargas;
 *  - apaga el cristal empañado en vivo, las sombras difuminadas, las animaciones de interfaz, el fondo difuminado de Música,
 *    la iluminación cinematográfica y las vistas previas automáticas en listas;
 *  - decodifica miniaturas ya reducidas (640 px) con un grupo acotado de hilos y reduce los topes de caché de imágenes en RAM.
 * Cuando está apagado, conserva intacto el comportamiento normal.
 */
object CelRendimiento {
    private const val PREFS = "cel_aparato"
    private const val CLAVE = "modo_rendimiento"

    /** Lado corto máximo de video en reproducción cuando el modo rendimiento está activo. */
    const val LADO_MAXIMO = 1080

    /** Lado largo objetivo al decodificar y guardar miniaturas en caché en modo rendimiento. */
    const val LADO_IMAGEN = 640

    /** Tope de la caché LRU de imágenes en modo rendimiento (32 MB). */
    private const val MIN_CACHE_NORMAL = 24L * 1024 * 1024
    private const val MAX_CACHE_NORMAL = 96L * 1024 * 1024
    private const val MIN_CACHE_RENDIMIENTO = 12L * 1024 * 1024
    private const val MAX_CACHE_RENDIMIENTO = 32L * 1024 * 1024

    const val TOPE_ANCLADAS_NORMAL = 30L * 1024 * 1024
    const val TOPE_ANCLADAS_RENDIMIENTO = 12L * 1024 * 1024

    @Volatile
    private var cacheActivo: Boolean? = null

    fun activo(ctx: Context): Boolean {
        if (Tv.esTv(ctx)) return false
        cacheActivo?.let { return it }
        val v = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(CLAVE, false)
        cacheActivo = v
        return v
    }

    fun fijar(ctx: Context, si: Boolean) {
        cacheActivo = si
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(CLAVE, si).apply()
    }

    /** Lado corto de un video (soporta tanto 16:9 como verticales/Shorts). */
    fun ladoDe(ancho: Int, alto: Int): Int =
        if (ancho > 0 && alto > 0) minOf(ancho, alto) else alto.coerceAtLeast(0)

    /** ¿Cabe este formato dentro del techo de calidad del modo rendimiento? */
    fun cabeEnTecho(rendimiento: Boolean, ancho: Int, alto: Int): Boolean =
        !rendimiento || ladoDe(ancho, alto) <= LADO_MAXIMO

    /** Limita una altura efectiva a [LADO_MAXIMO] cuando [rendimiento] está activo; si no, la deja intacta. */
    fun limitarAltura(rendimiento: Boolean, alturaDeseada: Int?): Int? {
        if (!rendimiento) return alturaDeseada
        return if (alturaDeseada == null || alturaDeseada <= 0) LADO_MAXIMO else minOf(alturaDeseada, LADO_MAXIMO)
    }

    /**
     * Tamaño máximo (ancho, alto) para ExoPlayer en modo rendimiento:
     * cuando el techo llega a 1080p, permite hasta 1920×1920 para que tanto 1920×1080 como un Short 1080×1920 quepan,
     * bloqueando 1440p y 2160p en cualquier orientación.
     */
    fun tamanoMaximoVideo(rendimiento: Boolean, alturaTope: Int?): Pair<Int, Int> {
        if (!rendimiento) return Int.MAX_VALUE to (alturaTope ?: Int.MAX_VALUE)
        val tope = limitarAltura(true, alturaTope)!!
        val ladoLargo1080 = LADO_MAXIMO * 16 / 9
        return if (tope >= LADO_MAXIMO) ladoLargo1080 to ladoLargo1080 else ladoLargo1080 to tope
    }

    /** Presupuesto de la caché LRU de imágenes según el tope del proceso y si el modo rendimiento está activo. */
    fun presupuestoCacheBytes(rendimiento: Boolean, maxMemoryBytes: Long): Int {
        val seguro = maxMemoryBytes.coerceAtLeast(MIN_CACHE_RENDIMIENTO)
        return if (rendimiento) {
            (seguro / 10).coerceIn(MIN_CACHE_RENDIMIENTO, MAX_CACHE_RENDIMIENTO).toInt()
        } else {
            (seguro / 6).coerceIn(MIN_CACHE_NORMAL, MAX_CACHE_NORMAL).toInt()
        }
    }

    /** Tope en bytes de las carátulas reducidas ancladas de la portada de Música. */
    fun topeAncladasBytes(rendimiento: Boolean): Long =
        if (rendimiento) TOPE_ANCLADAS_RENDIMIENTO else TOPE_ANCLADAS_NORMAL

    /** Factor `inSampleSize` (potencia de 2) al decodificar miniaturas cuando el modo rendimiento está activo. */
    fun calcularInSampleSize(rendimiento: Boolean, ancho: Int, alto: Int): Int {
        if (!rendimiento || ancho <= 0 || alto <= 0) return 1
        var lado = maxOf(ancho, alto)
        var paso = 1
        while (lado / 2 >= LADO_IMAGEN) {
            lado /= 2
            paso *= 2
        }
        return paso
    }

    fun permitirVistaPrevia(rendimiento: Boolean, ajusteActivo: Boolean): Boolean = !rendimiento && ajusteActivo
    fun permitirIluminacion(rendimiento: Boolean, ajusteActivo: Boolean): Boolean = !rendimiento && ajusteActivo
    fun permitirFondoDifuminado(rendimiento: Boolean): Boolean = !rendimiento
    fun permitirAnimaciones(rendimiento: Boolean): Boolean = !rendimiento
}
