package app.seaofproblems

import org.json.JSONArray
import org.json.JSONObject
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Solo datos de la fuente. Sin estado de sesión ni tipos del reproductor. */
internal object ExtractorPropio {
    data class Fila(val id:String, val titulo:String, val autor:String, val segundos:Long, val imagen:String?)
    data class Pagina(val filas:List<Fila>, val cursor:String?)
    class Formato(val datos:JSONObject, val separado:Boolean, val url:String) {
        val audio = datos.getString("mimeType").startsWith("audio/")
        val alto = datos.optInt("height")
    }
    class Ficha(val estado:String, val fila:Fila?, val formatos:List<Formato>)

    private fun JSONArray?.objetos() = sequence {
        val a = this@objetos ?: return@sequence
        for (i in 0 until a.length()) a.optJSONObject(i)?.let { yield(it) }
    }
    private fun JSONObject.ruta(vararg nombres:String):JSONObject? =
        nombres.fold(this as JSONObject?) { o,k -> o?.optJSONObject(k) }
    private fun JSONObject.texto(k:String):String {
        val obj = optJSONObject(k) ?: return optString(k,"")
        return obj.optString("simpleText").ifBlank { obj.optString("content") }
            .ifBlank { obj.optJSONArray("runs").objetos().joinToString("") { it.optString("text") } }
    }
    private fun JSONObject.imagen():String? {
        val mini = ruta("thumbnail","musicThumbnailRenderer","thumbnail") ?: optJSONObject("thumbnail")
        val fotos = mini?.optJSONArray("thumbnails")
            ?: ruta("contentImage","thumbnailViewModel","image")?.optJSONArray("sources")
        return fotos.objetos().filter { it.optString("url").startsWith("https://") }
            .minByOrNull { kotlin.math.abs(it.optInt("width") - 360) }?.optString("url")
    }
    private val reloj = Regex("""\b(?:\d{1,3}:)?\d{1,2}:\d{2}\b""")
    private val identificador = Regex("[a-zA-Z0-9_-]{11}")
    private fun fila(o:JSONObject):Fila? {
        val id = o.optString("videoId").ifEmpty { o.optString("contentId") }
            .ifEmpty { o.ruta("playlistItemData")?.optString("videoId").orEmpty() }
        if (!identificador.matches(id)) return null
        val columnas = o.optJSONArray("flexColumns").objetos()
            .mapNotNull { it.optJSONObject("musicResponsiveListItemFlexColumnRenderer") }.toList()
        val meta = o.ruta("metadata","lockupMetadataViewModel")
        if (meta != null && o.optString("contentType") != "LOCKUP_CONTENT_TYPE_VIDEO") return null
        val titulo = (meta ?: columnas.firstOrNull() ?: o).texto(if (columnas.isEmpty()) "title" else "text")
        if (titulo.isBlank()) return null
        val autor = columnas.getOrNull(1)?.ruta("text")?.optJSONArray("runs")?.optJSONObject(0)?.texto("text")
            ?: meta?.ruta("metadata","contentMetadataViewModel")?.optJSONArray("metadataRows")
                ?.optJSONObject(0)?.optJSONArray("metadataParts")?.optJSONObject(0)?.texto("text")
            ?: listOf("ownerText","shortBylineText","longBylineText","author").firstNotNullOfOrNull {
                o.texto(it).takeIf(String::isNotBlank)
            }.orEmpty()
        val tiempo = o.texto("lengthText").ifBlank {
            if (meta != null) o.ruta("contentImage","thumbnailViewModel")?.optJSONArray("overlays")?.toString().orEmpty()
            else columnas.drop(1).flatMap { it.optJSONObject("text")?.optJSONArray("runs").objetos().toList() }
                .joinToString(" ") { it.optString("text") }
        }
        val seg = reloj.findAll(tiempo).lastOrNull()?.value?.split(':')?.fold(0L) { s,n -> s*60+n.toLong() }
            ?: o.optLong("lengthSeconds",-1L)
        return Fila(id,titulo,autor,seg,o.imagen())
    }
    fun pagina(json:JSONObject, excluir:String?=null):Pagina {
        val resultado = linkedMapOf<String,Fila>()
        var cursor:String? = null
        var presupuesto = 30000
        fun visitar(n:Any?, nivel:Int) {
            if (nivel>40 || --presupuesto<0 || resultado.size>=100) return
            when (n) {
                is JSONArray -> for(i in 0 until n.length()) visitar(n.opt(i),nivel+1)
                is JSONObject -> for(k in n.keys()) when(k) {
                    "videoRenderer","compactVideoRenderer","musicResponsiveListItemRenderer",
                    "playlistPanelVideoRenderer","playlistVideoRenderer","lockupViewModel" ->
                        n.optJSONObject(k)?.let { fila(it) }?.takeIf { it.id!=excluir }?.let { resultado.putIfAbsent(it.id,it) }
                    "continuationItemRenderer" -> cursor = n.ruta(k,"continuationEndpoint","continuationCommand")
                        ?.optString("token")?.takeIf(String::isNotBlank) ?: cursor
                    "nextContinuationData" -> cursor = n.ruta(k)?.optString("continuation")?.takeIf(String::isNotBlank) ?: cursor
                    "menu","adSlotRenderer","promotedVideoRenderer","responseContext","playerOverlays","engagementPanels","frameworkUpdates" -> Unit
                    else -> visitar(n.opt(k),nivel+1)
                }
            }
        }
        visitar(json,0)
        return Pagina(resultado.values.toList(),cursor)
    }
    fun ficha(json:JSONObject,id:String):Ficha {
        val estado = json.ruta("playabilityStatus")?.optString("status")
            ?.takeIf { it in setOf("OK","UNPLAYABLE","LOGIN_REQUIRED","ERROR") } ?: "OTRO"
        val detalle = json.ruta("videoDetails")?.let { fila(it) }?.takeIf { it.id==id }
        val datos = json.ruta("streamingData")
        if (estado!="OK" || detalle==null || datos==null) return Ficha(estado,detalle,emptyList())
        val pistas = mutableListOf<Formato>()
        for(k in listOf("formats","adaptiveFormats")) for (f in datos.optJSONArray(k).objetos()) {
            val u = f.optString("url").toHttpUrlOrNull() ?: continue
            if (!u.isHttps || !u.host.endsWith(".googlevideo.com") || u.port!=443 ||
                u.username.isNotEmpty() || u.password.isNotEmpty() || f.has("drmFamilies") ||
                f.has("signatureCipher") || f.has("cipher") || f.optInt("itag")<=0) continue
            if (f.optString("mimeType").substringBefore(';') !in setOf("audio/mp4","audio/webm","video/mp4","video/webm")) continue
            if (k=="adaptiveFormats" && (!f.has("initRange") || !f.has("indexRange"))) continue
            pistas.add(Formato(f,k=="adaptiveFormats",f.getString("url")))
        }
        return Ficha(estado,detalle,pistas)
    }
}
