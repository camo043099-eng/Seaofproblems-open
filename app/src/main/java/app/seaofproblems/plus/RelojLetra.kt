package app.seaofproblems.plus

/** Los tramos interpolan la pintura entre marcas reales. No se inventan sílabas. */
internal class RelojLetra(val marcas: List<Pair<Double, String>>, finLinea: Double?) {
    val texto = marcas.joinToString("") { it.second }
    private val extremos = IntArray(marcas.size + 1)
    private val fin = finLinea?.takeIf { it > (marcas.lastOrNull()?.first ?: 0.0) }
    val ordenado = marcas.zipWithNext().all { (a, b) -> b.first >= a.first }

    init { for (i in marcas.indices) extremos[i + 1] = extremos[i] + marcas[i].second.length }

    fun avance(segundos: Double): Float {
        if (marcas.isEmpty() || !ordenado) return texto.length.toFloat()
        val i = marcas.indexOfLast { it.first <= segundos }
        if (i < 0) return 0f
        val inicio = marcas[i].first
        val siguiente = marcas.getOrNull(i + 1)?.first ?: fin ?: return texto.length.toFloat()
        val intervalo = (siguiente - inicio).coerceIn(.001, 1.5)
        val progreso = ((segundos - inicio) / intervalo).coerceIn(0.0, 1.0)
        return (extremos[i] + progreso * (extremos[i + 1] - extremos[i])).toFloat()
    }
}
