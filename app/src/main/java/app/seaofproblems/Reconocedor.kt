package app.seaofproblems

import app.seaofproblems.data.Http
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.UUID

/**
 * Reconocer una canción: manda la huella (FirmaShazam) al servicio de reconocimiento y devuelve un resultado tipado.
 * Es un invitado en una puerta sin documentar: cualquier cambio del otro lado debe terminar en un mensaje claro, nunca en un cierre.
 * Al servicio solo viaja la huella, la hora y la zona; nada de la persona. El Reportero nunca recibe títulos de canciones.
 */
object Reconocedor {
    sealed class Resultado {
        class Coincidencia(val titulo: String, val artista: String, val album: String?, val anio: String?,
                           val portada: String?, val isrc: String?) : Resultado()
        object SinCoincidencia : Resultado()
        object DemasiadosIntentos : Resultado()
        object ServicioNoDisponible : Resultado()
    }

    const val ESPERA_MIN_MS = 1200L
    const val MAX_INTENTOS = 3
    private const val CACHE_MS = 5 * 60_000L
    private const val BASE = "https://amp.shazam.com/discovery/v5/es/CO/android/-/tag/"

    /** Transporte intercambiable (las pruebas no tocan la red): devuelve (código HTTP, cuerpo). */
    fun interface Transporte { fun enviar(url: String, cuerpo: String): Pair<Int, String> }

    private val http = Transporte { url, cuerpo ->
        val req = Request.Builder().url(url)
            .header("User-Agent", "Dalvik/2.1.0 (Linux; U; Android 13)").header("Content-Language", "es_CO")
            .post(cuerpo.toRequestBody("application/json".toMediaType())).build()
        Http.cliente.newBuilder().callTimeout(10, java.util.concurrent.TimeUnit.SECONDS).build().newCall(req).execute().use { it.code to (it.body?.string() ?: "") }
    }

    private val candado = Any()
    private var ultimoEnvio = 0L
    private val cache = HashMap<String, Pair<Long, Resultado>>()

    fun reconocer(pcm: ShortArray, ahoraMs: () -> Long = System::currentTimeMillis, dormir: (Long) -> Unit = Thread::sleep,
                  transporte: Transporte = http): Resultado {
        val firma = FirmaShazam.generar(pcm)
        synchronized(candado) {
            val c = cache[firma]
            if (c != null && ahoraMs() - c.first < CACHE_MS) return c.second
        }
        val cuerpo = JSONObject()
            .put("geolocation", JSONObject().put("altitude", 300).put("latitude", 45).put("longitude", 2))
            .put("signature", JSONObject().put("uri", firma).put("samplems", pcm.size * 1000L / FirmaShazam.FRECUENCIA))
            .put("timestamp", ahoraMs()).put("timezone", java.util.TimeZone.getDefault().id).toString()
        var resultado: Resultado = Resultado.ServicioNoDisponible
        for (intento in 1..MAX_INTENTOS) {
            synchronized(candado) {
                val falta = ESPERA_MIN_MS - (ahoraMs() - ultimoEnvio)
                if (falta > 0) dormir(falta)
                ultimoEnvio = ahoraMs()
            }
            val url = BASE + UUID.randomUUID().toString().uppercase() + "/" + UUID.randomUUID().toString() +
                "?sync=true&webv3=true&sampling=true&connected=&shazamapiversion=v3&sharehub=true&hubv5minorversion=v5.1&hidelb=true&video=v3"
            val r = try { transporte.enviar(url, cuerpo) } catch (_: Throwable) { resultado = Resultado.ServicioNoDisponible; continue }
            when {
                r.first == 429 -> { resultado = Resultado.DemasiadosIntentos; continue }
                r.first in 500..599 -> { resultado = Resultado.ServicioNoDisponible; continue }
                r.first != 200 -> return Resultado.ServicioNoDisponible
                else -> {
                    val x = interpretar(r.second)
                    if (x != null) {
                        if (x is Resultado.Coincidencia || x is Resultado.SinCoincidencia) synchronized(candado) { cache[firma] = ahoraMs() to x }
                        return x
                    }
                    resultado = Resultado.ServicioNoDisponible   // respuesta ilegible: el formato pudo haber cambiado
                }
            }
        }
        return resultado
    }

    /** Respuesta del servicio → resultado. null si no se puede leer. */
    fun interpretar(texto: String): Resultado? {
        val o = try { JSONObject(texto) } catch (_: Throwable) { return null }
        val t = o.optJSONObject("track") ?: return if (o.has("matches")) Resultado.SinCoincidencia else null
        val titulo = t.optString("title").trim(); if (titulo.isEmpty()) return Resultado.SinCoincidencia
        var album: String? = null; var anio: String? = null
        t.optJSONArray("sections")?.let { s ->
            for (i in 0 until s.length()) {
                val sec = s.optJSONObject(i) ?: continue
                if (sec.optString("type") != "SONG") continue
                val md = sec.optJSONArray("metadata") ?: continue
                for (j in 0 until md.length()) {
                    val m = md.optJSONObject(j) ?: continue
                    when (m.optString("title").lowercase()) {
                        "album", "álbum" -> album = m.optString("text").ifBlank { null }
                        "released", "lanzamiento", "publicado" -> anio = m.optString("text").ifBlank { null }
                    }
                }
            }
        }
        val im = t.optJSONObject("images")
        val portada = (im?.optString("coverarthq")?.ifBlank { null } ?: im?.optString("coverart")?.ifBlank { null })
        return Resultado.Coincidencia(titulo, t.optString("subtitle").trim(), album, anio, portada, t.optString("isrc").ifBlank { null })
    }
}
