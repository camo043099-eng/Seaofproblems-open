package app.seaofproblems

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.WorkManager
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Campanita de novedades, 100 % local (sin servidor ni servicios de mensajería).
 *
 *  · Detección: en la misma pasada periódica de segundo plano que la sincronización ([TrabajoSync]) y al abrir la app,
 *    por cada canal seguido se pide su hilo oficial de novedades (RSS por canal, ~0,5 s) y se compara su video más
 *    reciente con la marca de ese canal; lo que sea más nuevo entra en la bandeja.
 *  · La primera pasada de cada canal solo fija su marca: nunca se avisa del pasado.
 *  · Costo cuidado: se revisan por tandas rotando entre pasadas (cursor persistente).
 *  · Lo silenciado (por canal) ni se avisa ni se cuenta; el interruptor general apaga todo.
 *  · Aviso del sistema: una notificación-resumen, solo si el permiso lo permite; la campanita funciona igual sin él.
 */
object Novedades {
    private const val CANAL = "NovedadesCanales"
    private const val TANDA = 40            // canales por pasada
    private const val MAX_BANDEJA = 100
    private const val MAX_VISTOS = 500      // ids ya avisados que se recuerdan para no repetirlos jamás
    private const val GRUPO = "novedades_canales"
    private const val ENTRE_PASADAS_MS = 20 * 60_000L   // al abrir la app no se repite antes de 20 min

    private val candado = Any()

    private val http: OkHttpClient by lazy {
        OkHttpClient.Builder().callTimeout(4, TimeUnit.SECONDS).connectTimeout(3, TimeUnit.SECONDS).build()
    }

    private fun prefsDe(ctx: Context, base: String, perfil: String) =
        ctx.getSharedPreferences(if (perfil == "principal") base else "${base}_$perfil", Context.MODE_PRIVATE)

    fun activadas(ctx: Context, perfil: String) = prefsDe(ctx, "ajustes", perfil).getBoolean("notif_novedades", true)
    fun fijarActivadas(ctx: Context, perfil: String, v: Boolean) { prefsDe(ctx, "ajustes", perfil).edit().putBoolean("notif_novedades", v).apply() }

    // ---------------------------------------------------------------- silenciar por canal
    private fun silenciados(ctx: Context, perfil: String): Set<String> =
        prefsDe(ctx, "novedades", perfil).getStringSet("silenciados", emptySet()) ?: emptySet()

    fun silenciado(ctx: Context, perfil: String, canalUrl: String) = canalUrl in silenciados(ctx, perfil)

    /** Alterna el silencio del canal; devuelve true si queda silenciado. Al volver a recibir, se parte de cero (sin inundar con lo publicado mientras tanto). */
    fun alternarSilencio(ctx: Context, perfil: String, canalUrl: String): Boolean = synchronized(candado) {
        val p = prefsDe(ctx, "novedades", perfil)
        val nuevo = silenciados(ctx, perfil).toMutableSet()
        val ahoraSilenciado = nuevo.add(canalUrl).also { if (!it) nuevo.remove(canalUrl) }
        p.edit().putStringSet("silenciados", nuevo).apply()
        prefsDe(ctx, "novedades_marcas", perfil).edit().remove(canalUrl).apply()
        ahoraSilenciado
    }

    // ---------------------------------------------------------------- bandeja
    class Aviso(val id: String, val titulo: String, val canal: String, val canalUrl: String, val avatar: String?, val miniatura: String, val url: String, val ts: Long, val leida: Boolean)

    private fun leerBandeja(ctx: Context, perfil: String): List<Aviso> = try {
        val a = JSONArray(prefsDe(ctx, "novedades", perfil).getString("bandeja", "[]"))
        (0 until a.length()).map { a.getJSONObject(it) }.map { o ->
            Aviso(o.optString("id"), o.optString("t"), o.optString("c"), o.optString("cu"), o.optString("a").takeIf { it.isNotBlank() },
                o.optString("m"), o.optString("u"), o.optLong("ts"), o.optBoolean("l"))
        }
    } catch (_: Exception) { emptyList() }

    private fun guardarBandeja(ctx: Context, perfil: String, l: List<Aviso>) {
        val a = JSONArray()
        for (x in l.take(MAX_BANDEJA)) a.put(JSONObject().put("id", x.id).put("t", x.titulo).put("c", x.canal).put("cu", x.canalUrl)
            .put("a", x.avatar ?: "").put("m", x.miniatura).put("u", x.url).put("ts", x.ts).put("l", x.leida))
        prefsDe(ctx, "novedades", perfil).edit().putString("bandeja", a.toString()).commit()
    }

    /** Lo que muestra la pantalla: sin los canales silenciados, y vacío si el interruptor general está apagado. */
    fun bandeja(ctx: Context, perfil: String): List<Aviso> {
        if (!activadas(ctx, perfil)) return emptyList()
        val sil = silenciados(ctx, perfil)
        return leerBandeja(ctx, perfil).filter { it.canalUrl !in sil }
    }

    fun noLeidas(ctx: Context, perfil: String): Int = bandeja(ctx, perfil).count { !it.leida }

    fun marcarLeidas(ctx: Context, perfil: String) {
        synchronized(candado) {
            val l = leerBandeja(ctx, perfil)
            if (l.none { !it.leida }) return
            guardarBandeja(ctx, perfil, l.map { Aviso(it.id, it.titulo, it.canal, it.canalUrl, it.avatar, it.miniatura, it.url, it.ts, true) })
        }
    }

    // ---------------------------------------------------------------- ya avisados (nunca repetir)
    // La marca por canal no basta: si se pierde (limpieza, silencio, bandeja podada a 100) un video viejo
    // podría volver a entrar y avisar. Este registro de ids ya vistos/avisados lo impide aunque la marca caiga.
    private fun leerVistos(ctx: Context, perfil: String): LinkedHashSet<String> = try {
        val a = JSONArray(prefsDe(ctx, "novedades", perfil).getString("vistos", "[]"))
        LinkedHashSet((0 until a.length()).map { a.getString(it) }.filter { it.isNotBlank() })
    } catch (_: Exception) { LinkedHashSet() }

    private fun guardarVistos(ctx: Context, perfil: String, vistos: LinkedHashSet<String>) {
        val a = JSONArray()
        for (id in vistos.toList().takeLast(MAX_VISTOS)) a.put(id)
        // commit (no apply): si el proceso muere tras avisar, el registro ya está en disco y no se repite.
        prefsDe(ctx, "novedades", perfil).edit().putString("vistos", a.toString()).commit()
    }

    // ---------------------------------------------------------------- detección
    private class Entrada(val id: String, val titulo: String, val autor: String, val ts: Long)

    private fun canalesDe(ctx: Context, perfil: String): List<Triple<String, String, String?>> = try {
        val a = JSONArray(prefsDe(ctx, "canales_seguidos", perfil).getString("lista", null) ?: "[]")
        (0 until a.length()).map { a.getJSONObject(it) }
            .map { Triple(it.optString("url", ""), it.optString("nombre", ""), it.optString("avatar", "").takeIf { s -> s.isNotBlank() }) }
            .filter { it.first.isNotBlank() }
    } catch (_: Exception) { emptyList() }

    private fun fechaMs(s: String): Long = try { java.time.OffsetDateTime.parse(s).toInstant().toEpochMilli() } catch (_: Exception) { 0L }

    /** Hilo oficial de novedades del canal (los más recientes primero); null si no respondió. */
    private fun hilo(canalId: String): List<Entrada>? = try {
        val req = Request.Builder().url("https://www.youtube.com/feeds/videos.xml?channel_id=$canalId")
            .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64)").build()
        val xml = http.newCall(req).execute().use { r -> if (r.isSuccessful) r.body?.string() else null }
        if (xml == null) null else {
            val p = android.util.Xml.newPullParser(); p.setInput(java.io.StringReader(xml))
            val out = ArrayList<Entrada>()
            var dentro = false; var id = ""; var t = ""; var au = ""; var f = ""
            var ev = p.eventType
            while (ev != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
                if (ev == org.xmlpull.v1.XmlPullParser.START_TAG) {
                    if (p.name == "entry") { dentro = true; id = ""; t = ""; au = ""; f = "" }
                    else if (dentro) when (p.name) {
                        "videoId" -> id = p.nextText(); "title" -> t = p.nextText()
                        "name" -> if (au.isEmpty()) au = p.nextText(); "published" -> f = p.nextText()
                    }
                } else if (ev == org.xmlpull.v1.XmlPullParser.END_TAG && p.name == "entry") {
                    dentro = false
                    val ts = fechaMs(f)
                    if (id.length == 11 && ts > 0) out.add(Entrada(id, t, au, ts))
                }
                ev = p.next()
            }
            out
        }
    } catch (_: Exception) { null }

    /** Revisa una tanda de canales de un perfil; devuelve SOLO los avisos nuevos de esta pasada (nunca viejos). */
    private fun revisar(ctx: Context, perfil: String): List<Aviso> {
        if (!activadas(ctx, perfil)) return emptyList()
        val canales = canalesDe(ctx, perfil)
        if (canales.isEmpty()) return emptyList()
        val marcas = prefsDe(ctx, "novedades_marcas", perfil)
        val estado = prefsDe(ctx, "novedades", perfil)
        val sil = silenciados(ctx, perfil)
        val inicio = estado.getInt("cursor", 0).let { if (it >= canales.size) 0 else it }
        val tanda = (0 until minOf(TANDA, canales.size)).map { canales[(inicio + it) % canales.size] }
        estado.edit().putInt("cursor", (inicio + tanda.size) % canales.size).apply()
        val bandeja = leerBandeja(ctx, perfil).toMutableList()
        val vistos = leerVistos(ctx, perfil)
        var vistosCambiaron = false
        val editor = marcas.edit()
        val nuevos = ArrayList<Aviso>()
        for ((url, nombre, avatar) in tanda) {
            if (url in sil) continue
            val id = CuentaGoogle.idCanal(url) ?: continue
            val entradas = hilo(id) ?: continue          // sin respuesta: se reintenta en la próxima pasada
            if (entradas.isEmpty()) continue
            val masNuevo = entradas.maxOf { it.ts }
            val marca = marcas.getLong(url, -1L)
            if (marca < 0) {
                // Primera vez: solo fija la marca y recuerda lo ya publicado, sin avisar del pasado.
                editor.putLong(url, masNuevo)
                for (e in entradas) if (vistos.add(e.id)) vistosCambiaron = true
                continue
            }
            for (e in entradas.filter { it.ts > marca }.sortedBy { it.ts }) {
                if (e.id in vistos || bandeja.any { it.id == e.id }) continue   // ya avisado: jamás otra vez
                val aviso = Aviso(e.id, e.titulo, e.autor.ifBlank { nombre }, url, avatar, "https://i.ytimg.com/vi/${e.id}/mqdefault.jpg",
                    "https://www.youtube.com/watch?v=${e.id}", e.ts, false)
                bandeja.add(0, aviso)
                nuevos.add(aviso)
                if (vistos.add(e.id)) vistosCambiaron = true
            }
            if (masNuevo > marca) editor.putLong(url, masNuevo)
        }
        // Marcas, bandeja y vistos a disco (commit) ANTES de avisar: si el proceso muere entre medias,
        // la próxima pasada no vuelve a detectar ni a notificar lo mismo.
        editor.commit()
        if (vistosCambiaron) guardarVistos(ctx, perfil, vistos)
        if (nuevos.isNotEmpty()) guardarBandeja(ctx, perfil, bandeja.sortedByDescending { it.ts })
        return nuevos.sortedByDescending { it.ts }
    }

    private fun perfiles(ctx: Context) = (listOf("principal") + SinConexion.perfilesDeLaApp(ctx)).distinct()

    private fun activo(ctx: Context) =
        ctx.getSharedPreferences("perfiles", Context.MODE_PRIVATE).getString("activo", "principal") ?: "principal"

    /** La pasada: la llama la sincronización periódica y la apertura de la app. Devuelve los avisos nuevos del perfil activo. */
    fun pasada(ctx: Context): Int = synchronized(candado) {
        val app = ctx.applicationContext
        app.getSharedPreferences("novedades_global", Context.MODE_PRIVATE).edit().putLong("ultima", System.currentTimeMillis()).apply()
        val act = activo(app)
        var delActivo: List<Aviso> = emptyList()
        for (p in perfiles(app)) {
            val n = try { revisar(app, p) } catch (_: Throwable) { emptyList() }
            if (p == act) delActivo = n
        }
        // Una sola notificación-resumen agrupada, solo con los nuevos de ESTA pasada: los viejos sin leer
        // de la bandeja no se vuelven a anunciar.
        if (delActivo.isNotEmpty()) try { avisarSistema(app, delActivo) } catch (_: Throwable) {}
        delActivo.size
    }

    /** Al abrir la app: una pasada en segundo plano si pasaron más de 20 minutos; [alTerminar] corre en el hilo de la pasada. */
    fun alAbrir(ctx: Context, alTerminar: () -> Unit) {
        val ult = ctx.getSharedPreferences("novedades_global", Context.MODE_PRIVATE).getLong("ultima", 0L)
        if (System.currentTimeMillis() - ult < ENTRE_PASADAS_MS) return
        Thread {
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
            try { pasada(ctx) } catch (_: Throwable) {}
            alTerminar()
        }.start()
    }

    /**
     * Limpieza única (1.6.7): una compilación de prueba pudo dejar marcas retrasadas y una bandeja con la historia.
     * Se vacían bandeja, cursor y marcas de todos los perfiles: la próxima pasada solo fija las marcas, en silencio.
     */
    fun limpiezaUnica(ctx: Context) {
        val g = ctx.getSharedPreferences("novedades_global", Context.MODE_PRIVATE)
        if (g.getBoolean("limpieza_v167b", false)) return
        for (p in perfiles(ctx)) {
            prefsDe(ctx, "novedades", p).edit().remove("bandeja").remove("cursor").remove("vistos").apply()
            prefsDe(ctx, "novedades_marcas", p).edit().clear().apply()
        }
        g.edit().putBoolean("limpieza_v167b", true).putLong("ultima", 0L).apply()
    }

    /** Ya no hay un trabajo propio: la revisión va dentro de la pasada de sincronización. Se retira el trabajo antiguo. */
    fun programar(ctx: Context) {
        try { WorkManager.getInstance(ctx).cancelUniqueWork("novedades_canales") } catch (_: Throwable) {}
        // Aviso fuera de la app: revisión ligera cada 15 min (el mínimo de Android), con red; no depende de tener la app abierta
        try {
            val r = androidx.work.Constraints.Builder().setRequiredNetworkType(androidx.work.NetworkType.CONNECTED).build()
            WorkManager.getInstance(ctx).enqueueUniquePeriodicWork("novedades_15min", androidx.work.ExistingPeriodicWorkPolicy.UPDATE,
                androidx.work.PeriodicWorkRequestBuilder<TrabajoNovedades>(15, TimeUnit.MINUTES).setConstraints(r).build())
        } catch (_: Throwable) {}
    }

    // ---------------------------------------------------------------- aviso del sistema
    private fun avisarSistema(ctx: Context, nuevos: List<Aviso>) {
        val nm = NotificationManagerCompat.from(ctx)
        if (!nm.areNotificationsEnabled()) return    // permiso denegado: la campanita sigue funcionando dentro de la app
        if (android.os.Build.VERSION.SDK_INT >= 26) {
            val m = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            m.createNotificationChannel(NotificationChannel(CANAL, "Videos nuevos de tus canales", NotificationManager.IMPORTANCE_DEFAULT))
        }
        val abrir = Intent(ctx, MainActivity::class.java).apply { action = "app.seaofproblems.NOTIFICACIONES"; flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP }
        val pi = PendingIntent.getActivity(ctx, 7001, abrir, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val canales = nuevos.map { it.canal }.distinct().take(4).joinToString(", ")
        val titulo = if (nuevos.size == 1) "1 video nuevo de tus canales" else "${nuevos.size} videos nuevos de tus canales"
        val estilo = NotificationCompat.InboxStyle().setBigContentTitle(titulo)
        for (a in nuevos.take(5)) estilo.addLine("${a.canal}: ${a.titulo}")
        if (nuevos.size > 5) estilo.setSummaryText("y ${nuevos.size - 5} más")
        val noti = NotificationCompat.Builder(ctx, CANAL)
            .setSmallIcon(R.drawable.ic_op_campana).setContentTitle(titulo).setContentText(canales)
            .setStyle(estilo).setGroup(GRUPO).setGroupSummary(true).setNumber(nuevos.size)
            .setAutoCancel(true).setContentIntent(pi).build()
        @Suppress("MissingPermission") nm.notify(7001, noti)
    }
}


/** Revisión ligera de videos nuevos de los canales a los que estás suscrito; avisa con una notificación del sistema aunque la app esté cerrada. */
class TrabajoNovedades(val ctx: Context, p: androidx.work.WorkerParameters) : androidx.work.Worker(ctx, p) {
    override fun doWork(): Result {
        try { Novedades.pasada(ctx) } catch (_: Throwable) {}
        return Result.success()
    }
}
