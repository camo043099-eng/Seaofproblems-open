package app.seaofproblems

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * «Listas traídas»: las colecciones importadas por enlace viven aquí en vez de perderse al cerrar la hoja.
 * Se guarda lo necesario para abrirlas al instante y sin re-emparejar: nombre, portada, origen, fecha y cada pista
 * con su estado (emparejada / respaldo / sin coincidencia) y su pareja ya resuelta.
 * Archivo JSON por perfil dentro de filesDir. Borrar una entrada solo borra la entrada: nunca toca descargas ni archivos.
 */
object ListasTraidas {
    class PistaGuardada(val spId: String, val titulo: String, val artistas: String, val duracionMs: Long, val portada: String?,
                        val estado: String, val urlPar: String?, val tituloPar: String?, val canalPar: String?, val durParSeg: Long)

    class Guardada(val id: String, val tipo: String, val origenId: String, val nombre: String, val subtitulo: String, val portada: String?,
                   val fechaMs: Long, val truncada: Boolean, val pistas: List<PistaGuardada>, val anunciadas: Int = 0, val descartadas: Set<String> = emptySet()) {
        /** Enlace de origen, para volver a leerlo al refrescar. */
        val enlace: String get() = "https://open.spotify.com/$tipo/$origenId"
        fun emparejadas() = pistas.count { it.estado == "E" }
        fun respaldos() = pistas.count { it.estado == "R" }
    }

    private val candado = Any()
    private fun archivo(ctx: Context, perfil: String) = File(ctx.applicationContext.filesDir, "listas_traidas_${perfil.filter { it.isLetterOrDigit() || it == '_' }}.json")

    private fun leerTodas(ctx: Context, perfil: String): List<Guardada> = synchronized(candado) {
        val f = archivo(ctx, perfil)
        if (!f.exists()) return emptyList()
        try {
            val a = JSONArray(f.readText())
            (0 until a.length()).mapNotNull { i ->
                val o = a.optJSONObject(i) ?: return@mapNotNull null
                val ps = o.optJSONArray("pistas") ?: JSONArray()
                Guardada(o.optString("id"), o.optString("tipo"), o.optString("origenId"), o.optString("nombre"), o.optString("subtitulo"),
                    o.optString("portada").takeIf { it.isNotBlank() }, o.optLong("fechaMs"), o.optBoolean("truncada"),
                    (0 until ps.length()).mapNotNull { j ->
                        val p = ps.optJSONObject(j) ?: return@mapNotNull null
                        PistaGuardada(p.optString("sp"), p.optString("t"), p.optString("a"), p.optLong("d"), p.optString("pt").takeIf { it.isNotBlank() },
                            p.optString("e", "N"), p.optString("u").takeIf { it.isNotBlank() }, p.optString("ut").takeIf { it.isNotBlank() },
                            p.optString("uc").takeIf { it.isNotBlank() }, p.optLong("ud"))
                    }, o.optInt("anunciadas", 0),
                    o.optJSONArray("descartadas")?.let { d -> (0 until d.length()).map { d.optString(it) }.toSet() } ?: emptySet())
            }
        } catch (_: Throwable) { emptyList() }
    }

    private fun escribir(ctx: Context, perfil: String, l: List<Guardada>) = synchronized(candado) {
        val a = JSONArray()
        l.forEach { g ->
            a.put(JSONObject().put("id", g.id).put("tipo", g.tipo).put("origenId", g.origenId).put("nombre", g.nombre).put("subtitulo", g.subtitulo)
                .put("portada", g.portada ?: "").put("fechaMs", g.fechaMs).put("truncada", g.truncada).put("anunciadas", g.anunciadas).put("descartadas", JSONArray(g.descartadas.toList()))
                .put("pistas", JSONArray().also { pa -> g.pistas.forEach { p ->
                    pa.put(JSONObject().put("sp", p.spId).put("t", p.titulo).put("a", p.artistas).put("d", p.duracionMs).put("pt", p.portada ?: "")
                        .put("e", p.estado).put("u", p.urlPar ?: "").put("ut", p.tituloPar ?: "").put("uc", p.canalPar ?: "").put("ud", p.durParSeg))
                } }))
        }
        val destino = archivo(ctx, perfil)
        val tmp = File(destino.parentFile, destino.name + ".tmp")
        tmp.writeText(a.toString())
        if (!tmp.renameTo(destino)) { destino.writeText(a.toString()); tmp.delete() }
    }

    /** Las guardadas del perfil, la más reciente primero. */
    fun listar(ctx: Context, perfil: String): List<Guardada> = leerTodas(ctx, perfil).sortedByDescending { it.fechaMs }

    fun obtener(ctx: Context, perfil: String, id: String): Guardada? = leerTodas(ctx, perfil).firstOrNull { it.id == id }

    /** Deja guardada la colección con sus parejas. Si ese mismo origen ya estaba, se reemplaza su entrada (misma id, sin duplicar). */
    fun guardar(ctx: Context, perfil: String, col: Spotify.Coleccion, res: Array<Spotify.Emparejo?>): String {
        val todas = leerTodas(ctx, perfil)
        val previa = todas.firstOrNull { it.tipo == col.tipo && it.origenId == col.id }
        val id = previa?.id ?: "traida_" + System.currentTimeMillis()
        val pistas = col.pistas.mapIndexed { i, p ->
            val e = res.getOrNull(i); val c = e?.candidato
            PistaGuardada(p.id, p.titulo, p.artistas, p.duracionMs, p.portada,
                when (e?.tipo) { Spotify.Tipo.EMPAREJADA -> "E"; Spotify.Tipo.RESPALDO -> "R"; Spotify.Tipo.NINGUNA -> "N"; null -> "P" },   // P = aún sin pareja: al abrir se empareja
                c?.url, c?.titulo, c?.canal, c?.duracionSeg ?: 0L)
        }
        val nueva = Guardada(id, col.tipo, col.id, col.nombre, col.subtitulo, col.portada ?: col.pistas.firstOrNull()?.portada, System.currentTimeMillis(), col.truncada, pistas, col.anunciadas, col.descartadas)
        escribir(ctx, perfil, todas.filter { it.id != id } + nueva)
        return id
    }

    /** Quita solo la entrada de la sección; no toca descargas ni archivos. */
    fun eliminar(ctx: Context, perfil: String, id: String) { escribir(ctx, perfil, leerTodas(ctx, perfil).filter { it.id != id }) }

    // ---- De lo guardado a lo que entiende la hoja de la colección ----
    fun aColeccion(g: Guardada) = Spotify.Coleccion(g.tipo, g.origenId, g.nombre, Spotify.sinMarca(g.subtitulo), g.portada,
        g.pistas.map { Spotify.Pista(it.spId, it.titulo, it.artistas, it.duracionMs, it.portada) }, g.truncada).also { it.anunciadas = g.anunciadas; it.descartadas = g.descartadas }

    fun aEmparejos(g: Guardada): Array<Spotify.Emparejo?> = Array(g.pistas.size) { i ->
        val p = g.pistas[i]
        val c = if (p.urlPar != null) Spotify.Candidato(p.urlPar, p.tituloPar ?: p.titulo, p.canalPar, p.durParSeg) else null
        when (p.estado) {
            "E" -> if (c != null) Spotify.Emparejo(Spotify.Tipo.EMPAREJADA, c) else null
            "R" -> if (c != null) Spotify.Emparejo(Spotify.Tipo.RESPALDO, c) else null
            "N" -> Spotify.Emparejo(Spotify.Tipo.NINGUNA, null)
            else -> null   // pendiente
        }
    }

    /**
     * Refrescar: a lo que ya hay (con sus parejas y estados) se le agregan al final las pistas que el origen trae ahora y que aún no estaban.
     * Las que ya estaban conservan su pareja; no se re-empareja nada bueno y no se quita nada. Devuelve (colección, parejas, cuántas nuevas).
     */
    fun fusionar(col: Spotify.Coleccion, res: Array<Spotify.Emparejo?>, fresca: Spotify.Coleccion): Triple<Spotify.Coleccion, Array<Spotify.Emparejo?>, Int> {
        val conocidas = col.pistas.map { it.id }.toSet()
        val nuevas = fresca.pistas.filter { it.id !in conocidas && it.id !in col.descartadas }
        val pistas = col.pistas + nuevas
        val parejas = Array<Spotify.Emparejo?>(pistas.size) { i -> if (i < res.size) res[i] else null }
        val unida = Spotify.Coleccion(col.tipo, col.id, fresca.nombre.ifBlank { col.nombre }, fresca.subtitulo, fresca.portada ?: col.portada, pistas, col.truncada || fresca.truncada)
        unida.anunciadas = if (fresca.anunciadas > 0) fresca.anunciadas else col.anunciadas
        unida.descartadas = col.descartadas
        return Triple(unida, parejas, nuevas.size)
    }
}
