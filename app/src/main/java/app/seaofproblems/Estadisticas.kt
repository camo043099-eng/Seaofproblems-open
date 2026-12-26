package app.seaofproblems

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.util.Calendar

/**
 * Registro LOCAL y privado de reproducciones de música (nada sale del teléfono). Alimenta las listas que se arman solas
 * («Las que más escuchas», «Joyas olvidadas») y «Tu mar en cifras».
 * Una línea por reproducción en filesDir/estadisticas/<perfil>/reproducciones.jsonl.
 * La primera vez se siembra con lo que la app ya sabía (conteos de escucha + historial): esa parte es aproximada (todas las veces de una canción
 * caen en su última fecha); lo registrado desde entonces es exacto.
 */
object Estadisticas {
    class Evento(val t: Long, val url: String, val titulo: String, val canal: String?, val mini: String?, val durSeg: Long)

    private val cerrojo = Any()
    private const val DIA = 86_400_000L

    private fun archivo(ctx: Context, perfil: String) = File(File(File(ctx.filesDir, "estadisticas"), perfil).apply { mkdirs() }, "reproducciones.jsonl")

    fun registrar(ctx: Context, perfil: String, item: ItemLista) {
        if (!item.esMusica || item.url.isBlank() || item.url.startsWith("sinconexion")) return
        synchronized(cerrojo) {
            try {
                val f = archivo(ctx, perfil)
                if (!f.exists()) return   // sin siembra todavía: la primera lectura la hace y ya incluye lo anterior; esta se añade después
                f.appendText(linea(System.currentTimeMillis(), item.url, item.titulo, item.canal, item.miniaturaUrl, item.duracionSeg) + "\n")
            } catch (_: Exception) {}
        }
    }

    private fun linea(t: Long, u: String, m: String, c: String?, i: String?, d: Long) =
        JSONObject().put("t", t).put("u", u).put("m", m).put("c", c ?: "").put("i", i ?: "").put("d", d).toString()

    /** Lee todos los eventos; si el registro aún no existe lo siembra desde las escuchas y el historial previos. */
    fun leer(ctx: Context, perfil: String, historial: List<EntradaHistorial>): List<Evento> = synchronized(cerrojo) {
        val f = archivo(ctx, perfil)
        if (!f.exists()) {
            val porUrl = historial.filter { it.item.esMusica }.associateBy { it.item.url }
            val sb = StringBuilder()
            val esc = SinConexion.escuchasDeUrls(ctx, perfil)
            for ((url, nt) in esc) {
                val h = porUrl[url]?.item
                repeat(nt.first.coerceIn(1, 50)) { sb.append(linea(nt.second, url, h?.titulo ?: "", h?.canal, h?.miniaturaUrl, h?.duracionSeg ?: 0L)).append('\n') }
            }
            // lo que está en el historial de música y no tenía conteo: una reproducción en su hora
            for (e in historial) if (e.item.esMusica && e.item.url !in esc)
                sb.append(linea(maxOf(e.horaMs, 1L), e.item.url, e.item.titulo, e.item.canal, e.item.miniaturaUrl, e.item.duracionSeg)).append('\n')
            try { f.writeText(sb.toString()) } catch (_: Exception) {}
        }
        try {
            f.readLines().mapNotNull { l ->
                try { JSONObject(l).let { o -> Evento(o.optLong("t"), o.optString("u"), o.optString("m"), o.optString("c").ifBlank { null }, o.optString("i").ifBlank { null }, o.optLong("d")) } } catch (_: Exception) { null }
            }
        } catch (_: Exception) { emptyList() }
    }

    private fun aItem(e: Evento) = ItemLista(e.titulo.ifBlank { "Canción" }, e.canal, e.durSeg, e.mini, e.url, esMusica = true)

    /** «Las que más escuchas»: más reproducciones en los últimos 90 días, máximo 50. */
    fun masEscuchadas(ev: List<Evento>, ahora: Long = System.currentTimeMillis()): List<ItemLista> =
        ev.filter { it.t >= ahora - 90 * DIA && it.titulo.isNotBlank() }.groupBy { it.url }
            .entries.sortedWith(compareByDescending<Map.Entry<String, List<Evento>>> { it.value.size }.thenByDescending { e -> e.value.maxOf { it.t } })
            .take(50).map { aItem(it.value.maxByOrNull { e -> e.t }!!) }

    /** «Joyas olvidadas»: con Me gusta o muy oídas (3+), sin sonar hace más de 60 días. */
    fun joyasOlvidadas(ev: List<Evento>, gustadas: Set<String>, ahora: Long = System.currentTimeMillis()): List<ItemLista> =
        ev.filter { it.titulo.isNotBlank() }.groupBy { it.url }.entries
            .filter { (u, l) -> (u in gustadas || l.size >= 3) && l.maxOf { it.t } < ahora - 60 * DIA }
            .sortedByDescending { it.value.size }.take(50).map { aItem(it.value.maxByOrNull { e -> e.t }!!) }

    class Cifras(
        val segTotal: Long, val seg30: Long,
        val cancionTop: String?, val cancionTopN: Int, val canalTop: String?, val canalTopN: Int,
        val distintas: Int, val reproducciones: Int, val rachaDias: Int,
        val ultimos14: IntArray   // minutos por día, del más viejo al de hoy
    )

    fun cifras(ev: List<Evento>, ahora: Long = System.currentTimeMillis()): Cifras {
        val seg = { e: Evento -> if (e.durSeg > 0L) e.durSeg else 210L }   // sin duración guardada (lo anterior al registro): 3,5 min, estimado
        val porCancion = ev.groupBy { it.url }.entries.maxByOrNull { it.value.size }
        val porCanal = ev.filter { !it.canal.isNullOrBlank() }.groupBy { it.canal!! }.entries.maxByOrNull { it.value.size }
        fun diaDe(t: Long): Long { val c = Calendar.getInstance().apply { timeInMillis = t; set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }; return c.timeInMillis / DIA }
        val dias = ev.map { diaDe(it.t) }.toSortedSet()
        var mejor = 0; var cur = 0; var prev = Long.MIN_VALUE
        for (d in dias) { cur = if (d == prev + 1) cur + 1 else 1; if (cur > mejor) mejor = cur; prev = d }
        val hoy = diaDe(ahora)
        val ult = IntArray(14)
        for (e in ev) { val k = (hoy - diaDe(e.t)).toInt(); if (k in 0..13) ult[13 - k] += (seg(e) / 60).toInt() }
        return Cifras(
            ev.sumOf { seg(it) }, ev.filter { it.t >= ahora - 30 * DIA }.sumOf { seg(it) },
            porCancion?.value?.maxByOrNull { it.t }?.titulo?.ifBlank { null }, porCancion?.value?.size ?: 0,
            porCanal?.key, porCanal?.value?.size ?: 0,
            ev.map { it.url }.toSet().size, ev.size, mejor, ult
        )
    }
}
