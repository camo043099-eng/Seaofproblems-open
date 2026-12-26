package app.seaofproblems

/**
 * Lógica pura del conteo regresivo antes de pasar al siguiente video de la cola o continuación.
 * Sin dependencias de Android para poder probarse en JVM.
 */
object ColaCuentaRegresiva {
    const val DURACION_POR_DEFECTO_SEG = 5

    data class Estado(
        val tituloSiguiente: String,
        val segundosRestantes: Int,
        val activo: Boolean = true
    )

    fun texto(titulo: String, segundos: Int): String {
        val s = segundos.coerceAtLeast(0)
        val limpio = titulo.trim().ifBlank { "Siguiente video" }
        val corto = if (limpio.length > 42) limpio.take(41).trimEnd() + "…" else limpio
        return if (s > 0) "Siguiente: $corto · en $s s" else "Abriendo: $corto…"
    }

    fun debeMostrar(
        esTv: Boolean,
        enShorts: Boolean,
        esMusica: Boolean,
        repetirActivo: Boolean,
        pausarPorTemporizador: Boolean,
        haySiguiente: Boolean
    ): Boolean = !esTv && !enShorts && !esMusica && !repetirActivo && !pausarPorTemporizador && haySiguiente

    fun avanzar(actual: Estado): Pair<Estado, Boolean> {
        if (!actual.activo) return actual to false
        val sig = (actual.segundosRestantes - 1).coerceAtLeast(0)
        return actual.copy(segundosRestantes = sig, activo = sig > 0) to (sig == 0)
    }
}
