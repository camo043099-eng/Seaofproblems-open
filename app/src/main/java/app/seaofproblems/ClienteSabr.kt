package app.seaofproblems

import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.io.Closeable
import java.io.InputStream
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

internal interface TransporteSabr:Closeable {
    fun post(datos:ByteArray, recibir:(InputStream)->Unit)
}

/** Solo destinos HTTPS de la ficha directa. No hereda cookies ni acepta redirecciones. */
internal class RedSabr(
    destino:String,
    private val userAgent:String=PoTokenPropio.USER_AGENT_WEB,
    private val origin:String="https://www.youtube.com",
    private val referer:String="https://www.youtube.com/",
    private val uhd:Boolean=false
):TransporteSabr {
    private val url=destino.toHttpUrl().also {
        require(it.isHttps && it.port==443 && it.host.endsWith(".googlevideo.com") &&
            it.username.isEmpty() && it.password.isEmpty() && it.encodedPath=="/videoplayback")
    }
    private val cliente=RecetaSesion.actual.get()?.http ?: OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .callTimeout(20,TimeUnit.SECONDS).retryOnConnectionFailure(false).build()
    private val actual=AtomicReference<Call?>()
    @Volatile private var cerrado=false
    private var rn=0
    override fun post(datos:ByteArray,recibir:(InputStream)->Unit) {
        val urlConParams=url.newBuilder()
            .apply { if(url.queryParameter("ump")==null) addQueryParameter("ump","1") }
            .apply { if(url.queryParameter("sabr")==null) addQueryParameter("sabr","1") }
            .setQueryParameter("rn",(rn++).toString())
            .build()
        val req=Request.Builder().url(urlConParams)
            .header("User-Agent",userAgent)
            .header("Accept","application/vnd.yt-ump")
            .header("Accept-Encoding","identity")
            .header("Origin",origin)
            .header("Referer",referer)
            .post(datos.toRequestBody("application/x-protobuf".toMediaType())).build()
        val llamada=cliente.newCall(req)
        check(actual.compareAndSet(null,llamada))
        try {
            if(cerrado) throw InterruptedException()
            val inicio = System.nanoTime()
            llamada.execute().use {
                val cabecera = System.nanoTime()
                if(!it.isSuccessful) throw ProtocoloInvalido("http_"+it.code)
                val cuerpo=it.body ?: throw ProtocoloInvalido("sin_cuerpo")
                comprobarSabr(cuerpo.contentLength() <= (if (uhd) 80L else 32L)*1024*1024,"respuesta_grande")
                recibir(cuerpo.byteStream())
                val fin = System.nanoTime()
                if (BuildConfig.DEBUG && (rn == 1 || fin - inicio >= 1_000_000_000L)) android.util.Log.i("SopPerfil",
                    "post=$rn cabeceraMs=${(cabecera - inicio) / 1_000_000} cuerpoMs=${(fin - cabecera) / 1_000_000}")
            }
        } finally { actual.set(null) }
    }
    override fun close() {
        cerrado=true
        actual.get()?.cancel()
    }
}

/** Sesión de un solo uso. Cada salto cancela el productor anterior y abre otro desde la posición pedida. */
internal class ClienteSabr(private val red:TransporteSabr,private val sesion:SesionSabr):Closeable {
    @Volatile private var cerrado=false
    private val usado=java.util.concurrent.atomic.AtomicBoolean()
    fun reproducir(duracionMs:Long, posicion:()->Long, esperar:(Long)->Unit={Thread.sleep(it)}) {
        require(duracionMs>0)
        check(usado.compareAndSet(false,true))
        try {
            while(!cerrado && sesion.hasta()<duracionMs) {
                if(Thread.currentThread().isInterrupted) throw InterruptedException()
                val ahora=posicion()
                if(ahora>=duracionMs) break
                if(sesion.hasta()-ahora>12000) {
                    esperar(150)
                    continue
                }
                red.post(sesion.peticion(ahora)) { entrada ->
                    if(cerrado) throw InterruptedException()
                    sesion.recibir(entrada)
                }
                if(!cerrado && sesion.espera>0 && sesion.hasta()<duracionMs) esperar(sesion.espera)
            }
        } finally { close() }
    }
    override fun close() { cerrado=true;red.close() }
}
