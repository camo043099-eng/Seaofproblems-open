package app.seaofproblems.plus

import android.os.SystemClock
import androidx.lifecycle.lifecycleScope
import app.seaofproblems.ItemLista
import app.seaofproblems.MainActivity
import app.seaofproblems.MusicaLocal
import kotlinx.coroutines.*
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.playlist.PlaylistInfoItem
import org.schabi.newpipe.extractor.stream.StreamInfoItem

/** Solo metadatos. Las direcciones de audio se resuelven al reproducir. */
internal object CatalogoPlus {
    private data class Entrada(val clave: List<String>, val hora: Long, val datos: Map<String, List<ItemLista>>)
    @Volatile private var cache: Entrada? = null
    private var carga: Job? = null

    fun cargar(act: MainActivity, artistas: List<String>, red: Boolean, listo: (Map<String, List<ItemLista>>) -> Unit) {
        carga?.cancel()
        val ctx = act.applicationContext
        carga = act.lifecycleScope.launch {
            val resultado = withContext(Dispatchers.IO) {
                val locales = runCatching {
                    MusicaLocal.coleccion(ctx).albumes.asSequence().filter { !it.caratula.isNullOrBlank() }
                        .sortedByDescending { a -> artistas.any { it.contains(a.artista, true) } }
                        .take(10).map { ItemLista(it.nombre, it.artista, 0L, it.caratula, "a:" + it.clave, true) }.toList()
                }.getOrDefault(emptyList())
                val extras = if (!red) emptyMap() else {
                    cache?.takeIf { it.clave == artistas && SystemClock.elapsedRealtime() - it.hora < 600000L }?.datos
                        ?: consultar(artistas).also { cache = Entrada(artistas, SystemClock.elapsedRealtime(), it) }
                }
                extras + ("Álbumes y sencillos" to (extras["Álbumes y sencillos"].orEmpty() + locales)
                    .distinctBy { it.titulo.lowercase() to it.canal?.lowercase() }.take(14))
            }
            listo(resultado)
        }
    }

    private suspend fun consultar(artistas: List<String>): Map<String, List<ItemLista>> = supervisorScope {
        val tema = artistas.firstOrNull()?.substringBefore(",")?.removeSuffix(" - Topic") ?: "pop latino"
        val albumes = async { buscar(tema, true) }
        val descubre = async { buscar("indie latino", false) }
        val nuevos = async { buscar("nuevos lanzamientos música", true) }
        val publicados = albumes.await()
        mapOf("Álbumes y sencillos" to publicados, "Descubre" to descubre.await(),
            "Novedades" to nuevos.await().filter { n -> publicados.none { it.url == n.url } })
    }

    internal fun buscar(consulta: String, album: Boolean): List<ItemLista> = try {
        val filtro = if (album) "music_albums" else "music_songs"
        val extractor = NewPipe.getService("YouTube").getSearchExtractor(consulta, listOf(filtro), "")
        extractor.fetchPage()
        extractor.initialPage.items.mapNotNull { entrada ->
            val imagen = entrada.thumbnails.minByOrNull { kotlin.math.abs(it.height - 360) }?.url ?: return@mapNotNull null
            val titulo = entrada.name?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val enlace = entrada.url?.takeIf { it.startsWith("https://") } ?: return@mapNotNull null
            when {
                album && entrada is PlaylistInfoItem -> ItemLista(titulo, entrada.uploaderName, 0L, imagen, enlace, true)
                !album && entrada is StreamInfoItem && entrada.duration > 0 ->
                    ItemLista(titulo, entrada.uploaderName, entrada.duration, imagen, enlace, true)
                else -> null
            }
        }.distinctBy { it.url }.take(10)
    } catch (_: Exception) { emptyList() }
}
