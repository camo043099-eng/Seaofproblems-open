package app.seaofproblems

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.media.tv.TvContract
import android.net.Uri
import android.os.Build
import android.widget.RemoteViews
import androidx.core.content.ContextCompat
import org.json.JSONObject
import java.util.concurrent.Executors

/**
 * Parte 26d (teléfono): widget con un ▶ enorme que abre la app directo en la música de la persona activa.
 * Punto 6 (SOLO TV, SOLO AVANZADO): canal «Ahora suena» en el menú del televisor (`PreviewChannel` de Android TV +
 * `AppWidget` TV) con portada y título de la música que suena en segundo plano al salir de SOP en TV. Se publica
 * al sonar, se actualiza al cambiar de pista/posición y se quita la tarjeta al dejar de sonar; el canal (vacío)
 * se conserva para no perder su sitio aprobado en el menú.
 *
 * En teléfono y en PRO no duplica segundo plano ni crea canal de TV.
 */
class WidgetMusica : AppWidgetProvider() {

    data class EstadoMusicaTv(
        val id: String,
        val titulo: String,
        val canal: String,
        val miniatura: String,
        val reproduciendo: Boolean,
        val posicionMs: Long = 0L,
        val duracionMs: Long = 0L,
        val listaId: String = "",
        val actualizadoMs: Long = System.currentTimeMillis()
    )

    companion object {
        const val ACTION_ABRIR_MUSICA_TV = "app.seaofproblems.ABRIR_MUSICA_TV"
        const val URI_ABRIR_MUSICA_TV = "seaofproblems://tv-musica"
        private const val PREFS = "tv_musica_widget"
        private const val CLAVE_ESTADO = "estado"
        private const val CLAVE_CANAL_ID = "canal_tv_id"
        private const val CLAVE_PROGRAMA_ID = "programa_tv_id"
        private const val ID_CANAL_INTERNO = "sop_musica_tv"
        private const val ID_PROGRAMA_INTERNO = "sop_musica_activa"
        private const val NOMBRE_CANAL = "Ahora suena"

        private val hilo = Executors.newSingleThreadExecutor { r ->
            Thread({
                try { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND) } catch (_: Throwable) { }
                r.run()
            }, "sop-tv-widget")
        }

        @Volatile private var ultimaPortadaUrl: String = ""
        @Volatile private var ultimaPortadaBmp: Bitmap? = null
        /** Canal al que ya se le escribió el logo en este proceso (un canal viejo pudo quedarse sin logo). */
        @Volatile private var logoEscritoPara: Long = -1L
        /** Última petición de visibilidad, para no repetirla en cada actualización si el lanzador la rechaza. */
        @Volatile private var browsablePedidoPara: Long = -1L
        @Volatile private var browsablePedidoEnMs: Long = 0L

        // momentáneo de validación (servidor caído) apagara esto, alSincronizarEnInicio BORRABA el
        // canal entero y la fila «Ahora suena» desaparecía del inicio para siempre (pasó el
        fun disponibleTv(ctx: Context): Boolean = Tv.esTv(ctx)

        private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

        /**
         * Enlace profundo de la tarjeta/canal: directo a [TvActivity] (componente explícito, no solo el esquema),
         * que restaura el reproductor si sigue vivo o reabre la pista guardada. REORDER_TO_FRONT y no CLEAR_TOP:
         * CLEAR_TOP cerraba el reproductor que estuviera encima de TvActivity y cortaba lo que sonaba.
         */
        fun intentAbrirMusicaTv(ctx: Context): Intent =
            Intent(Intent.ACTION_VIEW, Uri.parse(URI_ABRIR_MUSICA_TV))
                .setClass(ctx, TvActivity::class.java)
                .putExtra("abrir_musica_tv", true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP)

        /**
         * Actualiza el estado de la música activa en TV (SOLO TV + SOLO AVANZADO),
         * refrescando la tarjeta del AppWidget TV y el PreviewChannel del inicio del televisor.
         */
        fun actualizarMusicaTv(
            ctx: Context,
            id: String,
            titulo: String,
            canal: String,
            miniatura: String,
            reproduciendo: Boolean,
            posicionMs: Long = 0L,
            duracionMs: Long = 0L,
            listaId: String = ""
        ) {
            if (!disponibleTv(ctx)) return
            val idLimpio = id.trim()
            if (idLimpio.isBlank()) {
                limpiarMusicaTv(ctx)
                return
            }
            val app = ctx.applicationContext
            val estado = EstadoMusicaTv(
                id = idLimpio,
                titulo = TvFlujo.limpio(titulo).ifBlank { "Música" },
                canal = TvFlujo.limpio(canal),
                miniatura = urlPortadaResuelta(idLimpio, miniatura),
                reproduciendo = reproduciendo,
                posicionMs = posicionMs.coerceAtLeast(0L),
                duracionMs = duracionMs.coerceAtLeast(0L),
                listaId = listaId.trim(),
                actualizadoMs = System.currentTimeMillis()
            )
            prefs(app).edit().putString(CLAVE_ESTADO, serializarEstado(estado).toString()).apply()
            hilo.execute {
                actualizarAppWidgetsTv(app, estado)
                publicarPreviewChannelTv(app, estado)
            }
        }

        fun limpiarMusicaTv(ctx: Context) {
            val app = ctx.applicationContext
            prefs(app).edit().remove(CLAVE_ESTADO).apply()
            if (!Tv.esTv(app)) return
            hilo.execute {
                actualizarAppWidgetsTv(app, null)
                // «Ahora suena» desaparece del inicio; se deja la tarjeta de reposo «Música en SOP».
                publicarPreviewChannelTv(app, estadoReposo())
            }
        }

        /** Tarjeta de reposo: mantiene viva y visible la fila cuando no suena nada. Al tocarla abre SOP. */
        private fun estadoReposo(): EstadoMusicaTv = EstadoMusicaTv(
            id = "sop_musica",
            titulo = "Música en SOP",
            canal = "",
            miniatura = "",
            reproduciendo = false
        )

        fun estadoMusicaTv(ctx: Context): EstadoMusicaTv? {
            if (!disponibleTv(ctx)) return null
            val raw = prefs(ctx).getString(CLAVE_ESTADO, null) ?: return null
            return parsearEstado(raw)
        }

        fun hayMusicaTvActiva(ctx: Context): Boolean = estadoMusicaTv(ctx) != null

        
        fun alSincronizarEnInicio(ctx: Context) {
            val app = ctx.applicationContext
            if (!Tv.esTv(app)) return
            if (!disponibleTv(app)) {
                prefs(app).edit().remove(CLAVE_ESTADO).apply()
                hilo.execute {
                    actualizarAppWidgetsTv(app, null)
                    eliminarCanalPreviewTv(app)
                }
                return
            }
            val estado = estadoMusicaTv(app)
            hilo.execute {
                actualizarAppWidgetsTv(app, estado)
                if (estado != null) publicarPreviewChannelTv(app, estado)
                else {
                    // Sin música: tarjeta de reposo, nunca canal vacío (el lanzador esconde los canales
                    // sin tarjetas y la fila desaparecía del inicio). Publicar también pide que la fila
                    // se vea si aún no está aprobada. La fila ya aprobada NO se borra ni se recrea:
                    // perdería su sitio y su aprobación.
                    publicarPreviewChannelTv(app, estadoReposo())
                }
            }
        }

        private fun actualizarAppWidgetsTv(ctx: Context, estado: EstadoMusicaTv?) {
            try {
                val mgr = AppWidgetManager.getInstance(ctx)
                val ids = mgr.getAppWidgetIds(ComponentName(ctx, WidgetMusica::class.java))
                if (ids == null || ids.isEmpty()) return
                val bmp = if (estado != null) cargarBitmapPortada(estado.miniatura) else null
                val pi = PendingIntent.getActivity(
                    ctx, 17, intentAbrirMusicaTv(ctx),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
                for (id in ids) {
                    val v = RemoteViews(ctx.packageName, R.layout.widget_musica_tv)
                    v.setTextViewText(R.id.widgetTvTitulo, estado?.titulo ?: "Música en SOP")
                    v.setTextViewText(
                        R.id.widgetTvSubtitulo,
                        construirSubtituloWidget(estado)
                    )
                    if (bmp != null) v.setImageViewBitmap(R.id.widgetTvPortada, bmp)
                    else v.setImageViewResource(R.id.widgetTvPortada, R.drawable.ic_nav_musica)
                    v.setOnClickPendingIntent(R.id.widgetTvRaiz, pi)
                    mgr.updateAppWidget(id, v)
                }
            } catch (_: Throwable) { }
        }

        private fun cargarBitmapPortada(url: String): Bitmap? {
            if (url.isBlank()) return null
            if (url == ultimaPortadaUrl && ultimaPortadaBmp != null) return ultimaPortadaBmp
            return try {
                val bytes = Caratulas.bytesDe(url) ?: return null
                val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
                var sample = 1
                val maxSide = maxOf(opts.outWidth, opts.outHeight)
                while (maxSide / sample > 256) sample *= 2
                val dec = BitmapFactory.Options().apply { inSampleSize = sample }
                val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, dec) ?: return null
                ultimaPortadaUrl = url
                ultimaPortadaBmp = bmp
                bmp
            } catch (_: Throwable) { null }
        }

        /**
         * Publica o actualiza la única tarjeta «Ahora suena»: reutiliza la que ya haya en el canal (aunque se
         * haya perdido su id guardado) y borra duplicadas de intentos anteriores, para que la fila enseñe una
         * sola pista, la de ahora.
         */
        private fun publicarPreviewChannelTv(ctx: Context, estado: EstadoMusicaTv) {
            if (Build.VERSION.SDK_INT < 26) return
            try {
                val canalId = asegurarCanalTv(ctx) ?: return
                val cr = ctx.contentResolver
                val valores = ContentValues().apply {
                    put(TvContract.PreviewPrograms.COLUMN_CHANNEL_ID, canalId)
                    put(TvContract.PreviewPrograms.COLUMN_TYPE, TvContract.PreviewPrograms.TYPE_TRACK)
                    put(TvContract.PreviewPrograms.COLUMN_TITLE, estado.titulo)
                    if (estado.canal.isNotBlank()) put(TvContract.PreviewPrograms.COLUMN_AUTHOR, estado.canal)
                    else putNull(TvContract.PreviewPrograms.COLUMN_AUTHOR)
                    put(TvContract.PreviewPrograms.COLUMN_SHORT_DESCRIPTION, construirSubtituloWidget(estado))
                    if (estado.miniatura.isNotBlank()) put(TvContract.PreviewPrograms.COLUMN_POSTER_ART_URI, estado.miniatura)
                    else putNull(TvContract.PreviewPrograms.COLUMN_POSTER_ART_URI)
                    put(TvContract.PreviewPrograms.COLUMN_POSTER_ART_ASPECT_RATIO, TvContract.PreviewPrograms.ASPECT_RATIO_1_1)
                    if (estado.duracionMs > 0L) put(TvContract.PreviewPrograms.COLUMN_DURATION_MILLIS, estado.duracionMs.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
                    else putNull(TvContract.PreviewPrograms.COLUMN_DURATION_MILLIS)
                    put(TvContract.PreviewPrograms.COLUMN_LAST_PLAYBACK_POSITION_MILLIS, estado.posicionMs.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
                    put(TvContract.PreviewPrograms.COLUMN_INTENT_URI, intentAbrirMusicaTv(ctx).toUri(Intent.URI_INTENT_SCHEME))
                    put(TvContract.PreviewPrograms.COLUMN_INTERNAL_PROVIDER_ID, ID_PROGRAMA_INTERNO)
                    // Peso máximo DENTRO de la fila (la tarjeta de ahora va primera). La posición de la fila
                    // en el inicio la manda el lanzador de la TV y la persona: Android TV no da a las apps
                    // ninguna columna ni API para subir su fila (Channels no tiene peso); solo se puede
                    // pedir que se vea (requestChannelBrowsable) y conservar el sitio ya aprobado.
                    put(TvContract.PreviewPrograms.COLUMN_WEIGHT, Int.MAX_VALUE)
                    // Sin COLUMN_BROWSABLE: es de solo lectura para apps sin permiso de sistema (vale 1 por defecto)
                    // y escribirla puede hacer que el proveedor rechace toda la tarjeta.
                }
                val existentes = ArrayList<Pair<Long, String?>>()
                try {
                    cr.query(
                        TvContract.buildPreviewProgramsUriForChannel(canalId),
                        arrayOf(TvContract.PreviewPrograms._ID, TvContract.PreviewPrograms.COLUMN_INTERNAL_PROVIDER_ID),
                        null, null, null
                    )?.use { cur ->
                        val idxId = cur.getColumnIndex(TvContract.PreviewPrograms._ID)
                        val idxProv = cur.getColumnIndex(TvContract.PreviewPrograms.COLUMN_INTERNAL_PROVIDER_ID)
                        while (cur.moveToNext()) {
                            if (idxId >= 0) existentes.add(cur.getLong(idxId) to if (idxProv >= 0) cur.getString(idxProv) else null)
                        }
                    }
                } catch (_: Throwable) { }
                val progIdPrev = prefs(ctx).getLong(CLAVE_PROGRAMA_ID, -1L)
                val objetivo = existentes.firstOrNull { it.first == progIdPrev }?.first
                    ?: existentes.firstOrNull { it.second == ID_PROGRAMA_INTERNO }?.first
                    ?: existentes.firstOrNull()?.first
                var idFinal = -1L
                if (objetivo != null && objetivo > 0L) {
                    val filas = try { cr.update(TvContract.buildPreviewProgramUri(objetivo), valores, null, null) } catch (_: Throwable) { 0 }
                    if (filas > 0) idFinal = objetivo
                }
                if (idFinal <= 0L) {
                    val uri = cr.insert(TvContract.PreviewPrograms.CONTENT_URI, valores) ?: return
                    idFinal = ContentUris.parseId(uri)
                }
                if (idFinal > 0L) {
                    prefs(ctx).edit().putLong(CLAVE_PROGRAMA_ID, idFinal).apply()
                    for ((otroId, _) in existentes) {
                        if (otroId != idFinal) {
                            try { cr.delete(TvContract.buildPreviewProgramUri(otroId), null, null) } catch (_: Throwable) { }
                        }
                    }
                }
            } catch (_: Throwable) { }
        }

        private data class CanalTv(val id: Long, val browsable: Int?, val nombre: String?, val enlace: String?, val buscable: Int? = null)

        /** Los canales «Ahora suena» de esta app que ya tenga el proveedor (id + si la fila se ve en el menú). */
        private fun canalesInternos(ctx: Context): List<CanalTv> {
            if (Build.VERSION.SDK_INT < 26) return emptyList()
            val salida = ArrayList<CanalTv>()
            try {
                ctx.contentResolver.query(
                    TvContract.Channels.CONTENT_URI,
                    arrayOf(
                        TvContract.Channels._ID,
                        TvContract.Channels.COLUMN_INTERNAL_PROVIDER_ID,
                        TvContract.Channels.COLUMN_PACKAGE_NAME,
                        TvContract.Channels.COLUMN_BROWSABLE,
                        TvContract.Channels.COLUMN_DISPLAY_NAME,
                        TvContract.Channels.COLUMN_APP_LINK_INTENT_URI,
                        TvContract.Channels.COLUMN_SEARCHABLE
                    ),
                    null, null, null
                )?.use { cur ->
                    val idxId = cur.getColumnIndex(TvContract.Channels._ID)
                    val idxProv = cur.getColumnIndex(TvContract.Channels.COLUMN_INTERNAL_PROVIDER_ID)
                    val idxPkg = cur.getColumnIndex(TvContract.Channels.COLUMN_PACKAGE_NAME)
                    val idxBrowsable = cur.getColumnIndex(TvContract.Channels.COLUMN_BROWSABLE)
                    val idxNombre = cur.getColumnIndex(TvContract.Channels.COLUMN_DISPLAY_NAME)
                    val idxEnlace = cur.getColumnIndex(TvContract.Channels.COLUMN_APP_LINK_INTENT_URI)
                    val idxBuscable = cur.getColumnIndex(TvContract.Channels.COLUMN_SEARCHABLE)
                    while (cur.moveToNext()) {
                        if (idxId < 0 || idxProv < 0 || cur.getString(idxProv) != ID_CANAL_INTERNO) continue
                        if (idxPkg >= 0 && cur.getString(idxPkg) != ctx.packageName) continue
                        salida.add(
                            CanalTv(
                                cur.getLong(idxId),
                                if (idxBrowsable >= 0 && !cur.isNull(idxBrowsable)) cur.getInt(idxBrowsable) else null,
                                if (idxNombre >= 0) cur.getString(idxNombre) else null,
                                if (idxEnlace >= 0) cur.getString(idxEnlace) else null,
                                if (idxBuscable >= 0 && !cur.isNull(idxBuscable)) cur.getInt(idxBuscable) else null
                            )
                        )
                    }
                }
            } catch (_: Throwable) { }
            return salida
        }

        /** Pide que la fila se vea en el menú, como mucho una vez por minuto y canal. */
        private fun pedirCanalVisible(ctx: Context, canalId: Long) {
            val ahora = System.currentTimeMillis()
            if (browsablePedidoPara == canalId && ahora - browsablePedidoEnMs < 60_000L) return
            browsablePedidoPara = canalId
            browsablePedidoEnMs = ahora
            try { TvContract.requestChannelBrowsable(ctx, canalId) } catch (_: Throwable) { }
        }

        private fun valoresCanalTv(ctx: Context) = ContentValues().apply {
            put(TvContract.Channels.COLUMN_DISPLAY_NAME, NOMBRE_CANAL)
            put(TvContract.Channels.COLUMN_APP_LINK_INTENT_URI, intentAbrirMusicaTv(ctx).toUri(Intent.URI_INTENT_SCHEME))
            put(TvContract.Channels.COLUMN_INTERNAL_PROVIDER_ID, ID_CANAL_INTERNO)
            // Buscable: la tarjeta también sale en la búsqueda del televisor. No mueve la fila de sitio
            // (eso lo decide el lanzador), pero le da otra puerta de entrada arriba, en el buscador.
            put(TvContract.Channels.COLUMN_SEARCHABLE, 1)
        }

        /**
         * El canal «Ahora suena», creado si falta y puesto al día si ya existía: nombre y enlace profundo
         * actualizados, logo escrito y `requestChannelBrowsable` también para el canal existente (antes solo
         * se pedía al crearlo, así que un canal que nació no visible se quedaba fuera del menú para siempre).
         * Si ya se ve (browsable=1) no se vuelve a pedir, para no spamear al lanzador en cada actualización.
         */
        private fun asegurarCanalTv(ctx: Context, pedirVisible: Boolean = true): Long? {
            if (Build.VERSION.SDK_INT < 26) return null
            val p = prefs(ctx)
            val cr = ctx.contentResolver
            val existentes = canalesInternos(ctx)
            if (existentes.isNotEmpty()) {
                // El que ya se ve; si ninguno, el primero creado (el canal por defecto de la app).
                val elegido = existentes.filter { it.browsable == 1 }.minByOrNull { it.id }
                    ?: existentes.minByOrNull { it.id }!!
                p.edit().putLong(CLAVE_CANAL_ID, elegido.id).apply()
                // Solo se reescribe si cambió algo: publicar se repite cada pocos segundos y no hay que
                // spamear al proveedor ni al lanzador con el mismo canal.
                val valores = valoresCanalTv(ctx)
                if (elegido.nombre != NOMBRE_CANAL || elegido.buscable != 1 ||
                    elegido.enlace != valores.getAsString(TvContract.Channels.COLUMN_APP_LINK_INTENT_URI)
                ) {
                    try { cr.update(TvContract.buildChannelUri(elegido.id), valores, null, null) } catch (_: Throwable) { }
                }
                for (otro in existentes) {
                    if (otro.id != elegido.id) {
                        try { cr.delete(TvContract.buildChannelUri(otro.id), null, null) } catch (_: Throwable) { }
                    }
                }
                if (logoEscritoPara != elegido.id) {
                    escribirLogoCanalTv(ctx, elegido.id)
                    logoEscritoPara = elegido.id
                }
                if (pedirVisible && elegido.browsable != 1) {
                    pedirCanalVisible(ctx, elegido.id)
                }
                return elegido.id
            }

            return try {
                val cv = valoresCanalTv(ctx).apply {
                    put(TvContract.Channels.COLUMN_TYPE, TvContract.Channels.TYPE_PREVIEW)
                }
                val uri = cr.insert(TvContract.Channels.CONTENT_URI, cv) ?: return null
                val cid = ContentUris.parseId(uri)
                if (cid > 0L) {
                    p.edit().putLong(CLAVE_CANAL_ID, cid).apply()
                    escribirLogoCanalTv(ctx, cid)
                    logoEscritoPara = cid
                    // Sin pedirVisible (arranque sin música) no sale el diálogo del sistema sin contexto:
                    // se pide al publicar la primera tarjeta, como hasta ahora.
                    if (pedirVisible) pedirCanalVisible(ctx, cid)
                    cid
                } else null
            } catch (_: Throwable) { null }
        }

        private fun escribirLogoCanalTv(ctx: Context, canalId: Long) {
            if (Build.VERSION.SDK_INT < 26) return
            try {
                val logoUri = TvContract.buildChannelLogoUri(canalId)
                val d = ContextCompat.getDrawable(ctx, R.drawable.logo_ola) ?: return
                val bmp = Bitmap.createBitmap(160, 160, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(bmp)
                canvas.drawColor((0xFF shl 24) or Edicion.VELO_RGB)
                d.setBounds(24, 24, 136, 136)
                d.draw(canvas)
                ctx.contentResolver.openOutputStream(logoUri)?.use { out ->
                    bmp.compress(Bitmap.CompressFormat.PNG, 95, out)
                }
            } catch (_: Throwable) { }
        }

        /** Quita la tarjeta «Ahora suena» de todos nuestros canales, aunque se haya perdido el id guardado. El canal vacío se queda. */
        private fun limpiarProgramaPreviewTv(ctx: Context) {
            if (Build.VERSION.SDK_INT < 26) return
            val p = prefs(ctx)
            val progId = p.getLong(CLAVE_PROGRAMA_ID, -1L)
            if (progId > 0L) {
                try { ctx.contentResolver.delete(TvContract.buildPreviewProgramUri(progId), null, null) } catch (_: Throwable) { }
                p.edit().remove(CLAVE_PROGRAMA_ID).apply()
            }
            val canalIds = LinkedHashSet<Long>()
            p.getLong(CLAVE_CANAL_ID, -1L).takeIf { it > 0L }?.let { canalIds.add(it) }
            canalesInternos(ctx).forEach { canalIds.add(it.id) }
            for (canalId in canalIds) {
                try { ctx.contentResolver.delete(TvContract.buildPreviewProgramsUriForChannel(canalId), null, null) } catch (_: Throwable) { }
            }
        }

        private fun eliminarCanalPreviewTv(ctx: Context) {
            if (Build.VERSION.SDK_INT < 26) return
            limpiarProgramaPreviewTv(ctx)
            val p = prefs(ctx)
            val canalIds = LinkedHashSet<Long>()
            p.getLong(CLAVE_CANAL_ID, -1L).takeIf { it > 0L }?.let { canalIds.add(it) }
            canalesInternos(ctx).forEach { canalIds.add(it.id) }
            for (canalId in canalIds) {
                try { ctx.contentResolver.delete(TvContract.buildChannelUri(canalId), null, null) } catch (_: Throwable) { }
                if (logoEscritoPara == canalId) logoEscritoPara = -1L
                if (browsablePedidoPara == canalId) browsablePedidoPara = -1L
            }
            p.edit().remove(CLAVE_CANAL_ID).apply()
        }

        // ---------------------------------------------------------------- lógica pura (testable en JVM)

        internal fun urlPortadaResuelta(id: String, miniatura: String): String {
            val m = miniatura.trim()
            if (m.isNotBlank()) return m
            // Música local: el id es la URL de red local, no un id de video; sin portada antes que una rota.
            return if (id.isNotBlank() && !id.startsWith("http")) "https://i.ytimg.com/vi/$id/hqdefault.jpg" else ""
        }

        internal fun construirSubtituloWidget(estado: EstadoMusicaTv?): String {
            if (estado == null || estado.id == "sop_musica") return "Pulsa para volver a SOP"
            val estadoTxt = if (estado.reproduciendo) "Sonando en segundo plano" else "En pausa"
            return if (estado.canal.isNotBlank()) "${estado.canal} · $estadoTxt" else estadoTxt
        }

        internal fun serializarEstado(e: EstadoMusicaTv): JSONObject = JSONObject().apply {
            put("id", e.id)
            put("titulo", e.titulo)
            put("canal", e.canal)
            put("miniatura", e.miniatura)
            put("reproduciendo", e.reproduciendo)
            put("posicionMs", e.posicionMs)
            put("duracionMs", e.duracionMs)
            put("listaId", e.listaId)
            put("actualizadoMs", e.actualizadoMs)
        }

        internal fun parsearEstado(jsonTexto: String): EstadoMusicaTv? = try {
            val o = JSONObject(jsonTexto)
            val id = o.optString("id").trim()
            if (id.isBlank()) null
            else EstadoMusicaTv(
                id = id,
                titulo = o.optString("titulo", "Música"),
                canal = o.optString("canal", ""),
                miniatura = o.optString("miniatura", ""),
                reproduciendo = o.optBoolean("reproduciendo", false),
                posicionMs = o.optLong("posicionMs", 0L).coerceAtLeast(0L),
                duracionMs = o.optLong("duracionMs", 0L).coerceAtLeast(0L),
                listaId = o.optString("listaId", ""),
                actualizadoMs = o.optLong("actualizadoMs", 0L)
            )
        } catch (_: Exception) { null }
    }

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        if (Tv.esTv(context)) {
            if (disponibleTv(context)) {
                val estado = estadoMusicaTv(context)
                hilo.execute { actualizarAppWidgetsTv(context.applicationContext, estado) }
            }
            return
        }
        val abrir = PendingIntent.getActivity(
            context, 7,
            Intent(context, MainActivity::class.java).setAction("app.seaofproblems.REPRODUCIR_MUSICA")
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        for (id in ids) {
            val vistas = RemoteViews(context.packageName, R.layout.widget_musica)
            vistas.setOnClickPendingIntent(R.id.widgetRaiz, abrir)
            vistas.setOnClickPendingIntent(R.id.widgetPlay, abrir)
            manager.updateAppWidget(id, vistas)
        }
    }
}
