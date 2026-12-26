package app.seaofproblems

/**
 * Cuándo cuenta una «escuchada»: cuando se oyó la MITAD de la canción o 4 MINUTOS, lo que llegue primero. Saltar antes no cuenta;
 * oírla dos veces cuenta dos (el acumulado vuelve a cero al contar). Una sola regla para «Veces escuchada» y las cifras del historial.
 */
class ReglaEscucha {
    companion object {
        const val TOPE_MS = 4 * 60 * 1000L
        fun umbralMs(durMs: Long): Long = if (durMs > 0) minOf(durMs / 2, TOPE_MS) else TOPE_MS
    }

    private var url: String? = null
    private var oidoMs = 0L

    /** Llamar en cada pulso con el tiempo realmente sonado desde el pulso anterior. Devuelve true cuando esta pista acaba de contar. */
    fun pulso(urlActual: String?, sonando: Boolean, deltaMs: Long, durMs: Long): Boolean {
        if (urlActual != url) { url = urlActual; oidoMs = 0L }
        if (urlActual == null || !sonando) return false
        oidoMs += deltaMs
        if (oidoMs >= umbralMs(durMs)) { oidoMs = 0L; return true }
        return false
    }
}
