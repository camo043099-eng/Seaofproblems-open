package app.seaofproblems

import android.content.Context
import android.net.Uri
import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import org.json.JSONArray

/**
 * La biblioteca que SOP le muestra al carro (Android Auto). Siempre sale del PERFIL ACTIVO del teléfono, leída en el momento de
 * cada petición (nada se congela al primer perfil). Solo audio: nunca entra un video, un Short ni un directo.
 *
 * Identificadores: «raiz» · carpetas «guardadas», «megusta», «listas», «listas:<id>», «historial», «seguidos», «seguidos:<n>» ·
 * canciones «c:<carpeta>|<url>» (la carpeta dice de qué sección se arma la cola al tocarla).
 */
object BibliotecaCarro {
    const val RAIZ = "raiz"
    private const val ESQUEMA_PENDIENTE = "sopcarro"

    private fun perfilActivo(ctx: Context): String? {
        val prefs = ctx.getSharedPreferences("perfiles", Context.MODE_PRIVATE)
        val ids = SinConexion.perfilesDeLaApp(ctx)
        if (ids.isEmpty()) return if (prefs.getBoolean("sinPerfiles", false)) null else "principal"
        return ids.firstOrNull { it == prefs.getString("activo", "principal") } ?: ids.first()
    }

    private fun esCancion(i: ItemLista) =
        i.esMusica && i.url.isNotBlank() && !i.esCanal && i.estante == null && !i.esDirecto && !i.esShortMarca &&
            !i.url.contains("/shorts/") && !i.url.contains("list=") && !i.url.contains("/playlist")

    private fun soloMusica(l: List<ItemLista>) = l.filter { esCancion(it) }.distinctBy { it.url }

    private fun historial(ctx: Context, perfil: String): List<ItemLista> {
        val txt = Almacen.prefs(ctx, perfil, "historial").getString("lista", null) ?: return emptyList()
        return try {
            val a = JSONArray(txt)
            (0 until a.length()).mapNotNull { a.optJSONObject(it) }.sortedByDescending { it.optLong("hora", 0L) }.map { o ->
                ItemLista(
                    titulo = o.optString("titulo", ""), canal = o.optString("canal", "").takeIf { it.isNotBlank() },
                    duracionSeg = o.optLong("duracionSeg", 0L), miniaturaUrl = o.optString("miniatura", "").takeIf { it.isNotBlank() },
                    url = o.optString("url", ""), esMusica = o.optBoolean("esMusica", false),
                    esShortMarca = o.optBoolean("esShortMarca", false) || o.optBoolean("esShort", false)
                )
            }
        } catch (_: Exception) { emptyList() }
    }

    private class Seguido(val nombre: String, val url: String)

    private fun seguidos(ctx: Context, perfil: String): List<Seguido> {
        val txt = Almacen.prefs(ctx, perfil, "canales_seguidos").getString("lista", null) ?: return emptyList()
        return try {
            val a = JSONArray(txt)
            (0 until a.length()).mapNotNull { a.optJSONObject(it) }
                .map { Seguido(it.optString("nombre", ""), it.optString("url", "")) }.filter { it.nombre.isNotBlank() }
        } catch (_: Exception) { emptyList() }
    }

    // Mismo nombre con que la app guardó el artista: sin mayúsculas, sin tildes y sin el « - Topic» de los canales de artista;
    // si la canción trae varios artistas («A, B y C»), basta con que uno sea el canal
    private fun norm(t: String) = java.text.Normalizer.normalize(t, java.text.Normalizer.Form.NFD).replace(Regex("""\p{M}+"""), "")
        .lowercase().replace(Regex("""\s*-\s*topic$"""), "").trim()
    private fun coincideCanal(canalCancion: String?, seguido: String): Boolean {
        val n = norm(seguido); if (n.isBlank() || canalCancion.isNullOrBlank()) return false
        return norm(canalCancion) == n || canalCancion.split(",", " y ", " & ").any { norm(it) == n }
    }

    private fun guardadas(ctx: Context, perfil: String): List<ItemLista> =
        SinConexion.pistas(ctx, perfil).sortedByDescending { it.guardadaMs }
            .map { ItemLista(it.titulo, it.canal, it.duracionSeg, it.miniatura, it.url, esMusica = true) }

    /** Todo lo de música que la app conoce del perfil: base para «la música de un canal seguido». */
    private fun todaLaMusica(ctx: Context, perfil: String): List<ItemLista> =
        soloMusica(guardadas(ctx, perfil) + Almacen.leer(ctx, perfil, Almacen.ME_GUSTA) + historial(ctx, perfil) +
            Almacen.listas(ctx, perfil).flatMap { it.items })

    /** Canciones de una carpeta del árbol, en el mismo orden que muestra la app en el teléfono. */
    fun cancionesDe(ctx: Context, carpeta: String): List<ItemLista> {
        val perfil = perfilActivo(ctx) ?: return emptyList()
        return try {
            when {
                carpeta == "guardadas" -> soloMusica(guardadas(ctx, perfil))
                carpeta == "megusta" -> soloMusica(Almacen.leer(ctx, perfil, Almacen.ME_GUSTA))
                carpeta == "historial" -> soloMusica(historial(ctx, perfil))
                carpeta.startsWith("listas:") ->
                    soloMusica(Almacen.listas(ctx, perfil).firstOrNull { it.id == carpeta.removePrefix("listas:") }?.items ?: emptyList())
                carpeta.startsWith("seguidos:") -> {
                    val s = seguidos(ctx, perfil).getOrNull(carpeta.removePrefix("seguidos:").toIntOrNull() ?: -1) ?: return emptyList()
                    todaLaMusica(ctx, perfil).filter { coincideCanal(it.canal, s.nombre) }
                }
                else -> emptyList()
            }
        } catch (_: Throwable) { emptyList() }   // una sección rota nunca tumba el resto
    }

    private fun carpeta(id: String, titulo: String, n: Int? = null): MediaItem =
        MediaItem.Builder().setMediaId(id).setMediaMetadata(
            MediaMetadata.Builder().setTitle(titulo).setIsBrowsable(true).setIsPlayable(false)
                .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_MIXED)
                .apply { if (n != null) setSubtitle(if (n == 1) "1 canción" else "$n canciones") }.build()
        ).build()

    fun raiz(): MediaItem = carpeta(RAIZ, "SOP")

    fun hijos(ctx: Context, id: String): List<MediaItem> {
        val perfil = perfilActivo(ctx)
        return try {
            when {
                id == RAIZ -> if (perfil == null) emptyList() else listOf(
                    carpeta("guardadas", "Guardadas"), carpeta("megusta", "Me gusta"), carpeta("listas", "Tus listas"),
                    carpeta("historial", "Historial"), carpeta("seguidos", "Seguidos")
                )
                perfil == null -> emptyList()
                id == "listas" -> Almacen.listas(ctx, perfil).filter { Almacen.cabe(it, true) }.mapNotNull { l ->
                    val n = soloMusica(l.items).size
                    if (n == 0) null else carpeta("listas:" + l.id, l.nombre, n)
                }
                id == "seguidos" -> seguidos(ctx, perfil).mapIndexedNotNull { i, s ->
                    val n = cancionesDe(ctx, "seguidos:$i").size
                    if (n == 0) null else carpeta("seguidos:$i", s.nombre, n)
                }
                else -> cancionesDe(ctx, id).map { cancion(ctx, perfil, id, it) }
            }
        } catch (_: Throwable) { emptyList() }
    }

    private fun metadatos(ctx: Context, perfil: String, i: ItemLista): MediaMetadata {
        val b = MediaMetadata.Builder().setTitle(i.titulo).setArtist(i.canal ?: "").setIsPlayable(true).setIsBrowsable(false)
            .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
            .setExtras(Bundle().apply { putBoolean("esMusica", true); putLong("duracionSeg", i.duracionSeg) })
        // La carátula guardada va con la canción (suena y se ve sin internet); si no, la dirección que la app ya conoce
        val guardada = SinConexion.buscar(ctx, perfil, i.url)
        val bmp = guardada?.let { SinConexion.caratula(ctx, perfil, it) }
        if (bmp != null) {
            val s = android.graphics.Bitmap.createScaledBitmap(bmp, 320, 320 * bmp.height / maxOf(1, bmp.width), true)
            val bos = java.io.ByteArrayOutputStream(); s.compress(android.graphics.Bitmap.CompressFormat.JPEG, 85, bos)
            b.setArtworkData(bos.toByteArray(), MediaMetadata.PICTURE_TYPE_FRONT_COVER)
        } else i.miniaturaUrl?.takeIf { it.isNotBlank() }?.let { b.setArtworkUri(Uri.parse(it)) }
        return b.build()
    }

    private fun cancion(ctx: Context, perfil: String, carpeta: String, i: ItemLista): MediaItem =
        MediaItem.Builder().setMediaId("c:$carpeta|${i.url}").setMediaMetadata(metadatos(ctx, perfil, i)).build()

    fun item(ctx: Context, id: String): MediaItem? {
        if (id == RAIZ) return raiz()
        if (!id.startsWith("c:")) return hijos(ctx, RAIZ).firstOrNull { it.mediaId == id } ?: carpeta(id, id)
        val perfil = perfilActivo(ctx) ?: return null
        val (car, url) = id.removePrefix("c:").split("|", limit = 2).let { it[0] to it.getOrElse(1) { "" } }
        return cancionesDe(ctx, car).firstOrNull { it.url == url }?.let { cancion(ctx, perfil, car, it) }
    }

    /**
     * Lo que el carro pidió tocar → la cola real: toda la sección, en su orden, empezando por la tocada. Lo guardado suena desde el
     * almacén (sin internet y sin cuenta); lo demás lleva un marcador que se resuelve al sonar, por la fuente de siempre.
     */
    fun colaPara(ctx: Context, idTocado: String): Pair<List<MediaItem>, Int>? {
        if (!idTocado.startsWith("c:")) return null
        val perfil = perfilActivo(ctx) ?: return null
        val (car, url) = idTocado.removePrefix("c:").split("|", limit = 2).let { it[0] to it.getOrElse(1) { "" } }
        var lista = cancionesDe(ctx, car)
        if (lista.none { it.url == url }) return null
        val items = lista.map { i ->
            val g = SinConexion.buscar(ctx, perfil, i.url)
            val uri = if (g != null) SinConexion.uriDe(perfil, g) else Uri.Builder().scheme(ESQUEMA_PENDIENTE).authority("x").appendQueryParameter("u", i.url).build()
            MediaItem.Builder().setUri(uri).setMediaId(i.url).setMediaMetadata(metadatos(ctx, perfil, i)).build()
        }
        return items to lista.indexOfFirst { it.url == url }
    }

    /** Marcador → dirección real del audio (misma elección que el teléfono: progresivo primero, sin Opus por HLS). */
    fun resolver(uri: Uri): Uri {
        if (uri.scheme != ESQUEMA_PENDIENTE) return uri
        val url = uri.getQueryParameter("u") ?: throw java.io.IOException("sin dirección")
        val info = org.schabi.newpipe.extractor.stream.StreamInfo.getInfo(Sitios.servicioDe(url), url)
        val abribles = (info.audioStreams ?: emptyList()).filter { it.isUrl && it.content.isNotBlank() }.filterNot {
            it.deliveryMethod == org.schabi.newpipe.extractor.stream.DeliveryMethod.HLS &&
                (it.format == org.schabi.newpipe.extractor.MediaFormat.OPUS || it.format == org.schabi.newpipe.extractor.MediaFormat.WEBMA_OPUS)
        }
        val prog = abribles.filter { it.deliveryMethod == org.schabi.newpipe.extractor.stream.DeliveryMethod.PROGRESSIVE_HTTP }
        val elegido = (prog.ifEmpty { abribles }).maxByOrNull { it.averageBitrate.takeIf { b -> b > 0 } ?: it.bitrate }
            ?: throw java.io.IOException("sin audio")
        return Uri.parse(elegido.content)
    }
}
