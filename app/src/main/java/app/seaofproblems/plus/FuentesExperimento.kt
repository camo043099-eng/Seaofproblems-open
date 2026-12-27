package app.seaofproblems.plus
/** Experimento: usar fuentes existentes por debajo, aprender y reemplazar una por una por las nuestras. */
object FuentesExperimento {
    val activas get() = FuentesInternas.ORDEN_DEFECTO
    fun estaActiva(id: String) = id in activas
}
