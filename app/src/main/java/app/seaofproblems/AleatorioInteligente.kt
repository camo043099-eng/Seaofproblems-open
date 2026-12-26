package app.seaofproblems

/**
 * Aleatorio inteligente: en vez de un revoltijo total, la cola mezcla PRIMERO lo parecido a lo que suena y luego el resto.
 * Se decide solo con lo que la app ya conoce del aparato (sin red): el mismo artista pesa más; después, los artistas que en el historial
 * local suenan pegados al de la canción (se oyen juntos). Dentro de cada grupo el orden es al azar.
 */
object AleatorioInteligente {
    private fun artista(i: ItemLista) = (i.canal ?: "").lowercase().removeSuffix("- topic").trim()

    /** Artistas «relacionados» con [base]: los que en el historial (de más reciente a más viejo) están a ≤2 puestos de una canción suya. */
    fun relacionados(base: ItemLista, historial: List<ItemLista>): Set<String> {
        val a = artista(base)
        if (a.isBlank()) return emptySet()
        val h = historial.map { artista(it) }
        val out = HashSet<String>()
        h.forEachIndexed { k, x -> if (x == a) for (d in -2..2) h.getOrNull(k + d)?.let { y -> if (y.isNotBlank() && y != a) out.add(y) } }
        return out
    }

    fun ordenar(base: ItemLista, resto: List<ItemLista>, historial: List<ItemLista>, azar: java.util.Random = java.util.Random()): List<ItemLista> {
        val a = artista(base)
        val rel = relacionados(base, historial)
        fun nivel(i: ItemLista): Int { val x = artista(i); return if (a.isNotBlank() && x == a) 0 else if (x in rel) 1 else 2 }
        return resto.groupBy { nivel(it) }.toSortedMap().values.flatMap { it.shuffled(azar) }
    }
}
