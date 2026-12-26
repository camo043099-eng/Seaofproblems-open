package app.seaofproblems

import android.util.Base64
import java.io.File

/** Ensayo de transporte, nunca sustituye el reproductor. Se corta a los 75 s de medios. */
internal object EnsayoSabr {
    fun medir(
        f:FichaFuente,
        prueba:String,
        carpeta:File,
        traza:TrazaSesion,
        visitante:String?=null,
        salidaMs:LongArray?=null
    ) {
        fun pista(tipo:String):FormatoSabr {
            val p=f.pistas.filter { it.adaptativa && it.mime.startsWith(tipo) && it.tasa>0 }
                .minByOrNull { it.tasa } ?: throw ProtocoloInvalido("sin_pista")
            return FormatoSabr(p.itag,p.modificado,p.etiquetas)
        }
        fun bytes(s:String):ByteArray {
            comprobarSabr(s.length in 1..87384,"configuracion")
            return Base64.decode(s,Base64.URL_SAFE or Base64.NO_WRAP)
        }
        val formatos=listOf(pista("audio/mp4"),pista("video/mp4"))
        val fin=minOf(75000L,requireNotNull(f.duracion)*1000)
        val mweb = BuildConfig.ENSAYO_MWEB
        val libre = !mweb && BuildConfig.ENSAYO_LIBRE
        val ver = if (mweb) PoTokenPropio.MWEB_CLIENT_VERSION
            else RecetaSesion.actual.get()?.clientVersionVivo?.takeIf { it.isNotBlank() } ?: PoTokenPropio.WEB_CLIENT_VERSION
        if (mweb) traza.paso("mweb_sabr")
        val sesion=SesionSabr(f.id,formatos,bytes(requireNotNull(f.configuracion)),bytes(prueba),carpeta,
            clienteId = if (mweb) PoTokenPropio.MWEB_CLIENT_ID else 1L,
            clienteVer = ver,
            visionOs = libre,
            traza = traza,
            alPendienteAtestacion = if (!visitante.isNullOrBlank()) {
                { PoTokenPropio.reemitirConMismoVisitante(f.id, visitante, traza, usarVideoToken = libre || mweb) }
            } else null
        ) { parte,archivo ->
            verificarMp4(archivo,parte.inicio)
        }
        val ctx=PoTokenPropio.obtenerContexto()
        if (BuildConfig.ENSAYO_RECETA && f.playbackUrl != null && f.cpn != null) {
            runCatching {
                val sep = if (f.playbackUrl.contains('?')) '&' else '?'
                val pbReq = okhttp3.Request.Builder()
                    .url("${f.playbackUrl}${sep}cpn=${f.cpn}&ver=2")
                    .header("User-Agent", PoTokenPropio.userAgentUnificado())
                    .header("Origin", if (mweb) "https://m.youtube.com" else "https://www.youtube.com")
                    .header("Referer", if (mweb) "https://m.youtube.com/watch?v=${f.id}" else (RecetaSesion.actual.get()?.refererWatch ?: "https://www.youtube.com/"))
                    .get().build()
                RecetaSesion.clienteActual().newCall(pbReq).execute().use { r -> traza.paso("pb_${r.code}") }
            }.onFailure { traza.paso("pb_err") }
        }
        if(ctx!=null && f.atrUrl!=null && f.cpn!=null && !visitante.isNullOrBlank()) {
            AtestacionReproduccion.atestar(ctx,f.id,f.cpn,visitante,f.atrUrl,traza)
        }
        val orig=requireNotNull(f.destinoSabr)
        val destino=try {
            val d=ResolvedorN.transformarUrl(orig)
            traza.paso(if(d!=orig) "n_ok" else "n_igual")
            d
        } catch(_:Throwable) {
            traza.paso("n_err")
            orig
        }
        val uaSabr = when {
            mweb -> PoTokenPropio.userAgentMweb()
            libre -> "com.google.visionos.youtube/1.02(RealityDevice14,1; U; CPU visionOS 25_6_0 like Mac OS X; GB)"
            else -> PoTokenPropio.USER_AGENT_WEB
        }
        val origenSabr = if (mweb) "https://m.youtube.com" else "https://www.youtube.com"
        val red=RedSabr(destino, uaSabr, origenSabr, "$origenSabr/")
        val inicio=android.os.SystemClock.elapsedRealtime()
        try {
            ClienteSabr(red,sesion).use { cliente ->
                cliente.reproducir(fin,{
                    comprobarSabr(android.os.SystemClock.elapsedRealtime()-inicio<90000,"plazo")
                    sesion.hasta()
                })
            }
        } finally {
            val h = sesion.hasta()
            if (salidaMs != null && salidaMs.isNotEmpty()) salidaMs[0] = h
            traza.paso("medios_ms_"+h)
        }
    }

    internal fun verificarMp4(archivo:File,inicio:Boolean) {
        java.io.RandomAccessFile(archivo,"r").use { f ->
            var indice=false
            var medios=false
            var cajas=0
            while(f.filePointer<f.length()) {
                val pos=f.filePointer
                comprobarSabr(++cajas<=4096 && f.length()-pos>=8,"mp4")
                val largo=f.readInt().toLong() and 0xffffffffL
                val tipo=f.readInt()
                val n=when(largo) {
                    0L -> f.length()-pos
                    1L -> f.readLong()
                    else -> largo
                }
                comprobarSabr(n>f.filePointer-pos && n<=f.length()-pos,"mp4")
                if(tipo==if(inicio) 0x6d6f6f76 else 0x6d6f6f66) indice=true // moov o moof
                if(tipo==0x6d646174) medios=true // mdat
                f.seek(pos+n)
            }
            comprobarSabr(indice && (inicio || medios),"mp4_incompleto")
        }
    }
}
