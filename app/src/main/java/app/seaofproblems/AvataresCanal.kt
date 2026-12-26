package app.seaofproblems

import android.content.Context
import android.os.Handler
import android.os.Looper
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Avatares de canal para las tarjetas del feed: resuelve la foto del canal en paralelo (ChannelInfo)
 * y la recuerda de forma persistente en SharedPreferences ("avatares_canal").
 */
object AvataresCanal {
    // Hilos de fondo: la red de las fotos nunca compite con el pintado ni con la reproducción
    private val pool = Executors.newFixedThreadPool(4) { r ->
        Thread({ android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND); r.run() }, "avatares-canal")
    }
    private val fallidos = ConcurrentHashMap<String, Long>()   // clave -> cuándo falló; no se reintenta en 10 min (antes, en cada repintado)
    private const val ESPERA_TRAS_FALLO_MS = 10 * 60_000L
    private fun enEspera(clave: String): Boolean {
        val t = fallidos[clave] ?: return false
        if (System.currentTimeMillis() - t < ESPERA_TRAS_FALLO_MS) return true
        fallidos.remove(clave); return false
    }
    private val ui by lazy { Handler(Looper.getMainLooper()) }
    private val enVuelo = HashSet<String>()
    private val avisos = HashMap<String, MutableList<() -> Unit>>()   // quién espera cada canal en vuelo
    private val cacheLetras = ConcurrentHashMap<String, android.graphics.Bitmap>()

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences("avatares_canal", Context.MODE_PRIVATE)

    /** Normaliza URLs relativas (@canal, /@canal, /channel/..., UC...) a URLs completas que NewPipeExtractor acepta. */
    fun normalizarUrlCanal(canalUrl: String): String {
        val trimmed = canalUrl.trim()
        if (trimmed.isBlank()) return ""
        if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
            return trimmed
        }
        if (trimmed.startsWith("@")) {
            return "https://www.youtube.com/$trimmed"
        }
        if (trimmed.startsWith("/@")) {
            return "https://www.youtube.com$trimmed"
        }
        if (trimmed.startsWith("/channel/") || trimmed.startsWith("/c/") || trimmed.startsWith("/user/")) {
            return "https://www.youtube.com$trimmed"
        }
        if (trimmed.startsWith("channel/") || trimmed.startsWith("c/") || trimmed.startsWith("user/")) {
            return "https://www.youtube.com/$trimmed"
        }
        if (trimmed.startsWith("UC") && trimmed.length >= 20) {
            return "https://www.youtube.com/channel/$trimmed"
        }
        return if (trimmed.startsWith("/")) "https://www.youtube.com$trimmed" else "https://www.youtube.com/@$trimmed"
    }

    /** Genera un avatar circular elegante con la letra inicial para cuando la foto aún no está disponible. */
    fun avatarInicial(ctx: Context, nombre: String): android.graphics.Bitmap {
        val clave = nombre.trim().trimStart('@').take(20)
        return cacheLetras.getOrPut(clave) {
            val d = ctx.resources.displayMetrics.density
            val px = (36 * d).toInt().coerceAtLeast(36)
            val bmp = android.graphics.Bitmap.createBitmap(px, px, android.graphics.Bitmap.Config.ARGB_8888)
            val canvas = android.graphics.Canvas(bmp)
            val paleta = Edicion.AVATARES_CANAL   // tonos de la paleta de SOP (regla 3: nada de colores prestados)
            val color = paleta[Math.abs(clave.hashCode()) % paleta.size]
            val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                this.color = color
                style = android.graphics.Paint.Style.FILL
            }
            val radio = px / 2f
            canvas.drawCircle(radio, radio, radio, paint)

            val letra = clave.firstOrNull { it.isLetterOrDigit() }?.uppercaseChar()?.toString() ?: ""
            if (letra.isNotEmpty()) {
                val textPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                    this.color = android.graphics.Color.WHITE
                    textSize = px * 0.48f
                    typeface = android.graphics.Typeface.DEFAULT_BOLD
                    textAlign = android.graphics.Paint.Align.CENTER
                }
                val fontMetrics = textPaint.fontMetrics
                val baseline = radio - (fontMetrics.ascent + fontMetrics.descent) / 2f
                canvas.drawText(letra, radio, baseline, textPaint)
            }
            bmp
        }
    }

    /** Devuelve el avatar ya guardado en disco, o null si aún no se conoce. */
    fun cached(ctx: Context, canalUrl: String): String? {
        val p = prefs(ctx)
        val direct = p.getString(canalUrl, null)?.takeIf { it.isNotBlank() }
        if (direct != null) return direct
        val norm = normalizarUrlCanal(canalUrl)
        if (norm != canalUrl) {
            return p.getString(norm, null)?.takeIf { it.isNotBlank() }
        }
        return null
    }

    /** Guarda manualmente un avatar conocido. */
    fun recordar(ctx: Context, canalUrl: String, avatarUrl: String) {
        if (canalUrl.isNotBlank() && avatarUrl.isNotBlank()) {
            val norm = normalizarUrlCanal(canalUrl)
            val editor = prefs(ctx).edit().putString(canalUrl, avatarUrl)
            if (norm != canalUrl) editor.putString(norm, avatarUrl)
            editor.apply()
        }
    }

    private fun claveNombre(canal: String) = "canal:" + canal.trim().lowercase()

    /**
     * Para videos que llegan con el nombre del canal pero sin su URL (los «relacionados» del Inicio):
     * la foto se pide una sola vez por canal, a través de un video suyo, y se recuerda por nombre.
     */
    fun obtenerPorVideo(ctx: Context, canal: String, videoUrl: String, alLlegar: (() -> Unit)? = null): String? {
        if (canal.isBlank() || videoUrl.isBlank()) return null
        val clave = claveNombre(canal)
        prefs(ctx).getString(clave, null)?.takeIf { it.isNotBlank() }?.let { return it }
        if (enEspera(clave)) return null
        synchronized(this) {
            if (alLlegar != null && (avisos[clave]?.size ?: 0) < 4) avisos.getOrPut(clave) { ArrayList() }.add(alLlegar)
            if (clave in enVuelo) return null
            enVuelo.add(clave)
        }
        val app = ctx.applicationContext
        pool.execute {
            var url: String? = null
            var canalUrl: String? = null
            try {
                val info = org.schabi.newpipe.extractor.stream.StreamInfo.getInfo(Sitios.servicioDe(videoUrl), videoUrl)
                val av = info.uploaderAvatars
                url = (av.filter { it.height >= 72 }.minByOrNull { it.height } ?: av.maxByOrNull { it.height })?.url
                canalUrl = info.uploaderUrl?.takeIf { it.isNotBlank() }
            } catch (e: Throwable) {
                android.util.Log.w("AvataresCanal", "FALLO avatar por video '$canal' ($videoUrl): ${e.javaClass.simpleName} ${e.message}")
            }
            val esperando = synchronized(this) { enVuelo.remove(clave); avisos.remove(clave) ?: emptyList<() -> Unit>() }
            if (url.isNullOrBlank()) fallidos[clave] = System.currentTimeMillis()
            if (!url.isNullOrBlank()) {
                val ed = prefs(app).edit().putString(clave, url)
                if (canalUrl != null) ed.putString(canalUrl, url)
                ed.apply()
                if (esperando.isNotEmpty()) ui.post { esperando.forEach { it() } }
            }
        }
        return null
    }

    /** Devuelve el avatar ya conocido; si no se conoce, lo pide en segundo plano y llama [alLlegar] en el hilo principal al tenerlo. */
    fun obtener(ctx: Context, canalUrl: String, alLlegar: (() -> Unit)? = null): String? {
        val ya = cached(ctx, canalUrl)
        if (ya != null) return ya

        val norm = normalizarUrlCanal(canalUrl)
        if (norm.isBlank() || enEspera(norm)) return null

        synchronized(this) {
            if (norm in enVuelo || canalUrl in enVuelo) {
                if (alLlegar != null) if ((avisos[norm]?.size ?: 0) < 4) avisos.getOrPut(norm) { ArrayList() }.add(alLlegar)   // no se pierde el aviso del segundo que pregunta
                return null
            }
            if (alLlegar != null) avisos.getOrPut(norm) { ArrayList() }.add(alLlegar)
            enVuelo.add(norm)
            enVuelo.add(canalUrl)
        }
        val app = ctx.applicationContext
        pool.execute {
            var url: String? = null
            try {
                val servicio = Sitios.servicioDe(norm)
                val info = org.schabi.newpipe.extractor.channel.ChannelInfo.getInfo(servicio, norm)
                url = info.avatars?.maxByOrNull { it.height }?.url
            } catch (e: Throwable) {
                android.util.Log.w("AvataresCanal", "FALLO avatar '$norm' ($canalUrl): ${e.javaClass.simpleName} ${e.message}")
            }
            val esperando = synchronized(this) {
                enVuelo.remove(norm)
                enVuelo.remove(canalUrl)
                avisos.remove(norm) ?: emptyList<() -> Unit>()
            }
            if (url.isNullOrBlank()) fallidos[norm] = System.currentTimeMillis()
            if (!url.isNullOrBlank()) {
                val ed = prefs(app).edit().putString(canalUrl, url)
                if (norm != canalUrl) ed.putString(norm, url)
                ed.apply()
                // un solo repintado aunque muchas tarjetas del mismo canal esperaran
                if (esperando.isNotEmpty()) ui.post { esperando.distinct().forEach { it() } }
            }
        }
        return null
    }
}
