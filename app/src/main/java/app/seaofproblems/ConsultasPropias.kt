package app.seaofproblems

import app.seaofproblems.data.Http
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

internal object ConsultasPropias {
    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    private fun pedir(ruta:String, cuerpo:JSONObject, musica:Boolean=false,
                      preparar:(String)->String={it}):JSONObject {
        val origen = if (musica) "https://music.youtube.com" else "https://www.youtube.com"
        val version = if (musica) "1.20250310.01.00" else PoTokenPropio.WEB_CLIENT_VERSION
        val cliente = JSONObject().put("clientName",if (musica) "WEB_REMIX" else "WEB")
            .put("clientVersion", version)
            .put("hl", if (musica) "es-419" else "es").put("gl","CO")
        cuerpo.put("context",JSONObject().put("client",cliente))
        val req = Request.Builder().url("$origen/youtubei/v1/$ruta?prettyPrint=false")
            .header("User-Agent", PoTokenPropio.USER_AGENT_WEB)
            .header("Origin",origen)
            .post(preparar(cuerpo.toString()).toRequestBody(JSON_MEDIA)).build()
        return Http.cliente.newCall(req).execute().use { r ->
            if (!r.isSuccessful) error("http_${r.code}")
            val fuente = requireNotNull(r.body).source()
            if (fuente.request(4L*1024*1024+1)) error("tamano")
            JSONObject(fuente.readUtf8())
        }
    }
    fun buscar(texto:String,musica:Boolean,cursor:String?=null):ExtractorPropio.Pagina {
        val datos = if (cursor!=null) JSONObject().put("continuation",cursor)
            else JSONObject().put("query",texto).put("params",if(musica) HermanoMusical.FILTRO_CANCIONES else "EgIQAQ==")
        return ExtractorPropio.pagina(pedir("search",datos,musica))
    }
    fun siguientes(id:String,musica:Boolean):ExtractorPropio.Pagina {
        val datos = JSONObject().put("videoId",id)
        if (musica) datos.put("playlistId","RD$id")
        return ExtractorPropio.pagina(pedir("next",datos),id)
    }
    fun ficha(id:String,preparar:(String)->String):ExtractorPropio.Ficha =
        ExtractorPropio.ficha(pedir("player",JSONObject().put("videoId",id),preparar=preparar),id)
}
