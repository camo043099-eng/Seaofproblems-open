package app.seaofproblems

import android.content.Context
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Chat de los directos y de sus repeticiones, con la misma API interna que usa la página web.
 *
 *  · Leer no necesita cuenta. Escribir sí: usa la sesión vinculada (CuentaGoogle) y solo existe en directos.
 *  · Todo es bloqueante: se llama desde hilos secundarios. Ningún fallo se propaga como excepción.
 *  · En una repetición los mensajes traen su instante dentro del video (desdeMs) y se muestran al llegar la reproducción a ese punto.
 */
object ChatEnVivo {
    private const val UA = "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"
    private const val ORIGEN = "https://www.youtube.com"
    private val JSON = "application/json".toMediaType()
    private val http = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(25, TimeUnit.SECONDS).build()

    const val TIPO_TEXTO = 0
    const val TIPO_APORTE = 1      // mensaje o sticker destacado de pago
    const val TIPO_MIEMBRO = 2     // nuevo miembro / hito de membresía

    const val ROL_NORMAL = 0
    const val ROL_MIEMBRO = 1
    const val ROL_MODERADOR = 2
    const val ROL_DUENO = 3

    /** Un trozo del mensaje: texto, o un emoji propio del canal (imagen; en [texto] queda su nombre por si no carga). */
    class Parte(val texto: String, val imagen: String?)

    class Mensaje(
        val id: String, val autor: String, val partes: List<Parte>, val foto: String?,
        val rol: Int, val tipo: Int, val monto: String?, val colorFondo: Int, val desdeMs: Long, val insignia: String? = null
    ) {
        val texto: String get() = partes.joinToString("") { it.texto }
    }

    /** Una forma de ver el chat (en la página: «Chat destacado» / «Chat en directo»). */
    class Opcion(val titulo: String, val token: String, val elegida: Boolean)

    /** Un emoji del selector: uno normal (el propio carácter) o uno propio del canal / de YouTube (imagen; bloqueado si hace falta ser miembro). */
    class Emoji(val id: String, val atajo: String, val imagen: String?, val bloqueado: Boolean)

    class Categoria(val id: String, val titulo: String, val icono: String, val emojis: List<Emoji>, val bloqueada: Boolean, val aviso: String?)

    /** Parte de un mensaje a enviar: texto o un emoji propio (por su identificador). */
    class Segmento(val texto: String?, val emojiId: String?)

    class Chat(val videoId: String, val repeticion: Boolean, inicial: String, val opciones: List<Opcion> = emptyList()) {
        @Volatile var categorias: List<Categoria> = emptyList()
        @Volatile var inicial: String = inicial
        @Volatile var continuacion: String = inicial
        /** Token para ir a un punto cualquiera de la repetición (el inicial puede arrastrar el punto donde se quedó la cuenta). */
        @Volatile var salto: String? = null
        @Volatile var sembrado = false
        fun elegir(o: Opcion) { inicial = o.token; continuacion = o.token; salto = null; sembrado = false }
        @Volatile var paramsEnvio: String? = null   // solo llega con la sesión vinculada y solo en directos
    }

    class Lote(val mensajes: List<Mensaje>, val eliminados: Set<String>, val esperaMs: Long, val terminado: Boolean)

    private fun contexto() = JSONObject().put("client", JSONObject()
        .put("clientName", "WEB").put("clientVersion", "2.20250310.01.00").put("hl", "es-419").put("gl", "CO")
        .put("userAgent", UA)).put("user", JSONObject().put("lockedSafetyMode", false))

    /** POST a la API interna; con la sesión vinculada (si la hay) va con ella, si no, como visitante. null si falla. */
    private fun post(ctx: Context, punto: String, cuerpo: JSONObject): JSONObject? = try {
        cuerpo.put("context", contexto())
        val b = Request.Builder().url("$ORIGEN/youtubei/v1/$punto?prettyPrint=false")
            .header("User-Agent", UA).header("Origin", ORIGEN).header("X-Origin", ORIGEN)
            .header("X-Youtube-Client-Name", "1").header("X-Youtube-Client-Version", "2.20250310.01.00")
        CuentaGoogle.sesionParaReproducir(ctx)?.let { (cookie, auth) ->
            b.header("Cookie", cookie).header("Authorization", auth).header("X-Goog-AuthUser", "0")
        }
        http.newCall(b.post(cuerpo.toString().toRequestBody(JSON)).build()).execute().use { r ->
            if (!r.isSuccessful) null else JSONObject(r.body?.string() ?: return@use null)
        }
    } catch (_: Throwable) { null }

    private fun buscar(n: Any?, clave: String): JSONObject? {
        when (n) {
            is JSONObject -> {
                n.optJSONObject(clave)?.let { return it }
                val it = n.keys()
                while (it.hasNext()) buscar(n.opt(it.next()), clave)?.let { r -> return r }
            }
            is JSONArray -> for (i in 0 until n.length()) buscar(n.opt(i), clave)?.let { return it }
        }
        return null
    }

    // Dentro del token, el tipo de vista va tras una de estas marcas (directo / repetición)
    private val MARCAS_VISTA = listOf(byteArrayOf(0x82.toByte(), 0x01, 0x0c, 0x08), byteArrayOf(0x72, 0x0c, 0x08))

    private fun decodificar(t: String): ByteArray? = try {
        android.util.Base64.decode(java.net.URLDecoder.decode(t, "UTF-8"), android.util.Base64.URL_SAFE)
    } catch (_: Throwable) { null }

    /** Posición del byte de «tipo de vista» dentro del token, o -1. */
    private fun posicionDe(b: ByteArray): Int {
        for (m in MARCAS_VISTA) for (i in 0..b.size - m.size - 1) if (m.indices.all { b[i + it] == m[it] }) return i + m.size
        return -1
    }

    /** Token principal con el tipo de vista (destacado / directo) del token [opcion]; null si no se puede. */
    private fun variante(principal: String, opcion: String): String? {
        val b = decodificar(principal) ?: return null
        val o = decodificar(opcion) ?: return null
        val ib = posicionDe(b); val io = posicionDe(o)
        if (ib < 0 || io < 0) return null
        b[ib] = o[io]
        return android.util.Base64.encodeToString(b, android.util.Base64.URL_SAFE or android.util.Base64.NO_WRAP).replace("=", "%3D")
    }

    /** Abre el chat de un video: null si no tiene chat (ni en vivo ni de repetición) o no se pudo consultar. */
    fun abrir(ctx: Context, videoId: String): Chat? {
        val j = post(ctx, "next", JSONObject().put("videoId", videoId)) ?: return null
        val lc = buscar(j, "liveChatRenderer") ?: return null
        val token = lc.optJSONArray("continuations")?.optJSONObject(0)?.optJSONObject("reloadContinuationData")
            ?.optString("continuation")?.takeIf { it.isNotBlank() } ?: return null
        val ops = ArrayList<Opcion>()
        val base = token
        val items = lc.optJSONObject("header")?.optJSONObject("liveChatHeaderRenderer")?.optJSONObject("viewSelector")
            ?.optJSONObject("sortFilterSubMenuRenderer")?.optJSONArray("subMenuItems")
        if (items != null) for (i in 0 until items.length()) {
            val o = items.optJSONObject(i) ?: continue
            val t = o.optJSONObject("continuation")?.optJSONObject("reloadContinuationData")?.optString("continuation")?.takeIf { it.isNotBlank() } ?: continue
            // El token del selector es corto y no lleva el video: la otra vista se obtiene cambiando el tipo de vista dentro del token principal
            val completo = variante(base, t) ?: t
            ops.add(Opcion(if (o.optString("title").contains("top", true) || o.optString("title").contains("destac", true)) "Chat destacado" else "Chat en directo", completo, o.optBoolean("selected", false)))
        }
        return Chat(videoId, lc.optBoolean("isReplay", false), token, ops)
    }

    /**
     * Pide el siguiente lote. En repetición [posMs] es el punto actual del video; con [reiniciar] se vuelve a empezar desde ese punto
     * (tras un salto). null si la consulta falla.
     */
    fun leer(ctx: Context, chat: Chat, posMs: Long, reiniciar: Boolean = false): Lote? {
        val cuerpo = JSONObject().put("continuation", if (reiniciar) (chat.salto ?: chat.inicial) else chat.continuacion)
        if (chat.repeticion) cuerpo.put("currentPlayerState", JSONObject().put("playerOffsetMs", posMs.coerceAtLeast(0L).toString()))
        val j = post(ctx, if (chat.repeticion) "live_chat/get_live_chat_replay" else "live_chat/get_live_chat", cuerpo) ?: return null
        val c = j.optJSONObject("continuationContents")?.optJSONObject("liveChatContinuation")
            ?: return Lote(emptyList(), emptySet(), 5000, true)

        val mensajes = ArrayList<Mensaje>()
        val eliminados = HashSet<String>()
        fun accion(a: JSONObject, desde: Long) {
            a.optJSONObject("addChatItemAction")?.optJSONObject("item")?.let { leerItem(it, desde)?.let { m -> mensajes.add(m) } }
            (a.optJSONObject("removeChatItemAction") ?: a.optJSONObject("markChatItemAsDeletedAction"))
                ?.optString("targetItemId")?.takeIf { it.isNotBlank() }?.let { eliminados.add(it) }
        }
        val acciones = c.optJSONArray("actions")
        if (acciones != null) for (i in 0 until acciones.length()) {
            val a = acciones.optJSONObject(i) ?: continue
            val rep = a.optJSONObject("replayChatItemAction")
            if (rep != null) {
                val desde = rep.optString("videoOffsetTimeMsec").toLongOrNull() ?: 0L
                val sub = rep.optJSONArray("actions")
                if (sub != null) for (k in 0 until sub.length()) sub.optJSONObject(k)?.let { accion(it, desde) }
            } else accion(a, 0L)
        }

        if (chat.categorias.isEmpty()) leerCategorias(chat, c)
        // Para escribir: el parámetro de envío solo viene si la sesión es válida
        c.optJSONObject("actionPanel")?.optJSONObject("liveChatMessageInputRenderer")?.optJSONObject("sendButton")
            ?.optJSONObject("buttonRenderer")?.optJSONObject("serviceEndpoint")?.optJSONObject("sendLiveChatMessageEndpoint")
            ?.optString("params")?.takeIf { it.isNotBlank() }?.let { chat.paramsEnvio = it }

        var siguiente: String? = null
        var espera = 5000L
        val cs = c.optJSONArray("continuations")
        if (cs != null) for (i in 0 until cs.length()) {
            val o = cs.optJSONObject(i) ?: continue
            for (k in listOf("invalidationContinuationData", "timedContinuationData", "liveChatReplayContinuationData")) {
                val d = o.optJSONObject(k) ?: continue
                d.optString("continuation").takeIf { it.isNotBlank() }?.let { siguiente = it }
                if (k != "liveChatReplayContinuationData") espera = d.optLong("timeoutMs", 5000L).coerceIn(2000L, 8000L)
            }
        }
        if (siguiente != null) chat.continuacion = siguiente!!
        if (chat.repeticion && cs != null) for (i in 0 until cs.length()) {
            cs.optJSONObject(i)?.optJSONObject("playerSeekContinuationData")?.optString("continuation")?.takeIf { it.isNotBlank() }?.let { chat.salto = it }
        }
        // La primera respuesta trae el token de salto: se pide de nuevo ya con él para caer en el punto actual
        if (chat.repeticion && !chat.sembrado && chat.salto != null) { chat.sembrado = true; return leer(ctx, chat, posMs, true) }
        return Lote(mensajes, eliminados, espera, siguiente == null)
    }

    private val ICONOS = mapOf("people" to "😀", "nature" to "🐻", "food" to "🍔", "travel" to "✈️", "activities" to "⚽", "objects" to "💡", "symbols" to "❤️")

    private fun textoSimple(o: JSONObject?): String = o?.optString("simpleText").orEmpty()

    /** Categorías del selector de emojis (con las imágenes del catálogo de la respuesta). Sin sesión vinculada no hay selector. */
    private fun leerCategorias(chat: Chat, c: JSONObject) {
        val panel = c.optJSONObject("actionPanel")?.optJSONObject("liveChatMessageInputRenderer") ?: return
        val picker = panel.optJSONArray("pickers")?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it)?.optJSONObject("emojiPickerRenderer") }.firstOrNull() } ?: return
        val catalogo = HashMap<String, Emoji>()
        val lista = c.optJSONArray("emojis")
        if (lista != null) for (i in 0 until lista.length()) {
            val e = lista.optJSONObject(i) ?: continue
            val id = e.optString("emojiId").takeIf { it.isNotBlank() } ?: continue
            val miniaturas = e.optJSONObject("image")?.optJSONArray("thumbnails")
            val img = miniaturas?.optJSONObject(miniaturas.length() - 1)?.optString("url")?.takeIf { it.isNotBlank() }
            catalogo[id] = Emoji(id, e.optJSONArray("shortcuts")?.optString(0).orEmpty(), img, e.optBoolean("isLocked", false))
        }
        val cats = picker.optJSONArray("categories") ?: return
        val salida = ArrayList<Categoria>()
        for (i in 0 until cats.length()) {
            val o = cats.optJSONObject(i) ?: continue
            val upsell = o.optJSONObject("emojiPickerUpsellCategoryRenderer")
            val r = upsell ?: o.optJSONObject("emojiPickerCategoryRenderer") ?: continue
            val idCat = r.optString("categoryId")
            val titulo = textoSimple(r.optJSONObject("title"))
            val emojis = ArrayList<Emoji>()
            r.optJSONArray("emojiIds")?.let { a -> for (k in 0 until a.length()) catalogo[a.optString(k)]?.let { emojis.add(it) } }
            r.optJSONArray("emojiData")?.let { a -> for (k in 0 until a.length()) a.optJSONObject(k)?.optString("emojiId")?.takeIf { it.isNotBlank() }?.let { emojis.add(Emoji(it, "", null, false)) } }
            if (emojis.isEmpty()) continue
            val icono = ICONOS[idCat] ?: if (r.optString("categoryType") == "CATEGORY_TYPE_GLOBAL" || idCat.startsWith("UCkszU2WH9gy1mb0dV-11UJg")) "▶" else "★"
            val aviso = if (upsell != null) "Únete al canal para usar estos emojis" else null
            salida.add(Categoria(idCat, titulo, icono, emojis, upsell != null, aviso))
        }
        if (salida.isNotEmpty()) chat.categorias = salida
    }

    /** Envía un mensaje al chat del directo. null si salió bien; si no, el aviso en español para la persona. */
    fun enviar(ctx: Context, chat: Chat, segmentos: List<Segmento>): String? {
        val params = chat.paramsEnvio ?: return "Vincula tu cuenta para escribir en el chat."
        val trozos = JSONArray()
        for (g in segmentos) {
            if (g.emojiId != null) trozos.put(JSONObject().put("emojiId", g.emojiId))
            else if (!g.texto.isNullOrEmpty()) trozos.put(JSONObject().put("text", g.texto))
        }
        val cuerpo = JSONObject()
            .put("params", params)
            .put("richMessage", JSONObject().put("textSegments", trozos))
            .put("clientMessageId", "sop${System.currentTimeMillis()}${(Math.random() * 100000).toInt()}")
        val j = post(ctx, "live_chat/send_message", cuerpo) ?: return "No se pudo enviar el mensaje."
        if (j.has("error")) return "El chat no aceptó el mensaje."
        return null
    }

    // ---------------------------------------------------------------- lectura de cada mensaje
    private fun leerItem(item: JSONObject, desde: Long): Mensaje? {
        item.optJSONObject("liveChatTextMessageRenderer")?.let { r ->
            val partes = partesDe(r.optJSONObject("message"))
            if (partes.isEmpty()) return null
            return Mensaje(r.optString("id"), nombreDe(r), partes, fotoDe(r), rolDe(r), TIPO_TEXTO, null, 0, desde, insigniaDe(r))
        }
        item.optJSONObject("liveChatPaidMessageRenderer")?.let { r ->
            return Mensaje(r.optString("id"), nombreDe(r), partesDe(r.optJSONObject("message")), fotoDe(r), rolDe(r), TIPO_APORTE,
                r.optJSONObject("purchaseAmountText")?.optString("simpleText"), r.optLong("bodyBackgroundColor", 0L).toInt(), desde, insigniaDe(r))
        }
        item.optJSONObject("liveChatPaidStickerRenderer")?.let { r ->
            return Mensaje(r.optString("id"), nombreDe(r), listOf(Parte("Sticker", null)), fotoDe(r), rolDe(r), TIPO_APORTE,
                r.optJSONObject("purchaseAmountText")?.optString("simpleText"), r.optLong("backgroundColor", 0L).toInt(), desde, insigniaDe(r))
        }
        item.optJSONObject("liveChatMembershipItemRenderer")?.let { r ->
            val partes = partesDe(r.optJSONObject("headerSubtext")) + Parte(" ", null) + partesDe(r.optJSONObject("message"))
            return Mensaje(r.optString("id"), nombreDe(r), if (partes.all { it.texto.isBlank() }) listOf(Parte("Nuevo miembro", null)) else partes,
                fotoDe(r), ROL_MIEMBRO, TIPO_MIEMBRO, null, 0, desde, insigniaDe(r))
        }
        return null
    }

    private fun nombreDe(r: JSONObject) = r.optJSONObject("authorName")?.optString("simpleText").orEmpty()

    private fun fotoDe(r: JSONObject): String? {
        val t = r.optJSONObject("authorPhoto")?.optJSONArray("thumbnails") ?: return null
        return t.optJSONObject(t.length() - 1)?.optString("url")?.takeIf { it.isNotBlank() }
    }

    private fun rolDe(r: JSONObject): Int {
        val b = r.optJSONArray("authorBadges") ?: return ROL_NORMAL
        var rol = ROL_NORMAL
        for (i in 0 until b.length()) {
            val x = b.optJSONObject(i)?.optJSONObject("liveChatAuthorBadgeRenderer") ?: continue
            when (x.optJSONObject("icon")?.optString("iconType")) {
                "OWNER" -> rol = maxOf(rol, ROL_DUENO)
                "MODERATOR" -> rol = maxOf(rol, ROL_MODERADOR)
                else -> if (x.has("customThumbnail")) rol = maxOf(rol, ROL_MIEMBRO)
            }
        }
        return rol
    }

    /** Insignia de miembro (la imagen que cada canal da a sus miembros), si la hay. */
    private fun insigniaDe(r: JSONObject): String? {
        val b = r.optJSONArray("authorBadges") ?: return null
        for (i in 0 until b.length()) {
            val t = b.optJSONObject(i)?.optJSONObject("liveChatAuthorBadgeRenderer")?.optJSONObject("customThumbnail")?.optJSONArray("thumbnails") ?: continue
            t.optJSONObject(t.length() - 1)?.optString("url")?.takeIf { it.isNotBlank() }?.let { return it }
        }
        return null
    }

    /** Partes de un mensaje: texto, emoji normales como texto y emoji propios del canal como imagen. */
    private fun partesDe(m: JSONObject?): List<Parte> {
        val runs = m?.optJSONArray("runs") ?: return m?.optString("simpleText")?.takeIf { it.isNotBlank() }?.let { listOf(Parte(it, null)) } ?: emptyList()
        val r = ArrayList<Parte>()
        for (i in 0 until runs.length()) {
            val x = runs.optJSONObject(i) ?: continue
            val e = x.optJSONObject("emoji")
            if (e != null) {
                val id = e.optString("emojiId")
                val nombre = e.optJSONArray("shortcuts")?.optString(0)?.takeIf { it.isNotBlank() } ?: ""
                val img = e.optJSONObject("image")?.optJSONArray("thumbnails")?.let { t -> t.optJSONObject(t.length() - 1)?.optString("url")?.takeIf { it.isNotBlank() } }
                if (e.optBoolean("isCustomEmoji", false) && img != null) r.add(Parte(nombre, img))
                else if (id.isNotBlank()) r.add(Parte(id, null))
                else if (nombre.isNotBlank()) r.add(Parte(nombre, null))
            } else x.optString("text").takeIf { it.isNotEmpty() }?.let { r.add(Parte(it, null)) }
        }
        return r
    }
}
