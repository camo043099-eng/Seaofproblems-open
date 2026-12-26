package app.seaofproblems

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/**
 * Directo programado que aún no ha empezado: un estado propio, nunca un error. La fuente aún no entrega formatos, pero su respuesta de
 * reproducción trae el estado (playabilityStatus.status = LIVE_STREAM_OFFLINE / videoDetails.isUpcoming) y la hora de inicio
 * (…liveStreamOfflineSlateRenderer.scheduledStartTime en segundos; respaldo: microformat…liveBroadcastDetails.startTimestamp en ISO-8601).
 * Un video borrado, privado o sin formatos de verdad devuelve ERROR / LOGIN_REQUIRED / UNPLAYABLE y NO cuenta como programado.
 */
object DirectoProgramado {
    class Info(val titulo: String, val canal: String, val miniatura: String?, val inicioMs: Long)

    /** Interpreta la respuesta; null si NO es un directo programado con hora de inicio. */
    fun parsear(j: JSONObject): Info? {
        val ps = j.optJSONObject("playabilityStatus")
        val vd = j.optJSONObject("videoDetails")
        val offline = ps?.optString("status") == "LIVE_STREAM_OFFLINE" || vd?.optBoolean("isUpcoming", false) == true
        if (!offline) return null
        val slate = ps?.optJSONObject("liveStreamability")?.optJSONObject("liveStreamabilityRenderer")?.optJSONObject("offlineSlate")?.optJSONObject("liveStreamOfflineSlateRenderer")
        var inicio = slate?.optString("scheduledStartTime", "")?.toLongOrNull()?.times(1000) ?: 0L
        if (inicio <= 0L) {
            val iso = j.optJSONObject("microformat")?.optJSONObject("playerMicroformatRenderer")?.optJSONObject("liveBroadcastDetails")?.optString("startTimestamp", "").orEmpty()
            if (iso.isNotBlank()) inicio = try { java.time.OffsetDateTime.parse(iso).toInstant().toEpochMilli() } catch (_: Throwable) { 0L }
        }
        if (inicio <= 0L) return null
        val thumbs = vd?.optJSONObject("thumbnail")?.optJSONArray("thumbnails")
        val mini = if (thumbs != null && thumbs.length() > 0) thumbs.optJSONObject(thumbs.length() - 1)?.optString("url") else null
        return Info(vd?.optString("title").orEmpty(), vd?.optString("author").orEmpty(), mini, inicio)
    }

    /** Consulta el estado del directo. Llamar fuera del hilo de pantalla. */
    fun consultar(cliente: OkHttpClient, idVideo: String): Info? = try {
        val cuerpo = JSONObject().put("videoId", idVideo).put("contentCheckOk", true).put("racyCheckOk", true)
            .put("context", JSONObject().put("client", JSONObject().put("clientName", "WEB").put("clientVersion", "2.20250101.00.00").put("hl", "es").put("gl", "CO")))
        val req = Request.Builder().url("https://www.youtube.com/youtubei/v1/player?prettyPrint=false")
            .post(cuerpo.toString().toRequestBody("application/json".toMediaType())).build()
        cliente.newCall(req).execute().use { r -> if (!r.isSuccessful) null else parsear(JSONObject(r.body?.string() ?: "")) }
    } catch (_: Throwable) { null }

    // ---------------- textos (hora del aparato) ----------------
    private val DIAS = arrayOf("domingo", "lunes", "martes", "miércoles", "jueves", "viernes", "sábado")
    private val MESES = arrayOf("enero", "febrero", "marzo", "abril", "mayo", "junio", "julio", "agosto", "septiembre", "octubre", "noviembre", "diciembre")

    private fun cal(ms: Long, z: TimeZone) = Calendar.getInstance(z, Locale("es", "CO")).apply { timeInMillis = ms }
    private fun diaNumero(c: Calendar) = c.get(Calendar.YEAR) * 1000 + c.get(Calendar.DAY_OF_YEAR)

    /** «Empieza hoy a las 18:00» · «Empieza mañana a las 15:30» · «Empieza el viernes 5 a las 20:00» (más lejos: con el mes). */
    fun cuando(inicioMs: Long, ahoraMs: Long, z: TimeZone = TimeZone.getDefault()): String {
        val i = cal(inicioMs, z); val a = cal(ahoraMs, z)
        val hora = String.format(Locale.US, "%02d:%02d", i.get(Calendar.HOUR_OF_DAY), i.get(Calendar.MINUTE))
        val dias = Math.round((cal0(i).timeInMillis - cal0(a).timeInMillis) / 86_400_000.0).toInt()
        val dia = when {
            dias == 0 -> "hoy"
            dias == 1 -> "mañana"
            dias in 2..6 -> "el ${DIAS[i.get(Calendar.DAY_OF_WEEK) - 1]} ${i.get(Calendar.DAY_OF_MONTH)}"
            else -> "el ${DIAS[i.get(Calendar.DAY_OF_WEEK) - 1]} ${i.get(Calendar.DAY_OF_MONTH)} de ${MESES[i.get(Calendar.MONTH)]}"
        }
        return "Empieza $dia a las $hora"
    }
    private fun cal0(c: Calendar) = (c.clone() as Calendar).apply { set(Calendar.HOUR_OF_DAY, 12); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }

    /** «Faltan 2 h 14 min» · «Falta 1 día y 3 h»; null si la hora ya llegó. Los minutos se redondean hacia arriba. */
    fun faltan(inicioMs: Long, ahoraMs: Long): String? {
        val m = Math.ceil((inicioMs - ahoraMs) / 60000.0).toLong()
        if (m <= 0) return null
        val d = m / 1440; val h = (m % 1440) / 60; val mi = m % 60
        val primero = if (d >= 1) d else if (h >= 1) h else mi
        val verbo = if (primero == 1L) "Falta" else "Faltan"
        val cuerpo = when {
            d >= 1 -> (if (d == 1L) "1 día" else "$d días") + if (h > 0) " y $h h" else ""
            h >= 1 -> "$h h" + if (mi > 0) " $mi min" else ""
            else -> "$mi min"
        }
        return "$verbo $cuerpo"
    }
}

/** Recordatorios de directos programados: un aviso local a la hora de inicio («Ya empezó: …») que al tocarlo abre el directo. */
object RecordatoriosDirectos {
    private const val CANAL = "DirectosProgramados"
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("recordatorios_directos", Context.MODE_PRIVATE)
    private fun pi(ctx: Context, url: String, titulo: String): PendingIntent =
        PendingIntent.getBroadcast(ctx, url.hashCode(), Intent(ctx, RecordatorioDirectoReceiver::class.java).setAction("app.seaofproblems.DIRECTO_EMPEZO").putExtra("url", url).putExtra("titulo", titulo),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    fun hay(ctx: Context, url: String) = prefs(ctx).contains(url)
    fun inicioDe(ctx: Context, url: String): Long = prefs(ctx).getString(url, null)?.split('\t')?.firstOrNull()?.toLongOrNull() ?: 0L

    fun poner(ctx: Context, url: String, titulo: String, inicioMs: Long) {
        prefs(ctx).edit().putString(url, "$inicioMs\t$titulo").apply()
        programar(ctx, url, titulo, inicioMs)
    }

    fun quitar(ctx: Context, url: String) {
        val t = prefs(ctx).getString(url, null)?.split('\t')?.getOrNull(1).orEmpty()
        prefs(ctx).edit().remove(url).apply()
        (ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager).cancel(pi(ctx, url, t))
    }

    private fun programar(ctx: Context, url: String, titulo: String, inicioMs: Long) {
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val p = pi(ctx, url, titulo)
        // Hora exacta si el sistema lo permite; si no, el aviso llega igual (el sistema lo ajusta unos minutos), sin pedir ningún permiso especial
        val exacta = android.os.Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()
        try {
            if (exacta) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, inicioMs, p) else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, inicioMs, p)
        } catch (_: SecurityException) { am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, inicioMs, p) }
    }

    /** Las alarmas del sistema se pierden al reiniciar: se vuelven a programar los recordatorios que aún no vencen. */
    fun reprogramarTodos(ctx: Context) {
        val ahora = System.currentTimeMillis()
        for ((url, v) in prefs(ctx).all) {
            val p = (v as? String)?.split('\t') ?: continue
            val ini = p.firstOrNull()?.toLongOrNull() ?: continue
            if (ini > ahora) programar(ctx, url, p.getOrNull(1).orEmpty(), ini) else prefs(ctx).edit().remove(url).apply()
        }
    }

    fun avisar(ctx: Context, url: String, titulo: String) {
        prefs(ctx).edit().remove(url).apply()
        val nm = NotificationManagerCompat.from(ctx)
        if (!nm.areNotificationsEnabled()) return
        if (android.os.Build.VERSION.SDK_INT >= 26) (ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
            .createNotificationChannel(NotificationChannel(CANAL, "Directos programados", NotificationManager.IMPORTANCE_HIGH))
        val abrir = Intent(ctx, MainActivity::class.java).setAction(Intent.ACTION_VIEW).setData(android.net.Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val toque = PendingIntent.getActivity(ctx, url.hashCode(), abrir, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(ctx, CANAL).setSmallIcon(R.drawable.ic_op_campana).setContentTitle("Ya empezó: $titulo")
            .setPriority(NotificationCompat.PRIORITY_HIGH).setCategory(NotificationCompat.CATEGORY_EVENT).setAutoCancel(true).setContentIntent(toque).build()
        @Suppress("MissingPermission") nm.notify(url.hashCode(), n)
    }
}

class RecordatorioDirectoReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val url = intent.getStringExtra("url") ?: return
        RecordatoriosDirectos.avisar(ctx, url, intent.getStringExtra("titulo").orEmpty().ifBlank { "directo" })
    }
}
