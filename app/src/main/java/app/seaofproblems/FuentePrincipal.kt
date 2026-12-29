package app.seaofproblems

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

internal data class PistaFuente(val itag:Int, val mime:String, val tasa:Long, val idioma:String?,
    val modificado:Long=0,val etiquetas:String="",val adaptativa:Boolean=false,val ancho:Int=0,val alto:Int=0)
internal class FichaFuente(val id:String, val titulo:String, val autor:String, val duracion:Long?,
    val directo:Boolean, val pistas:List<PistaFuente>, val subtitulos:List<String>,
    val destinoSabr:String?, val configuracion:String?, val cpn:String?=null, val atrUrl:String?=null,
    val playbackUrl:String?=null,val hls:String?=null)
internal fun interface FuentePrincipal {
    fun ficha(id:String):FichaFuente
}
internal const val AVISO_EDAD = "Este video requiere verificar la edad"

internal fun requiereEdad(estado: String, motivo: String): Boolean {
    if (estado == "AGE_CHECK_REQUIRED" || estado == "AGE_VERIFICATION_REQUIRED") return true
    if (estado !in setOf("LOGIN_REQUIRED", "UNPLAYABLE", "CONTENT_CHECK_REQUIRED")) return false
    val texto = motivo.lowercase()
    return listOf("confirma tu edad", "confirmar tu edad", "verifica tu edad", "verificar tu edad",
        "confirm your age", "verify your age").any { it in texto }
}

internal class RechazoFuente(val porEdad: Boolean = false) : IOException("La fuente no permite reproducir este contenido")
internal class FichaIncompleta : IOException("La fuente devolvió información incompleta")

internal object Fichas {
    fun leer(id:String, texto:String, cpn:String?=null):FichaFuente {
        val r=try { JSONObject(texto) } catch (_:org.json.JSONException) { throw FichaIncompleta() }
        val estado=r.optJSONObject("playabilityStatus")?.optString("status").orEmpty()
        if(estado.isBlank()) throw FichaIncompleta()
        if(estado!="OK") throw RechazoFuente(requiereEdad(estado,
            r.optJSONObject("playabilityStatus")?.optString("reason").orEmpty()))
        val v=r.optJSONObject("videoDetails") ?: throw FichaIncompleta()
        if(v.optString("videoId")!=id || v.optString("title").isBlank()) throw FichaIncompleta()
        val s=r.optJSONObject("streamingData")
        val pistas=buildList {
            for(k in listOf("formats","adaptiveFormats")) {
                val a=s?.optJSONArray(k) ?: continue
                for(i in 0 until a.length().coerceAtMost(256)) {
                    val f=a.optJSONObject(i) ?: continue
                    val itag=f.optInt("itag")
                    val mime=f.optString("mimeType")
                    if(itag>0 && mime.isNotBlank()) add(PistaFuente(itag,mime,f.optLong("bitrate"),
                        f.optJSONObject("audioTrack")?.optString("id"),f.optLong("lastModified"),
                        f.optString("xtags"),k=="adaptiveFormats",f.optInt("width"),f.optInt("height")))
                }
            }
        }
        val cc=r.optJSONObject("captions")?.optJSONObject("playerCaptionsTracklistRenderer")?.optJSONArray("captionTracks")
        val idiomas=(0 until (cc?.length() ?: 0).coerceAtMost(128)).mapNotNull {
            cc?.optJSONObject(it)?.optString("languageCode")?.takeIf(String::isNotBlank)
        }
        val cfg=r.optJSONObject("playerConfig")?.optJSONObject("mediaCommonConfig")
            ?.optJSONObject("mediaUstreamerRequestConfig")?.optString("videoPlaybackUstreamerConfig")
        val atr=r.optJSONObject("playbackTracking")?.optJSONObject("atrUrl")?.optString("baseUrl")
            ?.takeIf { it.startsWith("https://") }
        val pb=r.optJSONObject("playbackTracking")?.optJSONObject("videostatsPlaybackUrl")?.optString("baseUrl")
            ?.takeIf { it.startsWith("https://") }
        return FichaFuente(id,v.getString("title"),v.optString("author"),v.optString("lengthSeconds").toLongOrNull(),
            v.optBoolean("isLive"),pistas,idiomas,s?.optString("serverAbrStreamingUrl")?.takeIf { it.startsWith("https://") },
            cfg?.takeIf(String::isNotBlank),cpn,atr,pb,s?.optString("hlsManifestUrl")?.takeIf { it.startsWith("https://") })
    }
}

// Solo lectura. No comparte el cliente de cuenta ni sigue redirecciones.
internal class FichaDirecta(private val traza:TrazaSesion,private val mweb:Boolean=BuildConfig.ENSAYO_MWEB,private val preparar:(String,String)->String) : FuentePrincipal {
    private val http=RecetaSesion.actual.get()?.http ?: OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .retryOnConnectionFailure(false).callTimeout(10,TimeUnit.SECONDS).build()

    override fun ficha(id:String):FichaFuente {
        require(Regex("[a-zA-Z0-9_-]{11}").matches(id))
        val receta = RecetaSesion.actual.get()

        val ver = if (mweb) traza.versionMovil ?: PoTokenPropio.MWEB_CLIENT_VERSION
            else receta?.clientVersionVivo?.takeIf { it.isNotBlank() } ?: PoTokenPropio.WEB_CLIENT_VERSION
        val cpn=AtestacionReproduccion.generarCpn()
        val cliente=JSONObject()
            .put("clientName", if (mweb) PoTokenPropio.MWEB_CLIENT_NAME else "WEB")
            .put("clientVersion", ver)
            .put("hl","es").put("gl","CO")
        if (mweb) cliente.put("userAgent", PoTokenPropio.userAgentMweb()).put("timeZone","UTC").put("utcOffsetMinutes",0)
        val base=JSONObject().put("context",JSONObject().put("client",cliente))
            .put("contentCheckOk",true).put("racyCheckOk",true).put("videoId",id).put("cpn",cpn)
        PoTokenPropio.obtenerSignatureTimestamp()?.let { sts ->
            base.put("playbackContext",JSONObject().put("contentPlaybackContext",JSONObject().put("html5Preference","HTML5_PREF_WANTS").put("signatureTimestamp",sts)))
        }
        val json=preparar(id,base.toString())
        val origen = if (mweb) "https://m.youtube.com" else "https://www.youtube.com"
        val referer = if (mweb) "https://m.youtube.com/watch?v=$id" else receta?.refererWatch
        val peticion=Request.Builder().url("https://www.youtube.com/youtubei/v1/player?prettyPrint=false")
            .header("User-Agent", if (mweb) PoTokenPropio.userAgentMweb() else PoTokenPropio.userAgentUnificado())
            .header("Origin", origen)
            .header("X-YouTube-Client-Name", if (mweb) PoTokenPropio.MWEB_CLIENT_ID.toString() else "1")
            .header("X-YouTube-Client-Version",ver)
            .apply {
                referer?.let { header("Referer", it) }
                (if(mweb) traza.visitante else receta?.visitorDataVivo)?.takeIf { it.isNotBlank() }?.let { header("X-Goog-Visitor-Id", it) }
            }
            .post(json.toRequestBody("application/json".toMediaType())).build()
        for(intento in 0..1) {
            try {
                traza.paso("player")
                http.newCall(peticion).execute().use { r ->
                    traza.http(r.code)
                    if(r.code in 500..599) throw IOException("Fuente no disponible temporalmente")
                    if(mweb && r.code==403) throw ProtocoloInvalido("http_403")
                    if(!r.isSuccessful) throw RechazoFuente()
                    val limite=2L*1024*1024
                    val cuerpo=r.peekBody(limite+1)
                    if(cuerpo.contentLength()>limite) throw FichaIncompleta()
                    val texto=cuerpo.string()
                    val estado=JSONObject(texto).optJSONObject("playabilityStatus")?.optString("status")
                    traza.paso(when(estado) {
                        "OK","LOGIN_REQUIRED","UNPLAYABLE","ERROR","CONTENT_CHECK_REQUIRED","AGE_CHECK_REQUIRED" -> estado
                        else -> "estado_desconocido"
                    })
                    return Fichas.leer(id,texto,cpn)
                }
            } catch(e:IOException) {
                if(e is RechazoFuente || e is FichaIncompleta || intento==1 || Thread.currentThread().isInterrupted) throw e
                Thread.sleep(500)
            }
        }
        throw FichaIncompleta()
    }
}

internal object EnsayoFicha {
    private val iniciado=java.util.concurrent.atomic.AtomicBoolean()
    fun observar(id:String, carpeta:java.io.File?) {
        if(carpeta==null || !iniciado.compareAndSet(false,true)) return
        Thread {
            val inicio=android.os.SystemClock.elapsedRealtime()
            val traza=TrazaSesion()
            val receta = if (BuildConfig.ENSAYO_RECETA) RecetaSesion() else null
            RecetaSesion.actual.set(receta)
            val estado=try {
                receta?.cargarPaginaWatch(id, traza)
                var prueba:String?=null
                var visitantePar:String?=null
                val tokenRef = arrayOfNulls<org.schabi.newpipe.extractor.services.youtube.PoTokenResult>(1)
                val fuente:FuentePrincipal=FichaDirecta(traza) { video,base ->
                    val token=PoTokenPropio.observarSesion(video,traza)
                    tokenRef[0] = token
                    prueba=if (BuildConfig.ENSAYO_LIBRE || BuildConfig.ENSAYO_MWEB) token?.streamingDataPoToken ?: token?.playerRequestPoToken
                        else token?.playerRequestPoToken ?: token?.streamingDataPoToken
                    val visitante=traza.visitante?.takeIf { it.isNotBlank() } ?: throw FichaIncompleta()
                    if (token != null && !token.visitorData.isNullOrBlank() && token.visitorData != visitante) {
                        traza.visitante = token.visitorData
                        traza.paso("vinculo_corregido")
                    }
                    visitantePar = traza.visitante
                    if(token!=null) PoTokenPropio.inyectarEnPlayerRequest(base,token)
                    else {
                        traza.paso("solo_metadatos")
                        JSONObject(base).apply {
                            getJSONObject("context").getJSONObject("client").put("visitorData",visitante)
                        }.toString()
                    }
                }
                val f=fuente.ficha(id)
                val vinculoValido = !visitantePar.isNullOrBlank() &&
                    visitantePar == traza.visitante &&
                    f.id == id &&
                    !f.cpn.isNullOrBlank()
                traza.paso(if (vinculoValido) "vinculo_ok" else "vinculo_incompleto")
                if(BuildConfig.ENSAYO_SABR && !prueba.isNullOrBlank() && !f.directo &&
                    f.destinoSabr!=null && f.configuracion!=null && f.duracion!=null) {
                    traza.paso("sabr")
                    EnsayoSabr.medir(f,requireNotNull(prueba),carpeta,traza,visitantePar)
                }
                receta?.let { traza.paso("cookies_n_"+it.cantidadCookies()) }
                "ficha OK pistas="+f.pistas.size+" destino="+(f.destinoSabr!=null)+" config="+(f.configuracion!=null)
            } catch(_:RechazoFuente) { "rechazo" }
              catch(e:ProtocoloInvalido) {
                  receta?.let { traza.paso("cookies_n_"+it.cantidadCookies()) }
                  "sabr_"+e.fase
              }
              catch(_:FichaIncompleta) { "incompleta" }
              catch(e:Exception) { traza.fallo(e); "error de consulta" }
            RecetaSesion.actual.remove()
            traza.visitante=null
            runCatching { java.io.File(carpeta,"ensayo-ficha.txt").writeText(traza.resumen()+" "+estado+" ms="+(android.os.SystemClock.elapsedRealtime()-inicio)) }
        }.start()
    }
}
