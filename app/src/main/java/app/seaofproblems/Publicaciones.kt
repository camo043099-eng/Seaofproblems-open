package app.seaofproblems

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/** Publicación de la comunidad de un canal (texto e imagen opcional). */
class Publicacion(val autor: String, val texto: String, val hace: String, val likes: String, val comentarios: String, val imagenes: List<String>, val avatar: String?, val id: String = "", val params: String? = null) {
    val imagen: String? get() = imagenes.firstOrNull()
}

/** Comentario (o respuesta, nivel 1) de una publicación. */
class ComentarioPost(val id: String, val autor: String, val avatar: String?, val texto: String, val hace: String, val likes: String, val respuestas: String, val tokenInicial: String?) {
    var tokenRespuestas: String? = tokenInicial
    var abierto = false
    var nivel = 0
    var padre: ComentarioPost? = null
}

class PaginaComentarios(val items: List<ComentarioPost>, val siguiente: String?)

/** Lectura de publicaciones de un canal con la API interna; funciona sin cuenta (si la fuente lo permite). null = la fuente no las entregó. */
object Publicaciones {
    private val http = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(25, TimeUnit.SECONDS).build()
    private const val UA = "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"

    private fun texto(o: JSONObject?): String {
        o ?: return ""
        o.optString("simpleText").takeIf { it.isNotBlank() }?.let { return it }
        val r = o.optJSONArray("runs") ?: return ""
        return (0 until r.length()).joinToString("") { r.optJSONObject(it)?.optString("text") ?: "" }
    }

    private fun recorrer(n: Any?, f: (String, Any?) -> Unit) {
        when (n) {
            is JSONObject -> for (k in n.keys()) { val v = n.opt(k); f(k, v); recorrer(v, f) }
            is JSONArray -> for (i in 0 until n.length()) recorrer(n.opt(i), f)
        }
    }

    private fun llamar(punto: String, cuerpo: JSONObject): JSONObject? = try {
        cuerpo.put("context", JSONObject().put("client", JSONObject().put("clientName", "WEB").put("clientVersion", "2.20250310.01.00").put("hl", "es-419").put("gl", "CO")))
        val req = Request.Builder().url("https://www.youtube.com/youtubei/v1/$punto?prettyPrint=false").header("User-Agent", UA)
            .header("Origin", "https://www.youtube.com").post(cuerpo.toString().toRequestBody("application/json".toMediaType())).build()
        http.newCall(req).execute().use { r -> if (!r.isSuccessful) null else JSONObject(r.body?.string() ?: return@use null) }
    } catch (_: Throwable) { null }

    private fun primerToken(j: JSONObject): String? {
        var tk: String? = null
        recorrer(j) { k, v -> if (tk == null && k == "continuationCommand" && v is JSONObject) tk = v.optString("token").takeIf { it.isNotBlank() } }
        return tk
    }

    /** Ficha de la publicación → su sección de comentarios: devuelve el token de la primera página de comentarios. */
    fun tokenComentarios(params: String): String? {
        val d = llamar("browse", JSONObject().put("browseId", "FEpost_detail").put("params", params)) ?: return null
        val c1 = llamar("browse", JSONObject().put("continuation", primerToken(d) ?: return null)) ?: return null
        return primerToken(c1)
    }

    /** Una página de comentarios (o de respuestas de un hilo) a partir de su token. */
    fun comentarios(token: String): PaginaComentarios? {
        val j = llamar("browse", JSONObject().put("continuation", token)) ?: return null
        // entidades de los comentarios (texto, autor, conteos) por su clave
        val ent = HashMap<String, JSONObject>()
        val muts = j.optJSONObject("frameworkUpdates")?.optJSONObject("entityBatchUpdate")?.optJSONArray("mutations")
        if (muts != null) for (i in 0 until muts.length()) {
            val p = muts.optJSONObject(i)?.optJSONObject("payload")?.optJSONObject("commentEntityPayload") ?: continue
            ent[p.optString("key")] = p
        }
        val elementos = ArrayList<JSONObject>()
        val fin = j.optJSONArray("onResponseReceivedEndpoints")
        if (fin != null) for (i in 0 until fin.length()) {
            val e = fin.optJSONObject(i) ?: continue
            val a = e.optJSONObject("appendContinuationItemsAction") ?: e.optJSONObject("reloadContinuationItemsCommand") ?: continue
            val arr = a.optJSONArray("continuationItems") ?: continue
            for (k in 0 until arr.length()) arr.optJSONObject(k)?.let { elementos.add(it) }
        }
        fun tokenDe(c: JSONObject?) = c?.optJSONObject("continuationEndpoint")?.optJSONObject("continuationCommand")?.optString("token")?.takeIf { it.isNotBlank() }
        fun construir(clave: String, tokenResp: String?): ComentarioPost? {
            val p = ent[clave] ?: return null
            val prop = p.optJSONObject("properties")
            val autor = p.optJSONObject("author")
            val tool = p.optJSONObject("toolbar")
            return ComentarioPost(
                prop?.optString("commentId") ?: "", autor?.optString("displayName") ?: "", autor?.optString("avatarThumbnailUrl")?.takeIf { it.isNotBlank() },
                prop?.optJSONObject("content")?.optString("content") ?: "", prop?.optString("publishedTime") ?: "",
                tool?.optString("likeCountNotliked") ?: "", tool?.optString("replyCount") ?: "", tokenResp
            )
        }
        val out = ArrayList<ComentarioPost>()
        var siguiente: String? = null
        for (el in elementos) {
            val hilo = el.optJSONObject("commentThreadRenderer")
            if (hilo != null) {
                val clave = hilo.optJSONObject("commentViewModel")?.optJSONObject("commentViewModel")?.optString("commentKey") ?: continue
                val tr = hilo.optJSONObject("replies")?.optJSONObject("commentRepliesRenderer")?.optJSONArray("contents")?.optJSONObject(0)?.optJSONObject("continuationItemRenderer")
                construir(clave, tokenDe(tr))?.let { out.add(it) }
                continue
            }
            val vm = el.optJSONObject("commentViewModel")?.optJSONObject("commentViewModel")
            if (vm != null) { construir(vm.optString("commentKey"), null)?.let { it.nivel = 1; out.add(it) }; continue }
            el.optJSONObject("continuationItemRenderer")?.let { siguiente = tokenDe(it) ?: siguiente }
        }
        return PaginaComentarios(out, siguiente)
    }

    fun deCanal(canalId: String): List<Publicacion>? = try {
        val cuerpo = JSONObject().put("browseId", canalId).put("params", "Egljb21tdW5pdHnyBgQKAkoA").put("context",
            JSONObject().put("client", JSONObject().put("clientName", "WEB").put("clientVersion", "2.20250310.01.00").put("hl", "es-419").put("gl", "CO")))
        val req = Request.Builder().url("https://www.youtube.com/youtubei/v1/browse?prettyPrint=false").header("User-Agent", UA)
            .header("Origin", "https://www.youtube.com").post(cuerpo.toString().toRequestBody("application/json".toMediaType())).build()
        http.newCall(req).execute().use { r ->
            if (!r.isSuccessful) return@use null
            val j = JSONObject(r.body?.string() ?: return@use null)
            val out = ArrayList<Publicacion>()
            recorrer(j) { k, v ->
                if (k == "backstagePostRenderer" && v is JSONObject) {
                    val imagenes = ArrayList<String>()
                    recorrer(v.optJSONObject("backstageAttachment")) { kk, vv ->
                        if (kk == "thumbnails" && vv is JSONArray && vv.length() > 0) imagenes.add(vv.optJSONObject(vv.length() - 1)?.optString("url") ?: "")
                    }
                    val av = v.optJSONObject("authorThumbnail")?.optJSONArray("thumbnails")?.let { it.optJSONObject(it.length() - 1)?.optString("url") }
                    val coment = texto(v.optJSONObject("actionButtons")?.optJSONObject("commentActionButtonsRenderer")?.optJSONObject("replyButton")?.optJSONObject("buttonRenderer")?.optJSONObject("text"))
                    val ep = v.optJSONObject("actionButtons")?.optJSONObject("commentActionButtonsRenderer")?.optJSONObject("replyButton")?.optJSONObject("buttonRenderer")?.optJSONObject("navigationEndpoint")?.optJSONObject("browseEndpoint")
                    val paramsPost = ep?.optString("params")?.takeIf { it.isNotBlank() }
                    out.add(Publicacion(texto(v.optJSONObject("authorText")), texto(v.optJSONObject("contentText")), texto(v.optJSONObject("publishedTimeText")),
                        texto(v.optJSONObject("voteCount")), coment, imagenes.filter { it.isNotBlank() }.map { if (it.startsWith("//")) "https:$it" else it }.distinct(), av, v.optString("postId"), paramsPost))
                }
            }
            if (out.isEmpty()) null else out
        }
    } catch (_: Throwable) { null }
}
